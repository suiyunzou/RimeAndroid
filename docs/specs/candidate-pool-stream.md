# 候选池与零拷贝 JNI 流（SoA CandidatePool / CandidateStream）

本规范定义 `rime_liyu` 插件内新增的两个原生构件与其 JNI 出口：

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: pool.wire-format
diagnostic: pool.bucket-counts
diagnostic: stream.fold-last-wins

<!-- verified-by: app/src/test/java/com/liyu/core/CandidateStreamTest.kt -->


1. `core/candidate_pool.{h,cc}` —— SoA 结构的候选池，三桶分层 + Last-wins 折叠 + 桶内稳定排序。
2. `librime_jni/candidate_stream.{h,cc}` —— `std::function` 回调出口的 JNI 打包器，把整页候选写进一块 native 内存并只跨边界一次。

同时定义 `com.osfans.trime.core.Rime.getRimeCandidateStream` 的线上格式（wire format）与 Kotlin 侧读取契约。

---

## 一、前置结论

| 项 | 决策 | 理由 |
| :--- | :--- | :--- |
| 边界方向 | C++ 生产、Kotlin 消费，**单次跨边界** | 旧的 `getRimeCandidates` / `getRimeResponse` 每条候选至少 1 次 `NewObject` + 1 次 `SetObjectArrayElement` + 3 次 `NewStringUTF`；16 条即 ≥ 64 次 JNI 调用 |
| 零拷贝含义 | 文本与结构都驻留 native 内存，Kotlin 通过 `DirectByteBuffer` 绝对读 | 避免 `jobject` 数组与 `jstring` 拷贝；Kotlin 只在真正渲染时才构造 `String` |
| 回调形状 | C++ 内部统一走 `std::function<bool(const Emitted&)>` | 让同一个池子既能喂 JNI 打包器，也能喂纯 C++ 过滤器，两处复用同一排序语义 |
| 旧的数组接口 | 保留符号，`@Deprecated`，热路径不再调用 | 包名 `com.osfans.trime` 是原生库 ABI，删符号会连带 ABI 变更；见 `docs/BUILD.md` |

---

## 二、SoA 候选池

### 2.1 布局

「数据槽」与「8 字节元数据」分列存，互不交错：

```cpp
// 数据列：32 B，热字段集中，可顺序扫描
struct CandidateSlot {
  uint32_t text_off;      // 文本池偏移
  uint32_t text_len;
  uint32_t comment_off;
  uint32_t comment_len;
  uint32_t label_off;     // 标签（候选序号 "1"、"2" …）也进文本池
  uint32_t label_len;
  float    score;         // 线性加权总分
  uint32_t payload;       // 调用方自用载荷索引（过滤器用它找回 an<Candidate>）
};

// 元数据列：8 B = 特征掩码 u32 + 插入序号 u32
struct SlotMeta {
  uint32_t features;      // 32 个特征位，见 2.3
  uint32_t ordinal;       // 插入序号，Last-wins 折叠与同分定序的唯一依据
};
```

单条候选总开销 40 B（32 + 8），两条列各自连续，遍历某一条列时不触碰另一条。文本、注释与标签三类字符串全部存进池自有的 `std::string` 文本池，槽内只留偏移，因此**池子对外给出的 `string_view` 生命周期等于池子**，调用方不需要额外持有句柄，也不需要为每条候选分配对象。

### 2.2 三桶

```cpp
enum class Bucket : uint8_t {
  kPrimary   = 0,  // 完整覆盖且未纠错：普通词组、整句、用户词组
  kSecondary = 1,  // 带纠错证据：local_correction、neighbor_correction、not-exact repair
  kFallback  = 2,  // 兜底：不完整覆盖、注释候选、占位候选
};
constexpr int kBucketCount = 3;
```

桶不是排序键的附属品，而是**输出分段**：`Emit` 永远按 Primary → Secondary → Fallback 顺序吐出，桶内再按 `score` 降序、`ordinal` 升序。这样「正确但没有纠错证据」的候选不可能被「分数虚高的兜底候选」挤到后面。

### 2.3 特征掩码（32 位）

