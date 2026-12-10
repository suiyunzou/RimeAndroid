# 候选分层呈现（L0 / L1 / L2）

> 状态：2026-12-10 落地。这份契约回答一个问题：**当引擎把纠错候选、句法整句和词典词
> 拼成一个菜单时，前端凭什么把它排成「用户先看到对的」——答案是层，不是分数。**

diagnostic: candidate.layering
diagnostic: candidate.length-bound

<!-- verified-by: app/src/test/java/com/liyu/ime/candidates/CandidateLayeringTest.kt -->

## 0. 一句话契约

前端对候选只做两件事：**过滤**（空内容、纯拉丁、繁体、长度上界）与**分层呈现**
（L0 全部在前 → L1 → L2）。两条硬约束：

1. **层内保持引擎给出的顺序**，即不同 translator 的相对先后不被前端改写——这是同文
   （Rime）的核心承诺，也是本仓库历史上唯一被允许的重排只有「生僻后置」与「表情下限」
   的原因。
2. **不发明任何全局分数。** 排序键只有 `(层号, 引擎顺序)`；没有加权和、没有归一化、
   没有「高斯空间」。

## 1. 为什么不引入权重（审计结论）

2026-12-10 的候选审计（只读诊断，报告留在本机临时沙盒、未随仓库出货）逐条查过，App 侧根本拿不到排序所需的输入：

| 事实 | 依据 |
| --- | --- |
| `CandidateProto` 只有 `text/comment/label`，没有分数、没有跨度、没有类型名 | `core/RimeProto.kt`；`jni/librime_jni/candidate_stream.cc` 只打包三个字段 |
| `main` 上 `gauss/Gauss` 全库零命中 | 审计 §1.4 |
| 线性特征打分器 `liyu_correction_ranker` 编译进来了但**未挂载**，只给证据日志用 | `wanxiang.schema.yaml` 的 `engine.filters` 不含它 |
| `liyu_char_grammar` 的「分数」是字符三元模型的 nats/字，只在过滤器内部用，不过 JNI | `filters/char_grammar_filter.cc` |

所以「按权重重排」只可能是前端自己造一个分数——那正是过去「纠错被提到前面」的成因。
分层用引擎**已经给出的**顺序当层内序，只用注释里的纠错协议判层，不引入新信息。

## 2. 三层定义与判层依据

| 层 | 含义 | 判据（全部来自 `CandidateProto.comment`） |
| --- | --- | --- |
| L0 完全匹配 | 无纠错、无重切分、无额外插入 | 没有 `⁣local:` 纠错协议头 |
| L1 轻纠错 | 读音可解释的单点替换（邻键 `cost 1`） | `⁣local:correction\|原输入\|候选读音`，折成字母后**同长度且只差一个字母** |
| L2 重纠错 | 多字母改写、增删字母、句法产物 | 同协议但多处改写/长度不同；`⁣local:sentence\|...`；读音与输入**完全一致**（字母没变却换了字 → 只能是重新切分，`enen` → `e\|ne\|en`） |

判层的实现是 `CandidateLayering.classify(comment)`；判定必须遵守**宁可不判**：

- 拿不到协议头的行（词典词、短语、英文、符号、以及句法通道原样透传的行）**一律算 L0**。
  前端看不出「句法拼出来的词」与「词典里的词」的差别，猜成 L2 会把正常候选打到后面，
  代价远大于漏判。
- 协议头解析失败（字段不合法、超长）同样算 L0。
- 合成行（符号 / 英文词 / 中英混排 / 日期时间，`index = -1`）没有协议头，算 L0，且保持
  它们在合并时的位置（本地行本来就在引擎行之前）。

## 3. 排序契约

- **层间**：`L0 全部在前 → L1 → L2`。这是唯一的层间规则。
- **层内**：与引擎返回顺序逐项相同（稳定分区，不是二次排序）。不同 translator 的相对
  先后因此不被改写；同层内不会因为候选长短、注释多少、字形生僻与否改变位置。
- **与「生僻后置」的交互**：生僻分区**按层各做一次**。层是硬契约，生僻不能跨层搬运，
  否则 L1 里的常用行会被提到 L0 的生僻行前面。每层内部仍是「常用在前、生僻在后，
  两段各自保序」。
- **与「表情下限」的交互**：`CandidateOrdering.applyEmojiFloor` 仍在最后执行，行为不变。
- **不改的东西**：`IndexedCandidate.index`（仍是引擎下标）、去重、分页游标、空格提交的
  高亮行。所以点选、滑动加载与展开窗的分页语义都不受影响；展开窗（`CandidatesPagingSource`）
  走同一套 `CandidatePolicy.apply`，横条与展开窗的分层结果一致。

## 4. 长度上界（兜底，不是主手段）

