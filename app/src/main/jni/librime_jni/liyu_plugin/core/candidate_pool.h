// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_CORE_CANDIDATE_POOL_H_
#define RIME_LIYU_CORE_CANDIDATE_POOL_H_

#include <array>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace rime::liyu {

// 桶是输出分段，不是排序键的附属品：Emit 先吐完 Primary 再吐 Secondary，
// 兜底候选分数再高也挤不掉主桶候选（规范 2.2）。枚举值就是输出顺序，所以
// 实现里"桶升级"等价于"取更小的值"。
enum class Bucket : uint8_t {
  kPrimary = 0,    // 完整覆盖且未纠错：普通词组、整句、用户词组
  kSecondary = 1,  // 带纠错证据：local/neighbor correction、not-exact repair
  kFallback = 2,   // 兜底：不完整覆盖、注释候选、占位候选
};
constexpr int kBucketCount = 3;
static_assert(sizeof(Bucket) == 1, "Bucket 用 u8 存储，避免给候选列引入填充");

// 池子亲自解释的 10 个特征位（规范 2.3）。10–15 保留，16–31 交给调用方承载
// 自己的证据：池子只做按位并集、永不解读，因此新增证据位不改这里。
enum FeatureBit : uint32_t {
  kFeatureExact = 1u << 0,
  kFeatureRepair = 1u << 1,
  kFeatureTranspose = 1u << 2,
  kFeatureNeighbor = 1u << 3,
  kFeatureFuzzy = 1u << 4,
  kFeatureInvalidSpan = 1u << 5,
  kFeatureUserPhrase = 1u << 6,
  kFeatureLearned = 1u << 7,
  kFeatureFullCoverage = 1u << 8,
  kFeatureScored = 1u << 9,
};

// 折叠策略。kLastWins 是规范行为；另两种保留，是为了不改调用点就能回归到
// "旧 rime_liyu 去重即保留先到者"的语义，做新旧对拍时换枚举即可。
enum class FoldPolicy : uint8_t {
  kLastWins = 0,   // 默认：后来者接管载荷
  kKeepBest = 1,   // 保留 score 更高者
  kFirstWins = 2,  // 旧 rime_liyu 行为（unordered_set 去重）
};

// 数据列：每条 32 B。文本/注释/标签只存池内偏移，字符串本体集中在
// CandidatePool 的 arena 里，因此槽位可平凡复制、可顺序扫描，遍历时不会因为
// 追逐指针而 cache miss。
struct CandidateSlot {
  uint32_t text_off;     // 文本池偏移
  uint32_t text_len;
  uint32_t comment_off;
  uint32_t comment_len;
  uint32_t label_off;    // 候选序号 "1"/"2" 也进文本池，不单独分配对象
  uint32_t label_len;
  float score;           // 线性加权总分
  uint32_t payload;      // 调用方自用载荷索引（过滤器用它找回 an<Candidate>）
};

// 元数据列：每条 8 B。与数据列分开存放，排序时只碰 features/ordinal 与
// score，不把字符串偏移带进热循环。
struct SlotMeta {
  uint32_t features;  // 特征掩码，见 FeatureBit
  uint32_t ordinal;   // 插入序号，折叠接管与同分定序的唯一依据
};

// 布局是线上格式与 Kotlin 读取契约的前提（规范 2.1、4.3），这里用编译期断言
// 钉死字节数与关键字段偏移：日后有人往结构体里加字段会立刻编译失败，而不是
// 悄悄改变 JNI 记录的语义。
static_assert(sizeof(CandidateSlot) == 32, "CandidateSlot 必须是 32 B 定长");
static_assert(sizeof(SlotMeta) == 8, "SlotMeta 必须是 8 B 定长");
static_assert(offsetof(CandidateSlot, text_off) == 0, "文本偏移在最前，便于扫描");
static_assert(offsetof(CandidateSlot, score) == 24, "score 固定在第 24 字节");
static_assert(offsetof(CandidateSlot, payload) == 28, "payload 固定在第 28 字节");
static_assert(offsetof(SlotMeta, ordinal) == 4, "ordinal 固定在第 4 字节");

// 入参一律用 string_view：调用方传 librime 的候选文本时不必先把 UTF-8 拷成
// std::string，只有池子自己才做那一次必要拷贝。
struct CandidateInput {
  std::string_view text;
  std::string_view comment;
  std::string_view label;
  float score = 0.0f;
  uint32_t features = 0;
  uint32_t payload = 0;
  Bucket bucket = Bucket::kPrimary;
};

// 出参用 view 指回池内 arena：Emit 不分配、不拷贝，view 生命周期等于池子。
struct EmittedCandidate {
  std::string_view text;
  std::string_view comment;
  std::string_view label;
  float score;
  uint32_t features;
  uint32_t ordinal;
  uint32_t payload;
  Bucket bucket;
};

// SoA 候选池：Push 收集 → Finalize 分桶稳定排序 → Emit 顺序回调。
//
// 三条刻意的约束：
//   * arena 持有全部字符串，池子给出的 view 生命周期等于池子，调用方不必逐条
//     持有句柄，也不必为每条候选分配对象；
//   * Emit 不做任何分配，只在预先排好的 order_ 上走一遍并按偏移切 view。候选
//     页只有十几条，省下的分配在 JNI 热路径上是主要收益；
//   * 接口不主动抛异常，结果用返回值与槽位状态表达。分配失败时 std::bad_alloc
//     照常向上传播，池子不捕获——没有可恢复的错误通道，吞掉只会让调用方拿到
//     半页数据。
class CandidatePool {
 public:
  using Sink = std::function<bool(const EmittedCandidate&)>;