| 位 | 名称 | 含义 |
| :--- | :--- | :--- |
| 0 | `kFeatureExact` | 拼写与输入完全一致 |
| 1 | `kFeatureRepair` | 有可用拼写且非精确命中（走纠错打分） |
| 2 | `kFeatureTranspose` | 编辑包含相邻换位 |
| 3 | `kFeatureNeighbor` | 编辑包含邻键替换 |
| 4 | `kFeatureFuzzy` | 命中模糊音 |
| 5 | `kFeatureInvalidSpan` | 输入存在非法音节切分 |
| 6 | `kFeatureUserPhrase` | 来自用户词组 / 学习结果 |
| 7 | `kFeatureLearned` | 本次列表里出现过用户词组 |
| 8 | `kFeatureFullCoverage` | 候选覆盖了整个输入 |
| 9 | `kFeatureScored` | 本槽已算过分 |
| 10–15 | 保留 | 后续证据位 |
| 16–31 | 桶专用 | 由调用方定义，池子不解释 |

### 2.4 Last-wins 折叠

折叠键是候选文本（调用方给出的 `text`）。命中已有键时**不新增槽位**：

1. 载荷与序号由**后来者**接管（`payload` / `score` / `label_id` / `text_len` 覆写，`ordinal` 更新为新序号）。
2. `features` 取**并集**，不是覆盖。
3. 桶只允许**升级**（Fallback → Secondary → Primary），不允许降级。

第 2、3 条是本规范有意偏离「纯 last-wins」的两处，原因：

- 纯覆盖会让「先到的精确命中」被「后到的纠错候选」把 `kFeatureExact` 抹掉，从而被降级打分并挪出首位。取并集后精确命中属性不会因为后到的弱证据而丢失。
- 桶降级会让「本来属于主桶的候选」被一个兜底来源的同文本候选拉低分段，属于纯损失。

其他两种策略保留为可选，便于回归对比：

```cpp
enum class FoldPolicy : uint8_t {
  kLastWins = 0,   // 默认：后来者接管载荷（本规范）
  kKeepBest = 1,   // 保留 score 更高者
  kFirstWins = 2,  // 旧 rime_liyu 行为（unordered_set 去重）
};
```

### 2.5 排序

`Finalize()` 对每个桶做一次稳定排序：比较 `(score 降序, ordinal 升序)`，用 `std::stable_sort`，**不建堆**。理由与微信输入法一致：候选量级是十几条，堆的 `sift_up/sift_down` 常数比一次插入排序还大，而 `stable_sort` 在 ≤16 元素时退化为插入排序且天然稳定，避免同分抖动。

> 与微信 `CandidateV2Ranker::GetAndPopTop` 的差异：微信用「一次 argmax + 线性游标」，只有第 1 名是全局最优；这里三桶分段后每桶内部仍是全序。少量候选下全序的代价可以忽略，而候选质量更高。

---

## 三、线性加权打分

`core/linear_scorer.{h,cc}` 是打分的**唯一权威**，替代 `clean_correction_ranker.lua` 遗留的权重语义。

### 3.1 总式

```
score = Σ wᵢ · xᵢ
```

`x` 是 12 维特征向量，`w` 是 `constexpr std::array<double, 12> kScoreWeights`。

### 3.2 权重表与单位

两个锚点按字面量固定，承载「单位」语义：

| 常量 | 值 | 含义 |
| :--- | :--- | :--- |
| `kExactMatchGrant` | **+100.0** | 精确命中一次性给分 |
| `kEditStepPenalty` | **1.25** | 每个编辑步扣分 |

其余 10 维沿用上一轮已调优的相对值，不做重新标定：

| 特征 | 权重 | 说明 |
| :--- | ---: | :--- |
| `bias` | 0.00 | 基线 |
| `is_exact_match` | **+100.00** | `kExactMatchGrant` |
| `edit_distance` | **−1.25** | `kEditStepPenalty` |
| `is_transpose` | +0.35 | 换位比普通替换更可信 |
| `is_neighbor_sub` | −0.20 | 邻键替换 |
| `is_fuzzy_pinyin` | −0.65 | 模糊音降级 |
| `unigram_score_norm` | +1.10 | 单字词频归一 |
| `bigram_context_score` | +1.80 | 上一字上下文二元分 |
| `cand_quality` | +1.40 | `Candidate::quality()` 归一 |
| `char_count_ratio` | +0.90 | 整句碎词比例 |
| `has_invalid_raw_span` | +3.20 | 非法切分时的修复补偿 |
| `rank_index_penalty` | −0.30 | 原始序惩罚（每序位） |

**为什么只动两个锚点**：错拼场景里所有候选的 `is_exact_match` 恒为 0，锚点从 2.5 抬到 100 不改变这些候选之间的相对次序；而 `edit_distance` 权重从 1.20 变成 1.25，与 `unigram +1.10` / `bigram +1.80` 的比值几乎不变（1.09 → 1.14）。真正被改变的是「精确命中 vs 纠错候选」的差距，从隐含的 2 倍变成显式的 80 倍，这是想要的效果。

