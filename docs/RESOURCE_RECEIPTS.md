# 资源清单与来源校验

发布检查读取 Git 暂存区中的文件字节。来源凭据记录导入时的状态，发布清单记录当前出货的状态，两者不应混用。

## 293 项差异的核对结果

| 原检查报错数 | 原因 | 修正 |
| --- | --- | --- |
| 139 | 音频清单键已经包含 `.wav`，检查器又追加扩展名；其中另有 3 个已退役的合成音条目 | 按完整文件名读取；删除清单中的 `crisp.wav`、`soft.wav`、`deep.wav` 过期条目，现存 136 个音频的原清单哈希全部吻合 |
| 56 | 把 Mechvibes 初次裁切的哈希用于校验后来归一化的文件 | 保留导入凭据，出货字节使用最终清单哈希校验 |
| 80 | 没有读取已随包保存的 KBSim 导入凭据 | 同时读取两套来源记录；来源记录、最终清单与实际 WAV 必须对应，拒绝漏项和重复来源 |
| 12 | 原版 Trime 资源发生了已提交的替换：9 个退役、3 个修改 | 保留原版导入凭据；明确登记修改与替代文件，验证新哈希并要求退役文件不再出现在暂存区 |
| 4 | 仍要求旧 compact 模型，同时把当前 67.6 MiB 的千万键模型当作未审核数据 | 使用模型说明中已有的当前路径与 SHA-256；只有精确匹配的公开模型可豁免类型与 50 MiB 限制 |
| 2 | 已使用的应用图标与开屏视频未登记 | 图标加入明确图片列表；两项均固定 SHA-256，其他图片路径或 MP4 不因此获得许可。开屏视频已随开屏动画移除（2026-11-26），当前仅图标保持例外 |

这些差异不需要改写或删除现有音频、模型、原始数据和恢复备份。旧合成音的实际删除在 `ea0f0e6` 已完成，本次只清理遗留清单条目。

## 原版资源及本地修改

[`prebuilt-provenance.json`](../prebuilt-provenance.json) 保留 Trime 3.3.13 初次导入的哈希，未修改的原版资源继续逐项验证。构建生成的 `checksums.json` 不作为静态来源凭据。

原生库已改为本仓库自编译，当前出货的是 arm64-v8a 与 x86_64 两份 `librime_jni.so`。它们的字节、SHA-256、导出数与工具链记录只维护一份：`app/prebuilt/build-receipt.json`；`python scripts/check-repo-rules.py` 会核对该文件与磁盘字节一致（含每份库的 `Java_com_osfans_trime_*` 导出数），所以本页不再抄写哈希，避免两份清单各说各话。

[`resource-changes.json`](resource-changes.json) 将每项替换绑定到原始导入哈希，并登记当前哈希或替代文件：