上游 librime 的**长度由切分隐式保证**：`script_translator` 的普通路径只按切分查词
（逐音节单词 + 整段短语），候选覆盖的音节数天然等于切分的音节数，所以同文/Rime 原版
不需要任何「字数」判断。三层绕开它：

1. **句法模式**（`enable_sentence` / `max_sentences`）：librime 的「句子」= 覆盖整串的
   任意词序列，会把同一串字母的每种合法切分都拼出来（`enen` 两音节出三字词）。
2. **纠错通道透传**：`liyu_neighbor_correction` 对「改完仍是原串读音」的行不改类型、
   不写 `⁣local:` 头、不降权（`neighbor_correction_translator.cc` 的 else 分支）。
3. **多 translator 按块拼接**：各通道词长分布不同，拼完必然长短混排（审计 §0.2）。

2026-12-10 的配置轮把枚举量压回上游默认（`smart_corrector/max_sentences: 1`、
`smart_corrector/max_homophones: 7`、`mixed_caps/max_sentences: 1`、`grammar/delta_weight: 0`），
但**不能关句法模式本身**：长句纠错与「多余音节」出自同一条路径，关掉它等于取消整句输入。
所以显示层保留一条上界作为下限保证：

- 规则：`可见字符数 > 输入音节数 × CandidatePolicy.MAX_VISIBLE_CHARS_PER_SYLLABLE`（=1）的行
  不进显示列表。
- 音节数来源：preedit 的撇号切分优先（Rime 在音节之间写分隔符，框架入口把空格换成撇号）；
  没有分隔符时退回 `PinyinSyllables.minSplitCount` 的最少音节切分；**单音节回退不给界**
  （`xian` 也可能是 `xi'an`，任何上界都会误杀「西安」）。
- 拿不到音节数（英文直出、中英混输、9 宫格、切不开的串）→ **不过滤**。
- 全部行都超界时不做约束（候选栏不得变空）；引擎高亮行永不过滤。
- 一键关：`CandidatePolicy.LENGTH_BOUND_ENABLED = false`。落地原生过滤器（JNI 跨度 +
  重编 `librime_jni.so`，见 `docs/BUILD.md`）之后应当关掉它。

## 5. 标记

L1/L2 行在候选栏的注释后面多一段文字：`[纠错]` / `[纠错·重]`
（`CandidateLayering.tagOf(layer)`）。标记由 adapter 传给 `CandidateItemUi`，**不修改**
`CandidateProto.comment`——注释里的 `⁣local:` 协议同时被 `CorrectionPresentation`、
`CandidateSourceClassifier` 与黑匣子数据集使用，改动它会连带破坏这几条链路。

## 6. 明确不做

- 不做加权、不做学习、不做「按长度分组排序」（长度只用于过滤，不用于排序）。
- 不改 `popup.PagedCandidatesUi`（候选窗常显）那条路径：它的 `index` 是页内下标，加过滤会
  破坏点选映射。
- 不改候选条布局、候选窗 UI、符号页与九宫格。
- 不引入「未选中即降权」这类反馈学习：那需要新表与持久化，是独立一轮（审计 §6）。

## 7. 真机手工核对清单（**需装机**）

本仓库 CI 与本地单测都跑不到引擎，下面三条必须在设备上核对：

1. **`enen`**：输入 `en'en`（或 `enen`）。期望：候选栏与展开窗都**没有**三字候选
   （`额呢恩` 一类）；两字行（`恩恩`）仍在，且顺序稳定。若仍出现三字候选，说明长度上界
   没生效（先查 `LENGTH_BOUND_ENABLED` 与 preedit 是否真的带撇号）。
2. **`wojuede`**：输入 `wo'jue'de`。期望：`我觉得` 在 L0；没有候选被误标 `[纠错]`
   （纠错行必须来自 `⁣local:correction` 协议，正常词典词不该有标）。
3. **`wo meifa`**：输入 `wo'mei'fa`。期望：完全匹配的 `我没法`/`我没发` 一类排在前面；
   若引擎给出 `f→d` 的修正行（`meida`），它带 `[纠错]` 或 `[纠错·重]` 且**只在完全匹配
   之后**出现；不得出现在第 1 位。
4. **英文/符号**：`work`、输入 `+` 触发符号行。期望：不出现层标、顺序与改动前一致。

## 8. 未覆盖项

- 真机效果（上面第 7 节）未实测：本轮没有可用设备/模拟器，原生库是预编译的 Android
  `.so`，本地无法运行 librime。
- 「关掉枚举后哪些输入召回变差」只能给静态分析与旧数据复算（见
  `docs/specs/sentence-correction-architecture.md` §4 与
  `docs/specs/long-sentence-correction.md` 第 2 节），没有本轮实测数字。
- 句法通道原样透传的行判不出层，一律算 L0；要在引擎侧打标（`⁣local:sentence` 或类型名
  过 JNI）才能真正把它们沉到 L2。