### 3.3 不变式

- 权重表是 `constexpr`，编译期固化，运行期不可改；改权重必须重新编译，避免「线上行为随配置漂移」。
- `score` 是 `float` 存储（槽内 4 B），比较用 `float`，与旧实现一致，不引入 double/float 混比。
- 未打分的槽 `kFeatureScored` 为 0，`Finalize` 视其 `score = -inf`，排在桶末。

---

## 四、JNI 流格式

### 4.1 入口

```cpp
JNIEXPORT jobject JNICALL
Java_com_osfans_trime_core_Rime_getRimeCandidateStream(
    JNIEnv* env, jclass, jint start_index, jint limit);
```

返回 `java.nio.ByteBuffer`（`NewDirectByteBuffer`，只读），`position=0`，`limit=总长`。

C++ 侧的生产者不直接调打包器，而是把候选交给一个回调：

```cpp
using Sink = std::function<bool(const StreamCandidate&)>;   // 与 CandidatePool::Sink 同形状
```

`CandidateStreamPacker::MakeSink()` 返回转发到 `Add()` 的 `std::function`。于是「候选池 → 过滤器」与「librime → 打包器」两条路径共用同一种回调形状：调用方只需要知道"把一条记录推出去"，既不依赖打包器的具体类型，也不自己拼 40 B 记录。

这条路径**不**复用 `CandidatePool`：池子按文本折叠、并按桶分段排序，而 librime 交出的顺序已经是最终顺序，同名候选也可能来自不同翻译器；塞进池子会折叠掉用户本应看到的条目，并覆盖上游已验证的排序。

### 4.2 头部（定长 40 B，小端）

```
偏移  类型  字段
0x00  u32   magic        = 0x43594C52（'RLYC'）
0x04  u16   version      = 1
0x06  u16   header_size  = 40
0x08  u32   record_count
0x0C  u32   text_bytes
0x10  i32   total_count          // 候选总数；-1 = 未知
0x14  i32   highlighted          // 当前高亮下标
0x18  u32   bucket_count         // 0 = 记录未分段（本路径唯一取值）；3 = 分段，保留
0x1C  u32   bucket_begin[0]
0x20  u32   bucket_begin[1]
0x24  u32   bucket_begin[2]
0x28  —— 记录区起点
```

`bucket_count == 0` 表示记录按上游原序排列，`bucket_begin` 三者均为 0，每条记录的桶由记录自身的 `bucket` 字段给出。`bucket_count == 3` 是分段模式，`bucket_begin[b]` 为该桶首条记录下标，要求单调不减且 `bucket_begin[0] == 0`；本路径不使用，只为与候选池的分段输出保持同一套读取代码。

### 4.3 记录（定长 40 B）

```
0x00  i32   text_off      // 相对文本区起点
0x04  i32   text_len
0x08  i32   comment_off
0x0C  i32   comment_len
0x10  i32   label_off
0x14  i32   label_len
0x18  f32   score
0x1C  u32   features      // 对应 SlotMeta::features
0x20  u32   ordinal       // 对应 SlotMeta::ordinal
0x24  u32   bucket        // 0/1/2，纯标注，不影响顺序
```

记录顺序即输出顺序。`0x1C` 与 `0x20` 两个 u32 合起来就是池子里的那个 8 字节「特征掩码 + 序号」，跨边界保持同构。

### 4.4 为什么这条路径不分桶重排

librime 交出的候选顺序已经是最终显示顺序（`liyu_correction_ranker` 过滤器刚做完「精确命中置顶、最佳纠错第二」的重排）。传输层若再按桶分段，等于用一次未经验证的分类去覆盖已经验证过的排序，属于净风险。分桶因此只发生在**池内**（过滤器里），流出的是最终序；`bucket` 字段仅作为旁路标注供 Kotlin 侧做来源分组。

### 4.5 文本区

紧跟记录区之后，UTF-8，无 NUL 终止，不带长度前缀；所有 `text_off` / `comment_off` 都相对文本区起点。空串用 `len = 0` 表示，`off` 允许任意（读取方必须只看 `len`）。

### 4.6 生命周期

`ByteBuffer` 指向的内存由 native 侧的一个**每次调用复用的 arena** 持有，下一次 `getRimeCandidateStream` 调用会覆写它。Kotlin 侧契约：

- 必须在同一个按键周期内读完；
- 需要跨周期保留的字符串必须显式 `String` 化；
- 读取方不得持有 `ByteBuffer` 引用到下一个按键。

---

## 五、Kotlin 侧

新增 `com/liyu/core/CandidateStream.kt`：