- `4d8cbc7` 移除 Luna 词典、5 个 Luna 方案及 `pinyin.yaml`；`default.yaml` 和笔画反查改用万象。
- `2089a50` 移除两个不再使用的原版主题；当前主题为 `liyu-reference.trime.yaml`。
- 2026-12-10 纠错止血标定：出厂把 `grammar/delta_weight` 由 0.9 改为 **0**、`smart_corrector/max_homophones` 12 → **7**、`smart_corrector/max_sentences` 4 → **1**、`mixed_caps/max_sentences` 4 → **1**（`wanxiang.schema.yaml`；`wanxiang_flypy.schema.yaml` 由 `build_flypy_schema.py` 重生成，只有 `delta_weight` 一行差），`char_grammar_rerank` 的 app 默认值同时改为关。目的是收回纠错通道的**整句枚举**，让「修复句被插到第 2 位」不再出厂生效；原生库未重编，`replacements` 里万象方案的哈希随之更新（`6f7110b3…`）。同轮的候选分层与长度上界都在 Kotlin 侧，见 `docs/specs/candidate-layering.md`。
- 2026-12-10 纠错候选带 `⁣local:correction` 标记：`liyu_strict_local_repair` 此前只把裸拼写写进 `comment()`，它生成的修复行（`missing_letter`）和 `CompatibilityMatcher::Collect` 收下的兼容行（例如 `shurfa` 首屏的 `输入法`，读音 `shū rù fǎ`）在 App 侧都看不出是纠错——分层判不出、`[纠错]` 标不出现、反馈学习没有信号。现在两条通道都经 `core/pinyin_normalizer` 的 `MarkCorrectionComment` 在 comment 最前面写 `⁣local:correction|<原输入>|<候选读音>`，候选拼写仍是第三段，所以 `ExtractSpelling`、`char_grammar_filter::ReadingLetters` 与 `liyu_correction_*` 读到的字母与改前逐字相同，`liyu_neighbor_correction` 的输出字节不变。只有「读音与输入读音不同、且不是把输入往后接」的行才会被标记（`IsCorrectionReading`），所以正在输入中的补全行（`niha` → `你好`）与简拼行不会被误标。双 ABI 重编，回执与 `replacements` 同步。
- 2026-12-10 补标未带协议头的整跨度行：`script_translator@extra_main` 的整跨度 `phrase` 行（`shurfa` 的 `珊瑚绒`、`输入方案`）与 `simplifier` 产出的表情行此前没有协议头，App 侧一律按 L0 处理，把已经带标记的 `输入法`（整跨度 L2）挤到首屏第 6 位。新增原生过滤器 `liyu_correction_marker`（`filters/correction_marker_filter.{h,cc}`，注册名 `liyu_correction_marker`）挂在 `wanxiang.schema.yaml` 的 `engine/filters` **末尾**：它在 `liyu_char_grammar`（数读音字母）、`liyu_correction_evidence`（记录 comment）与 `uniquifier`（按文本去重）之后运行，包住 translation 逐行透传，**不新增、不删除、不重排、不加权**，只把 `⁣local:correction|<原输入>|<候选读音>` 写进 comment 最前面；判据是「候选跨满整段输入（`start()==0` 且 `end()>=输入长度`）」且「读音与输入读音不同、不是把输入往后接、按 LCS 至少保留 2/3 输入字母（`IsCorrectionReading`）」。拿不到读音（表情行 comment 为空）、注释不是纯拼写、读音等于输入读音的行一律不动，已带协议头的行不重复加；`ExtractSpelling`、`char_grammar_filter::ReadingLetters`、候选重排与 `CorrectionPresentation.parse` 读到的字母与改前逐字相同。双 ABI 重编，`replacements` 里两份 `.so` 与万象方案的哈希随之更新。
- `e5159a4` 修正 `opencc/s2t.json`，去掉未打包的词典引用。
- 2026-11-26 再次自编译：候选收集改为 SoA 候选池（三桶 + Last-wins 折叠），打分改为编译期线性权重表，批量候选改为单个零拷贝 `ByteBuffer` 过 JNI（新增两个导出，共 48 个）。
- 2026-11-28 再编译两个 ABI：新增 `liyu_char_grammar` 过滤器（字符 trigram 整句重排，模型经 `char_grammar` 资源加载，缺失即透传）与 `liyu_neighbor_correction` 的 `candidate_key_repair` 门；`wanxiang.schema.yaml` 的 `max_sentences` 由 3 提到 8、挂载邻键通道并新增 `char_grammar` 配置。字符模型本身不随包发布（默认开关关闭，模型按需放入用户目录），库与 schema 的新哈希见上表与 `resource-changes.json`。
- 2026-11-29 再编译两个 ABI：新增 `liyu_beam_char_grammar` 复合 grammar（字符三元增量进入 `Poet` 的 beam 打分，`cmake/LiyuPoetGrammar.cmake` 把 `<ns>/grammar/component` 的解析限定在 `smart_corrector` 预设），并把 `liyu_char_grammar` 的排序策略改为「第 1 位归精确通道、纠错整句只进第 2 位」且由 `char_grammar/repair_margin` 控制准入。两个开关仍为 0、`grammar/delta_weight` 仍为 0，因此出厂行为不变；本轮哈希见上表。
- 2026-12-02 两个 ABI 再重编一次（同日晚于 12/4 交付那一版）：音节格新增可选的触摸证据项（只在一档几何代价内重排，不占查询额度、不进代价预算），`liyu_pinyin_batch` 把它发在独立的 `strict_repair_touch` 属性上，`strict_repair_hints` 一字未改；**并恢复** `liyu_beam_char_grammar` 复合 grammar 与 `cmake/LiyuPoetGrammar.cmake`（此前删除被受控 A/B 否证：同一 APK 只改 `grammar/delta_weight` 的 0.0/0.9 就让 2200 条菜单里 2084 条、1100 条首行里 394 条变化）。`grammar/delta_weight` 由设备侧 `wanxiang.custom.yaml` 补丁改为出厂默认 **0.9**；librime 源码树与锁定提交的差异回到 `poet.h`/`poet.cc`/`script_translator.cc` + `corrector.cc` 的 `jump_pos` 修复，没有别的注入。同日再编一次：删除从未被任何 schema 挂载的 `liyu_sentence_model` filter（`app/src` 全树零引用，删前后 2200 条菜单一条未变），注册组件 14 → 13；源码侧的删除落在提交 `d41ca62`（2026-12-03）。
- 2026-11-26 退役 4 条 `.lua` 出货条目：`liyu_pinyin_batch`、`strict_compatibility`、`strict_local_repair`、`strict_repair_input` 已移出打包目录到 `work/lua-sources/`（生成器与对拍脚本的输入，该目录随后于 2026-12-08 随研究资料一并删除），不再随包发布，因此从 `replacements` 中删除而不是改写哈希。其中 `strict_local_repair.lua` 的旧条目本就与字节不符（记 `c5af885a…`，实为 `97c50a22…`），随退役一并消失。这些文件从未出现在 `prebuilt-provenance.json`（本项目新增而非导入），所以不能转入 `overrides`。
- 2026-11-24 用固定源码提交自编译的 `librime_jni.so` 替换原版 arm64 库，并新增 x86_64 库；源码提交与工具链见构建回执。