  // "没有这个槽"的哨兵。用 u32 最大值而不是可选值：调用点拿它直接和下标比，
  // 不引入 std::optional 的分支与额外存储。
  static constexpr uint32_t kNoSlot = 0xFFFFFFFFu;

  CandidatePool() = default;
  CandidatePool(const CandidatePool&) = delete;
  CandidatePool& operator=(const CandidatePool&) = delete;
  CandidatePool(CandidatePool&&) = default;
  CandidatePool& operator=(CandidatePool&&) = default;

  // 预留下标列与顺序列；文本池不按候选数预留，见 .cc 中的说明。
  void Reserve(size_t capacity);
  // 清空内容但保留已分配的容量：按键周期之间复用同一块内存，避免频繁重新
  // 分配。序号计数器与折叠索引一并归零，Reset 后的池子与新建的等价。
  void Reset();

  // 折叠键是 text；命中已有键时不新增槽位，按 policy 合并。返回槽位下标。
  // 空文本永不折叠（它是"无文本候选"的合法载荷，彼此不是同一个候选）。
  // kLastWins 是规范默认值。
  uint32_t Push(const CandidateInput& input,
                FoldPolicy policy = FoldPolicy::kLastWins);

  // 每个桶做一次稳定排序 (score 降序, ordinal 升序)，并据此重建 order_ 与
  // bucket_begin_。未打分槽（kFeatureScored 为 0）排在桶末。可重复调用。
  void Finalize();

  // 按 Primary → Secondary → Fallback 顺序回调；sink 返回 false 立即停止。
  // 只有在 Finalize 之后才有输出。
  void Emit(const Sink& sink) const;

  // 到达序回调：不过桶、不排序，槽位下标即到达序，无需先 Finalize。
  //
  // 存在两种输出序是因为两种调用方要的东西不同：候选池作为排序权威时用
  // Emit（桶分段 + 桶内分数序）；而 liyu_correction_ranker 面对的是 librime
  // 已经排好序的候选流，它的职责只是"把精确命中挪到首位、把最佳纠错挪到
  // 第二位"这两次外科式挪动，任何整体重排都会覆盖上游已验证的次序。
  void EmitInArrivalOrder(const Sink& sink) const;

  // 打分回写：调用方算完线性加权分后写回槽位，并置 kFeatureScored 让
  // Finalize 知道这条候选参与分数比较。
  void SetScore(uint32_t index, float score);
  void OrFeatures(uint32_t index, uint32_t bits);

  // 桶查询。BestInBucket 只在指定桶内比较分数，require_scored 为真时跳过
  // 未打分的槽；找不到返回 kNoSlot。这两条查询取代了旧实现里手写的
  // "扫一遍找精确命中" / "扫一遍找最佳纠错" 两段下标搜索。
  Bucket bucketOf(size_t index) const noexcept { return bucket_[index]; }
  uint32_t BestInBucket(Bucket bucket, bool require_scored) const;
  uint32_t FirstInBucket(Bucket bucket) const;

  size_t size() const noexcept { return slots_.size(); }
  // 下标越界是调用方的缺陷，这里不做边界检查：IME 热路径上不引入分支。
  const CandidateSlot& slot(size_t index) const noexcept {
    return slots_[index];
  }
  const SlotMeta& meta(size_t index) const noexcept { return meta_[index]; }

 private:
  // 把 view 追加进 arena 并返回起始偏移；空 view 不写字节，返回当前末尾。
  uint32_t AppendArena(std::string_view view);
  // 把 input 合并进已存在的槽位 index，ordinal 是本次到达序号。
  void ApplyFold(uint32_t index,
                 const CandidateInput& input,
                 FoldPolicy policy,
                 uint32_t ordinal);

  // 文本池。槽内偏移是 u32，所以池子按"单次候选页"设计（几条到几十条），
  // 累计超过 4 GiB 不在支持范围内。
  std::string arena_;
  std::vector<CandidateSlot> slots_;
  std::vector<SlotMeta> meta_;
  // 桶单独一列：它只在折叠与分桶时用到，塞进 40 B 热布局会白白加宽每条候选，
  // 也会和 JNI 记录格式（规范 4.3）对不上。
  std::vector<Bucket> bucket_;
  // 折叠索引：键为候选文本，值为首次出现的槽位下标。用 std::string 拷贝做键是
  // 刻意的——异构查找要 C++20，而每页只有十几条，一次短串拷贝可忽略。
  std::unordered_map<std::string, uint32_t> fold_index_;
  // Finalize 产出的输出顺序（槽位下标），按桶分段。
  std::vector<uint32_t> order_;
  // bucket_begin_[b] 是桶 b 在 order_ 里的起始位置，bucket_begin_[3] 等于
  // order_ 的长度；于是桶 b 占据 order_ 中从 bucket_begin_[b] 起、到
  // bucket_begin_[b + 1] 止的那一段（含起点、不含终点）。
  std::array<uint32_t, kBucketCount + 1> bucket_begin_{};
  uint32_t next_ordinal_ = 0;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_CORE_CANDIDATE_POOL_H_
