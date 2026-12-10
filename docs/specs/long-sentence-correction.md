# 长句纠错：整句重排契约

- 更新：2026-11-28
- 状态：已实现（默认关闭，A/B 开关控制）
- 读者：改输入链路、调候选排序、接手评测的人

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: correction.long-sentence-switches
diagnostic: correction.repair-margin

<!-- verified-by: app/src/test/java/com/liyu/ime/smart/FuzzyPinyinPatchTest.kt -->


> **2026-12-03 边界**：本文只描述**字符模型与整句重排**的契约。纠错通道的现行架构（两条互补的生成路径、
> 第 2 位 `Row2Eligible` 契约、本地化 8 邻域准入、五条不变式与验收判据）见
> [`sentence-correction-architecture.md`](sentence-correction-architecture.md)。
> §4 的长度门槛与 `repair_margin` 已在 2026-12-04 的文档审计中按代码改正。

## 0. 一句话

整句拼音（含一处按键错误）输入时，用自训字符 trigram 模型在引擎已产出的候选里挑出读起来最通顺的一条放到**第 2 位**（第 1 位由字面 leader 固定，见 §4）；
不补词库、不改召回、不联网。效果与边界见原验收报告 `docs/reports/longsentence-correction-20261128/REPORT.md`
（该报告已随研究记录删除）。

## 1. 范围

做：

- 提高长句输入的整句命中率（top1/top3），覆盖 clean 与“一处邻键错误”两类输入。
- 让“邻键纠错”这条已编译但未挂载的通道可控地参与长句召回。
- 提供可复算的训练、评测与设备 A/B 链路。

不做：

- 不复刻外部参考实现的 `.gram`（`Rime::GrammarPage/1.0`）页内编码与 key 哈希。词级语法直接用现成的
  `Rime::Grammar/1.0` + 原生 `librime-octagram`。
- 不改词库、不做云端联想、不引入 Lua 交付形态（历史 Lua 原型只作参考）。
- 不承诺跨句上下文：评测与设备验证都是 `context=null` 的孤立句子。

## 2. 四个组成

| 组成 | 位置 | 默认 | 作用 |
| :--- | :--- | :--- | :--- |
| 句子候选上限 | `wanxiang.schema.yaml` `exact_main.max_sentences` | `8` | 引擎每串最多给 8 条整句；`max_sentences` 同时决定 beam 宽度 `max_sentences * 3` |
| 邻键纠错通道 | `liyu_neighbor_correction`（C++ translator，schema `translators` 已挂载） | `smart_correction`（开） | 一处错键时让音节图接受近似键，产出 `neighbor_correction` 候选；输入 3–80 字符（`kMinInput=3`、`kMaxInput=80`） |
| 邻键通道候选上限 | `wanxiang.schema.yaml` `smart_corrector.max_sentences` / `max_homophones` | `1` / `7`（2026-12-10 起） | 该预设只被邻键通道当子翻译器用，librime 默认 1。此前 4 / 12 是为了多挑一条纠错整句，代价是同一串字母的每种合法切分都被拼出来（`enen` 两音节出三字词）；止血轮把枚举量收回 1 / 7，纠错整句仍留一条 |
| 字符语言模型 | `char-grammar.cpg`（原训练脚本 `scripts/train-char-grammar/`，已删除） | 模型文件可选 | 字符 bigram/trigram 计数，按字打分 |
| 整句重排 | `liyu_char_grammar`（C++ filter） | `char_grammar_rerank = 0`（app 默认也推 0） | 把模型最认可的整句前置；关时过滤器原地返回菜单，第 1 位不抬、第 2 位不插 |