当前万象方案、词典入口及参考主题也有独立哈希。后续修改这些文件，应一起审查并更新变更记录；不能仅删除报错项。

## 按键音的两个处理阶段

目录：[`feedback-tones`](../app/src/main/assets/feedback-tones)。

- `recordings-provenance.json`：7 组 Mechvibes、56 个初次裁切样本，保留固定上游版本、原录音哈希、采样区间和初次输出哈希。
- `upstream-import.json`：10 组 KBSim、80 个导入样本，保留来源 URL、起音位置、增益和导入时哈希。
- `manifest.json`：最终 136 个 WAV 的哈希、采样率和样本数，名称包含扩展名。文件经过后续响度归一化，不能用前两个阶段的输出哈希代替。

检查器验证最终文件哈希与 PCM 格式，并要求每个 WAV 同时具有最终清单条目和唯一来源记录。原始导入哈希保持原值，不会被重写为最终哈希。此检查验证已保留凭据与当前发布文件的一致性，没有重新下载、重制全部上游录音。

## 明确审核的模型和媒体

- 千万键模型（`local-models/wanxiang-top10m.gram`，70,885,420 字节）：**不再纳入版本控制**。`.gitignore` 以 `*.gram` 拒绝它，构建时需要本地提供或按需下载（见 [`BUILD.md`](BUILD.md)「模型与词典资产」）。此前的审核记录保留在此：内容与 [`NOTICE.txt`](../app/src/main/assets/local-models/NOTICE.txt) 一致，SHA-256 为 `2b728a50…0512de`，完整原始模型保留在本地、未改动。
- `docs/images/app-icon-512.png`：`bfc9391` 引入的应用斗笠图标，与本地图标源包像素一致（PNG 编码不同），并检查 PNG 元数据。