```kotlin
object CandidateStream {
    const val MAGIC = 0x43594C52
    const val VERSION = 1
    const val HEADER_SIZE = 40
    const val RECORD_SIZE = 40

    data class Entry(
        val text: String, val comment: String, val label: String,
        val score: Float, val features: Int, val ordinal: Int, val bucket: Int,
    )

    data class Frame(val totalCount: Int, val highlighted: Int, val entries: List<Entry>)

    fun read(buffer: ByteBuffer): Frame
}
```

`read` 全部用**绝对**读取（`getInt(index)`），不移动 `buffer.position()`，也不复制中间 `ByteArray`：文本区只切一次 `slice()`，每条字符串只在非空时 `toString(UTF_8)`。

校验顺序固定，任一不符抛 `IllegalStateException` 并点名出错字段，而不是静默截断：

1. `limit() >= HEADER_SIZE`
2. `magic` 相符
3. `version` 相符
4. `header_size == HEADER_SIZE`
5. `record_count >= 0` 且 `text_bytes >= 0`
6. `HEADER_SIZE + record_count * RECORD_SIZE <= limit()`
7. 再加 `text_bytes` 仍 `<= limit()`
8. `bucket_count` ∈ {0, 3}；为 3 时要求 `bucket_begin[0] == 0`、单调不减、`bucket_begin[2] <= record_count`；为 0 时三者均为 0 且每条记录的 `bucket` ∈ 0..2

### 5.1 热路径改造

`com/liyu/core/Rime.kt` 的批量读取分支（`pagingMode = false`）改为：

```
getRimeSnapshot()               -> commit + composition + status（无候选）
getRimeCandidateStream(0, 16)   -> ByteBuffer，交给 CandidateStream.read
```

`getRimeCandidates(start, limit)`（返回 `Array<CandidateProto>`）标 `@Deprecated`，批量路径不再调用；`getCandidates` / `getCandidatesIfCurrent` 改读同一条流。分页模式（`pagingMode = true`）继续走 `getRimeResponse`，因为分页需要原生侧给出页内布局与 `hasPrevPage/hasNextPage`。

---

## 六、验收口径

| 编号 | 检查 | 方式 | 通过条件 |
| :--- | :--- | :--- | :--- |
| V1 | 池子语义 | **无覆盖** | 三桶顺序、Last-wins 折叠、特征并集、桶只升不降、未打分槽排桶末。原表的 `getRimePoolSelfTest()` 从未实现（整树 0 处该符号），`CandidateStreamTest` 只测线格式（V2），**测不到池语义**，这一行是待补的验收缺口 |
| V2 | 流格式自洽 | JVM 单测 `CandidateStreamTest` | 逐字段还原；magic/version/长度越界/bucket_begin 乱序必须抛异常 |
| V3 | 新旧一致 | 模拟器实测 | 同一输入序列下，流读出的每页候选 `text`/`comment`/`label` 与旧 `getRimeCandidates` 完全一致（顺序敏感） |
| V4 | 候选质量不回退 | 模拟器实测 | 既有错拼用例首位命中率 ≥ 5/5 |
| V5 | 打字链路可用 | 模拟器实测 | 连续输入不含 NPE / `UnsatisfiedLinkError`，候选条数与高亮位置正常 |

<!-- verified-by: app/src/test/java/com/liyu/core/CandidateStreamTest.kt -->
（V2 由 `CandidateStreamTest` 的 15 条用例覆盖：逐字段还原 5 条、拒绝路径 7 条、分桶派生 3 条。该文件是 JUnit 4 风格，
而 `:app:testDebugUnitTest` 走 `useJUnitPlatform()` 且没有 vintage engine，所以断言由同文件的
`CandidateStreamPlatformTest`（Kotest）反射转发执行——**改测试方法名要同步这里，否则断言会静默不跑**。
V1 没有覆盖，见上表。）

**回滚**：三个开关独立。`FoldPolicy` 改回 `kFirstWins` + 权重表换回旧值 ⇒ 行为等同改造前；Kotlin 侧把批量分支切回 `getRimeResponse` 即恢复旧边界。原生库回滚为 `app/prebuilt/` 下两个 `.so` 的上一版字节。

---

## 七、明确不做

- 不改 `com.osfans.trime` 包名与既有两个数组导出符号（原生库 ABI）。
- 不让池子持有 `an<Candidate>`：池子只存偏移与整数，librime 句柄由调用方的 `payload` 索引间接持有。
- 不引入堆结构、不做 Top-K 裁剪：候选量级 ≤ 16，裁剪只会降低质量。
- 不改分页路径的候选布局计算。