字符模型进入搜索（**当前出厂 λ = 0**，组件仍挂载）：`liyu_beam_char_grammar` 复合 grammar 在 `Poet` 的
beam 里加 `λ · Δ(context, word)`，λ 取 schema 根的 `grammar/delta_weight`，2026-12-10 的止血轮把它从 0.9 改回 **0**。
这个值不是「它没用」的结论：2026-12-02 的受控 A/B 证明它在 0.9 时是承重的（同一 APK 只改 λ 0.0 vs 0.9，
2200 条菜单里 2084 条、1100 条首行里 394 条变化），2026-12-03 的提交 `d41ca62` 因此把出厂值定为 0.9。
0.9 的代价同样明确：字符模型在 `Poet` 的 beam 内部就能把**读错但通顺**的解析顶上去，正确解析在进菜单之前
就没了——2026-12-10 的候选审计把这一半和「行 2 插入」一起归为过度纠错。止血轮的选择是「维持组件与 A/B
能力、把 λ 归零」，等过度纠错有了可测量的判定口径再重新标定。
它要求一处幂等 CMake 注入（`cmake/LiyuPoetGrammar.cmake`，让 `Poet` 按 name space 选 grammar），
librime 源码树因此与锁定提交相差 `poet.h`/`poet.cc`/`script_translator.cc` 加 `corrector.cc` 的
`jump_pos` 修复。契约与证据见 [`char-grammar-poet.md`](char-grammar-poet.md)。

## 3. 模型资源契约

- 名字：`char-grammar`，扩展名 `.cpg`，由 librime 的 `char_grammar` 资源类型解析：
  先查用户目录（`<user>/rime/char-grammar.cpg`），再查共享目录。
- 格式：`RRCM01`（原格式说明 `scripts/train-char-grammar/MODEL-FORMAT.md` 已随训练脚本删除，字段定义如下）
  - 24 B 头：magic + `n_chars / n_bigram / n_trigram / reserved`
  - 字符表：`u32 codepoint` 数组 + `u32 词频` 数组（**id 按词频降序编号，不是码点序**）
  - bigram：`(u32 c1, u32 c2, u32 count)`，12 B，按 key 严格递增
  - trigram：`(u32 c1, u32 c2, u32 c3, u32 count)`，16 B，按 key 严格递增
- 打分：`P(c|h) = (count(h,c) + α·P_lower(c)) / (mass(h) + α)`，`α2=16`、`α3=8`、unigram `α=0.1`；
  `mass` 用**保留质量**（Σbigram / Σtrigram），不是原始 unigram 边际。
- 失败语义：文件缺失、magic 不符、长度与头不一致、key 非严格递增、计数为 0、字符重复 —— 一律拒绝加载，
  打一条 `WARNING`，链路原样透传（菜单与未装模型时逐条相同）。trigram 的 `(a,b)` 前缀允许不在 bigram 表里（按 p2 回退）。
- 内存：mmap 只读；常驻页由实际访问决定。full 36 MB / compact 10 MB 两档。

## 4. 重排行为契约

触发条件（全部满足才动作）：

1. `char_grammar_rerank` 打开，且非 `ascii_mode`；
2. 光标在输入末尾（`caret_pos == input.size()`）；
3. 输入非空，且为小写拼音字符集（`IsLowercasePinyinInput`：`a`–`z` 与 `'`）；
4. 模型加载成功。

**没有输入长度下限**：`LiyuCharGrammarFilter::Apply` 只查上面四条，没有长度门槛——第 2 位的判据对
`bihaoma`（7 键）同样成立，第 1 位只认标签、也不要求输入长到「像一句话」。
（`char_grammar_filter.cc`，按符号名查，不要按行号查。）

作用范围：

- 缓冲前 `kBufferLimit = 32` 条候选；这 32 条里没有 `liyu_literal_leader` 标签时，上限抬到
  `kLeaderPull = 64` 继续缓冲（抬上去不再回落）。缓冲用于选位，不改变引擎对更后面候选的产出顺序。
- 第 1 位与第 2 位是两条不同的规则，因为它们的失败代价不同。

**第 1 位（字面通道的首位）。** 判据是标签，不是分数：`ArrangeRows` 取缓冲里第一个类型为
`liyu_literal_leader` 的行。这个类型由 `strict_local_repair_translator.cc` 的 `MarkLiteralLeader`
用 `ShadowCandidate` 打在字面通道的首位上，文本、注释与权重原样继承。没有任何行带该标签时退回旧规则：
第一个非纠错行占第 1 位。字符模型不参与第 1 位的选择。