应用图标和模型的固定哈希在 [`verify-publication.py`](../scripts/verify-publication.py)。私人词库、历史记录、备份、未审核模型、其他超大文件及其他视频继续被拒绝。

## 随包续词数据（通用后续词，V1.0.8）

目录：[`association`](../app/src/main/assets/association)。三份文件，生成脚本在
[`scripts/association`](../scripts/association)（纯 Python 标准库、离线、不联网）：

| 文件 | 来源 | 许可 |
| --- | --- | --- |
| `gram-pairs.tsv` | 从随包 `local-models/wanxiang-top10m.gram` 挖掘（`extract-gram-pairs.py`；`--limit-mb 3` 的体量闸门没触发） | 派生自万象 LTS 语法模型，模型本身为 CC BY 4.0（`app/src/main/assets/local-models/NOTICE.txt`）；随包时保留该模型的署名与 NOTICE |
| `curated-pairs.tsv` | 人工整理，并用 Tatoeba 中文语料做词级共现统计打 `tatoeba` 标记 | 本表 CC BY 4.0；统计来源与署名见 [`NOTICE-association.md`](../app/src/main/assets/association/NOTICE-association.md) |
| `gram-pairs.bin` | 由 `build-association-index.py` 从 `gram-pairs.tsv` 生成（magic `GAB1`，头部 + 每上下文 8 B 偏移表 + 行块） | 同上，派生物不额外引入来源 |

**体积、行数与上下文数不在本页维护**：`scripts/check-assets-consistency.py` 每次
`python scripts/verify.py` 都会重算并与实际文件对照（`.bin` 与 `.tsv` 的行数 / 上下文 /
maxCount 一致、`.tsv` 的 3 MiB 体量闸门、`NOTICE` 开头声明的计数与 `curated-pairs.tsv`
实测相等）。要数字，跑那个脚本或用 `--list` 看判定项；抄到这里只会多一处漂移。

- 运行时优先读 `.bin`；`.bin` 缺失、magic / 版本不符时回退逐行解析 `.tsv`
  （`GenericAssociationAssetSource`）。两条路径必须给出同一张表——**改完 tsv 要重跑索引脚本**，
  否则快路径与回退路径的联想结果会不一致；这条现在由 `check-assets-consistency.py` 的
  `bin-matches-tsv`（用真实构建器重编并逐字节比对）强制。
- 精选表的许可拆解：Tatoeba 中文句子导出 **CC BY 2.0 FR**，只做词级 bigram 统计、原句不随包、不复述；
  jieba 词典 **MIT**，只在构建期分词与取词频；OpenCC 繁简单字表 **Apache-2.0**，只在构建期做繁转简。
  署名文本、`tatoeba` / `curated` 的含义，以及「许可不明不采纳」的评估表（CCA、THUOCL、商业词库等）
  都在 `NOTICE-association.md` 里，随包分发时保留该文件。
- 生成顺序：`python scripts/association/extract-gram-pairs.py` 产出 tsv →
  `python scripts/association/build-association-index.py gram-pairs.tsv gram-pairs.bin` 产出索引 →
  需要复核片段比例时跑只读的 `analyze-next-quality.py`（不改表）。
- 复算前提：`wanxiang-top10m.gram` 不入版本控制（`.gitignore` 以 `*.gram` 拒绝），
  需本地放好或按需下载，见 [`BUILD.md`](BUILD.md)「模型与词典资产」。
- `NOTICE-association.md` 开头声明的行数与上下文数由 `check-assets-consistency.py` 的
  `notice-rows` / `notice-contexts` 对照 `curated-pairs.tsv` 实测值校验，改表时两处必须一起改；
  `build_pairs.py --check` 只校验表本身。

## 运行

先暂存准备提交的文件，再在仓库根目录执行：

```sh
python scripts/test_verify_publication.py
python scripts/verify-publication.py
git diff --cached --check
```

测试向内存副本注入缺失、篡改、来源遗漏、退役资源回流和私人文件，另用临时仓库验证读取暂存字节而非工作区文件。测试不修改手机数据或原始资源。
