/*
 * SPDX-FileCopyrightText: 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
#pragma once

#include <cstddef>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

// 候选流线格式（docs/specs/candidate-pool-stream.md 第四节）：头部定长
// 40 B，记录定长 40 B，记录紧跟头部、文本区紧跟记录区，全部小端。
constexpr uint32_t kCandidateStreamMagic = 0x43594C52u;  // 'R' 'L' 'Y' 'C'
constexpr uint16_t kCandidateStreamVersion = 1;
constexpr uint16_t kCandidateStreamHeaderSize = 0x28;
constexpr uint32_t kCandidateStreamRecordSize = 40;

// 单次最多打包 64 条，与 JNI 入口的 limit 上限一致。上限写死是为了让
// Begin() 一次把容量预留到位，steady state 下不再触发分配。
constexpr uint32_t kCandidateStreamMaxRecords = 64;

// 桶标注。直通路径上桶不参与分段（头部 bucket_count 恒为 0），该值只是
// 逐条写在记录里的注释信息，供 Kotlin 侧分组渲染或埋点，不影响顺序。
enum StreamBucket : uint32_t {
  kStreamBucketPrimary = 0,    // 普通词典词、整句、用户词组、码表词
  kStreamBucketSecondary = 1,  // 带纠错证据的候选
  kStreamBucketFallback = 2,   // 兜底、占位、类型未知
};

// 按候选类型串与注释判定桶。type 取 librime Candidate::type()，允许为空
// （取不到类型时按兜底处理）；comment 同样允许为空。
uint32_t streamBucketOf(const char* type, const char* comment);

// 打包一条候选所需的原始字段。字符串都是借用的 C 字符串，Add() 立即把
// 它们拷进自己的文本池，调用方不必保持生命周期。
struct StreamCandidate {
  const char* text = nullptr;
  const char* comment = nullptr;
  const char* label = nullptr;
  const char* type = nullptr;  // 仅用于桶标注，不写进线格式
  float score = 0.0f;
  uint32_t ordinal = 0;  // 上游下标（0 基，即 start_index + i）
};

// 复用一块 native arena 的打包器。
//
// 生命周期：Begin() 只清游标不释放缓冲，因此 Finish() 之后 data() 仍指向
// 本实例内部的缓冲；**下一次 Begin()/Add() 会覆写这块内存**。JNI 层把
// data() 直接包成 DirectByteBuffer 交给 Kotlin，所以 Kotlin 必须在同一个
// 按键周期内读完，不得跨周期持有该 ByteBuffer。
class CandidateStreamPacker {
 public:
  // 与 CandidatePool::Sink 同形状的回调出口：调用方只需要"把一条候选交给这个
  // std::function"，不必知道打包器的类型，也不必自己拼 40 B 记录。
  //
  // 为什么这条路径不复用候选池：池子按文本折叠、并按桶分段排序，而 librime
  // 交出的候选顺序已经是最终顺序，同名候选也可能来自不同翻译器；把它们塞进
  // 池子会折叠掉用户本来能看到的条目、并覆盖上游已验证的排序。
  using Sink = std::function<bool(const StreamCandidate&)>;
  Sink MakeSink();

  // capacity_hint 是本次最多会写入的记录数（JNI 层传 limit），只用于预留
  // 容量；超过 kCandidateStreamMaxRecords 会被夹到上限。
  void Begin(size_t capacity_hint);

  // 追加一条记录，输出顺序即调用顺序（不排序、不按桶分段）。记录数已达
  // 上限时返回 false 且不写入。
  bool Add(const StreamCandidate& candidate);

  // 补写头部字段并拼接文本区。total_count 为 -1 表示候选总数未知；
  // highlighted 为当前高亮下标（无会话时为 0）。未 Begin 时也安全。
  // 一个 Begin…Finish 周期只应调用一次。
  void Finish(int total_count, int highlighted);

  uint8_t* data() { return blob_.data(); }
  const uint8_t* data() const { return blob_.data(); }
  size_t size() const { return blob_.size(); }
  size_t record_count() const { return record_count_; }

  // 分桶起点即记录区下标；直通路径不分段，恒为 0。
  uint32_t bucket_begin(int bucket) const;

 private:
  // 把 value 追加到文本池，并回填相对文本区起点的偏移与字节长度。
  // 空串或空指针：长度写 0、偏移写 0，读取方只看长度。
  void AppendString(int32_t* offset, int32_t* length, const char* value);

  void PutU16(size_t offset, uint16_t value);
  void PutU32(size_t offset, uint32_t value);
  void PutI32(size_t offset, int32_t value);
  void PutF32(size_t offset, float value);

  // 头部 + 记录区 + 文本区，Finish 之后三者连续，正是 ByteBuffer 的视角。
  std::vector<uint8_t> blob_;
  // 文本池。Finish 时整体并入 blob_，在此之前与记录区互不干扰。
  std::string text_;
  size_t record_count_ = 0;
  uint32_t bucket_begin_[3] = {0, 0, 0};
};

// 进程级单例：整个 native 库共用一块 arena，避免每次按键重新分配。
CandidateStreamPacker& candidateStreamPacker();