**第 2 位（整段覆盖行的插入槽）。** 进槽的行必须同时满足：覆盖整个输入（`start == 0 &&
end == input.size()`，且文本全为汉字）、模型给每个汉字都算了分（`has_lm`）、不是 `abbrev_reading`、
汉字数 ≥ `kMinRepairChars = 2`、读音字母数 + `kRepairCoverSlack = 2` ≥ `input.size()`（`Row2Eligible`）。
在满足条件的行里按平均每字 `lnP` 取最高的一条插到第 1 位之后（同分保留先到达的一条；引擎权重只
记录、不参与选位）；它的文本与第 1 位相同时不占槽。
通道不限：`local_correction` / `missing_letter` / `neighbor_correction` 与引擎自己的 `phrase` /
`sentence` 行都能进，纠错行只是其中一类。缓冲里没有任何非纠错行时第 1 位为空，这条槽的选行会直接
排到最前。

> 2026-11-28 报告里「600 行 typo 集有 124 行目标 ≤5 字，靠第 2 位恢复」是旧「汉字 ≥ 6」门槛下的
> 记账；现行门槛是 `kMinRepairChars = 2`，那句话不能再当判据，也不要再按「4–5 字」描述这条槽。

> `char_grammar/repair_margin` 已无读取方：schema 里留着该键，C++ 全树 0 处引用。不要再按它判分。

- 其余候选保持到达顺序；第 1 位由 `liyu_literal_leader` 定，纠错行挤不进去。
- 文本相同的候选只保留最先到达的一条；同文出现在两个通道时按精确通道归类（`repair` 标记被清掉），
  `liyu_literal_leader` 标签在合并后保留。
- 模型对某候选算不出分（如含非汉字）时，该候选不参与第 2 位竞争，也不会被移动。

明确不做：

- 不会把只覆盖部分输入的候选顶到**第 1 位**（第 1 位只认 `liyu_literal_leader`，没有标签时退回
  第一个非纠错行；沿用 `docs/specs/candidate-caret-touch.md` C8 的取向）。
- 不会让纠错行改写第 1 位：第 1 位是标签判定，与分数无关，调分改不了这条。
- 不会把「汉字 ≥ 6」当门槛：第 2 位只要求整段覆盖、`has_lm` 与 `kMinRepairChars = 2`。
- 不修改候选文本、不伪造候选、不写入用户词典。

## 5. 配置

```yaml
# wanxiang.schema.yaml
switches:
  - name: char_grammar_rerank     # 整句复核开关，默认 0
char_grammar:
  model: char-grammar             # 资源 id，解析为 char-grammar.cpg
```

> 邻键通道的开关是 `switches` 里的 `smart_correction`（默认 1），不是 `candidate_key_repair`。
> 后者已不在任何共享 schema 的 `switches` 里：`wanxiang.schema.yaml` 只在
> `smart_corrector.max_homophones` 的注释里提到它一次（那句「0 as shipped」已过时，代码不再读），
> C++ 侧只剩 `strict_local_repair_translator.cc` / `neighbor_correction_translator.cc` 里说明它
> 为何被删的注释，应用侧 `SmartLanguageOptions.kt` 把它列在退役开关里。
> `scripts/check-repo-rules.py` 的 `dead-schema-keys` 守着它不被重新接上读取方。

引擎 filters 中 `liyu_char_grammar` 排在 `uniquifier` 之后、`liyu_correction_evidence` 之前；
translators 中 `liyu_neighbor_correction` 排在 `liyu_strict_local_repair` 之后。

## 6. 验收

- 数据集：`LS-300`（300 句 × clean/typo；8–30 汉字；取自训练语料的 test 分桶，防泄漏），
  生成方式与文件哈希原记录在 `docs/reports/longsentence-correction-20261128/evidence/ls300/manifest.json`（已随研究记录删除）。
- 设备探针：`LongSentenceProbeDeviceTest` 读取 `<externalFiles>/probe/inputs.jsonl`，逐行
  `simulateKeySequence` + `getCandidates(0, 32)`，写出 `outputs.jsonl`；每行可带 `options` 做 A/B。
- 指标：top1 / top3 / recall（目标是否出现在菜单里），按 clean/typo 分开报。
- **typo 必须同时报两个分母**，只报一个视为口径错误：
  - `stagger` 全集 **/300**：产品口径，代表真实误触（生成器用 8 邻域替换）。
  - `horizontal` 可纠子集 **/153**：引擎口径，判据 `typo_char_to ∈ keyboard_map[typo_char_from]`
    （`librime/src/rime/dict/corrector.cc:32-65` 只有同行左右邻键）。其余 147 条是斜向，
    引擎按构造不可达，不得算作引擎缺陷。子集与判据见
    `corrector.cc` 的 `keyboard_map`（原 153 条清单在 `scratch/20261129-lead-review/` 内，该沙盒早于本轮清理、未留副本）。
- 门槛：长句档（8+ 汉字）top1 ≥ +3pp，且短输入（≤7 汉字）不回归；单次重排的自有时间 ≤ 2 ms。
- **扩容集（2026-11-30）**：五套（manifest 原在 `docs/reports/longsentence-correction-20261128/evidence/eval-scale/`，已随研究记录删除；语料本体已清理、按生成器固定种子重建）—— `clean3000`、`clean500.dev`、
  `typo600.horizontal`、`typo200.dev`、`typo200.double`，各配 `<set>.manifest.json`（行数、sha256、
  种子、源语料 revision、分档计数）。生成器 `build_eval_sets.py` 原在 `scripts/char-grammar/eval/`
  （已随评测脚本删除），固定种子 20261130；独立校验回查 4,500/4,500 句到源文档原文，1,000/1,000 条 typo 的邻键关系
  与 `corrector.cc` 的 `keyboard_map` 一致。LS-300 仍是历史对照集，两者分档不同，**总分不可相减**。
- 指标必须给 95% bootstrap 置信区间（1000 次重采样；脚本 `bootstrap_ci.py` 原在 `scripts/char-grammar/eval/`，已删除）；
  只报点估计视为口径不足，且任何"增益"要求 CI 下界 > 0。
- 调参只在 `*.dev` 集上做；`typo600` 与 `clean3000` 只用于报告。凡在报告集上调过参的结论，
  必须显式标注"调参后"，不得当作独立验证。
- 复算命令见报告第 5 节。

## 7. 已知限制

- typo 通道只覆盖**一处邻键替换**；删除/多打/换位不在内。
- **"typo 召回上限约 33%" 已于 `2026-11-30` 被推翻**（保留了原结论的错误之处，避免再犯）：
  当时的证伪只覆盖参数层（`max_sentences`、`sentence_cutoff_threshold`、`max_corrections_`、
  `kCorrectionCredibility`、`max_homophones` 单用），结论「必须把字符模型放进 `Rime::Grammar`」
  是对的，而这正是后来做的事。加上字符模型进 beam 后，LS-300 可纠子集 44→68（44.44%），
  独立的 600 行水平邻键集召回 55.17%。参数层的证伪结论仍然成立，不要再重复那些实验。
- 模型没有语义知识，专名与新词只有 unigram 支撑；`context=null` 时不建模跨句。
- `exact_main.max_sentences: 8` 与 `smart_corrector.max_sentences`（2026-12-10 起为 1，此前 4）都让整句搜索变宽。
  时延口径只有一处：按 [`sentence-correction-architecture.md`](sentence-correction-architecture.md)
  §5.3 的绝对判据（mean ≤ 35、p95 ≤ 90 ms/键）判分，2026-12-03 验收读数 29.51 / 68.42 ms/键（n=1100）。
  2026-11-28 的模拟器整串注入 ≈72 ms/键（开邻键通道）vs 26 ms/键（关）是更早的口径，已被那次
  验收取代，不要再按它判分。
- 评测语料是中文维基（百科体），日常聊天域的目标分布尚未覆盖。
