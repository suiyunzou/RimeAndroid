# Lua 扩展全量迁移 C++ 原生插件（`rime_liyu`）实现方案

本规范定义将迁移前由 `wanxiang.schema.yaml` 挂载的 15 个 Lua 脚本（含 748 KB 的 `clean_correction_ranker_model.lua`）重写为 librime 原生 C++ 插件模块（`rime_liyu`）的架构契约、数据结构、组件映射与分阶段验收标准。这批脚本现均不再由出货 schema 挂载：多数源码原留在 `work/lua-sources/` 作迁移参照，该目录已于 2026-12-08 随研究记录删除（本文表格里的 `.lua` 文件名只作历史映射）；`local-dictionary/clean_local_dictionary.lua` 仍随 assets 出货、由 `LocalDictionaryIntegration` 拷进用户 `lua/` 目录给旧自定义配置兜底，而出货 schema 注入的是原生 `liyu_local_dictionary`。

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: native.module-register-count
diagnostic: native.load-modules

<!-- verified-by: app/src/test/java/com/liyu/ime/smart/FuzzyPinyinRulesTest.kt -->


目标是**彻底消除 `librime (C++) <-> librime-lua (Lua VM)` 的跨语言按键解释、协程切换、栈拷贝与大模型脚本解析开销**，在保持 M1–M9 + M4b 候选质量与逐字菜单 100% 兼容的前提下，达到主流原生实现的响应速度。

---

## 一、 核心结论与设计原则

1. **性能瓶颈根因**：
   - **会话冷启动与内存开销**：`clean_correction_ranker_model.lua` 为 748 KB（25,018 行）的 Lua Table 字面量，含 5,000 条单字 unigram 与约 20,000 条双字 bigram。每次引擎初始化 `require` 该文件需消耗 21–46 ms 做词法解析与哈希建表，并常驻数 MB 堆内存。
   - **高频跨边界调用开销**：`strict_local_repair.lua` 在校验严格读音时调用 `candidate:spans()`，经 `librime-lua` 构造 C++ 对象并逐项压入新建 Lua Table，真机实测单次调用约 **1 ms**（占满整次按键的时延预算）。
   - **按键级临时字符串风暴**：`clean_short_correction.lua` 对 $\le 11$ 字母输入每次生成最多约 570 个 1-edit 拼写变体，在 Lua 中产生数百次字符串拼接、内部化（interning）与切片比较。
2. **覆盖全部四类 Gear 组件（不仅是 Filter）**：
   - 迁移前那 15 个 Lua 脚本在 [`wanxiang.schema.yaml`](../../app/src/main/assets/shared/wanxiang.schema.yaml) 中分挂在 `Filter`、`Translator`、`Processor`、`Segmentor` 四个扩展点；当前出货 schema 已不再挂任何 `lua_*` 组件（`scripts/check-repo-rules.py` 的 `lua-components-retired` 规则会拦下回归），这四个扩展点现由 `liyu_*` 原生组件接住。
   - 仅重写 `rime::Filter` 只能覆盖末端过滤与重排（`emoji_gate`、`clean_correction_evidence`、`clean_correction_ranker`），而迁移前占按键与候选生成 90% 耗时的 `strict_local_repair` 与 `clean_short_correction` 都是 `rime::Translator`（后者已随短纠错通道删除，见 §5.2）。因此，`rime_liyu` 模块必须同时提供原生 `Filter`、`Translator`、`Processor`、`Segmentor`。
3. **静态编译进 `librime_jni.so`**：
   - 仓库已具备 `librime_jni.so` 自编译闭环（见 [`docs/BUILD.md`](../BUILD.md)）。新插件源码直接置于 `app/src/main/jni/librime_jni/liyu_plugin/`（处于 [`scripts/verify-publication.py`](../../scripts/verify-publication.py) 允许的 `app/src/main/` 发布树内），静态编入 `librime_jni.so`，在 [`rime_jni.cc`](../../app/src/main/jni/librime_jni/rime_jni.cc) 的 `declare_librime_module_dependencies()` 中通过 `rime_require_module_liyu()` 显式注册。

---

## 二、 迁移前 15 个 Lua 脚本盘点与 C++ 组件映射

### 2.1 主线激活组件（迁移前挂载于 `wanxiang.schema.yaml` 或动态补丁；现由同位置的 `liyu_*` 组件取代）

| 现有 Lua 脚本 | 体积 / 行数 | 当前 Schema 挂载名 | 目标 C++ 原生组件名 | C++ 基类 | 核心优化策略 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `strict_local_repair.lua` | 42.8 KB / 981 行 | `lua_translator@*strict_local_repair` | `liyu_strict_local_repair` | `rime::Translator` | 直接通过 `As<Phrase>( Candidate::GetGenuineCandidate(cand) )->spans()` 与 `As<Sentence>(...)->components()` 零拷贝读取音节顶点和词元边界；复用 `.rodata` 单字 unigram 表给前缀单字排序。 |
| ~~`clean_short_correction.lua`~~ | 19.3 KB / 452 行 | ~~`lua_translator@*clean_short_correction`~~ | ~~`liyu_short_correction`~~ | `rime::Translator` | **已删除（提交 `d41ca62`，2026-12-03）**：`translators/short_correction_translator.cc/.h`、`core/short_correction_index.cc/.h` 与索引资产 `clean_short_correction_index.bin` 一并删除；`liyu_module.cc` 不再注册 `liyu_short_correction`，出货 schema 的 `translators` 里也没有这个名字。现行替代见 §5.2：2–80 键由 `liyu_strict_local_repair` 的 `KeyRepairCandidates` 做单键邻键改写，3–80 键另由 `liyu_neighbor_correction` 覆盖，0–1 键无纠错通道。原「进程级内存映射 `SCI1` 索引 + 栈上 1-edit 变体」的设计随通道一起废弃。 |
| `emoji_gate.lua` | 29.5 KB / 1931 行 | `lua_filter@*emoji_gate` | `liyu_emoji_gate` | `rime::Filter` | `emoji` 开关开启时在 `Apply()` 入口**直接 `return translation;`**（零包装短路）；关闭时对编译期有序 `constexpr std::string_view kEmojiSet[1914]` 做 `std::binary_search`。 |
| `clean_correction_evidence.lua` | 19.1 KB / 538 行 | `lua_filter@*clean_correction_evidence` | `liyu_correction_evidence` | `rime::Filter` | `correction_diagnostics` 关闭时直接 `return translation;` 零开销短路；开启时在 C++ 层用固定大小二维栈数组计算 Damerau-Levenshtein 距离并输出 `CORRECTION_EVIDENCE\t{...}` 日志。 |
| `liyu_mixed_caps.lua` | 3.3 KB / 106 行 | `lua_processor@*liyu_mixed_caps*processor`<br>`lua_segmentor@*liyu_mixed_caps*segmentor`<br>`lua_translator@*liyu_mixed_caps*translator` | `liyu_mixed_caps_processor`<br>`liyu_mixed_caps_segmentor`<br>`liyu_mixed_caps_translator` | `rime::Processor`<br>`rime::Segmentor`<br>`rime::Translator` | 遵循 [`chinese-caps-composition.md`](chinese-caps-composition.md) 契约，拦截 `0x0100e000` 虚拟大写键码，将大写段映射为 `~` 查询 `mixed_caps` 的 `script_translator`，并在 C++ `Sentence` 词元上直接恢复原文。 |
| `liyu_pinyin_batch.lua` | 3.5 KB / 98 行 | `lua_processor@*liyu_pinyin_batch` | `liyu_pinyin_batch` | `rime::Processor` | 内联 `strict_repair_input.lua` 触点邻键提示（`0x01010000`），处理批量拼音事务（`0x0100e020`–`0x0100e080`）与后缀暂存（`0x0100e100`）。 |
| [`clean_local_dictionary.lua`](../../app/src/main/assets/local-dictionary/clean_local_dictionary.lua) | 2.3 KB / 52 行 | `lua_translator@*clean_local_dictionary` | `liyu_local_dictionary` | `rime::Translator` | 按首行 `# revision <id>` 增量热加载用户目录 `smart_imported.tsv`，以 `std::unordered_map<std::string, std::vector<Entry>>` 驻留并在 C++ 层直接产出 `clean_imported` 候选。 |

### 2.2 内部共享基础模块（消除 `require` 依赖）

| 现有 Lua 脚本 | 体积 / 行数 | 目标 C++ 核心模块 | 关键实现设计 |
| :--- | :--- | :--- | :--- |
| `clean_correction_ranker_model.lua` | **748 KB / 25,018 行** | `core/ranker_model_data.h`<br>`core/ranker_model.h/.cc` | 由构建脚本 `scripts/compile_ranker_model.py` 预编译为 `.rodata` 只读静态有序数组：<br>1. `kUnigramTable`（`UnigramEntry { uint32_t cp; double score; }`，5,000 条，每条约 16 B），按 UTF-32 codepoint 升序，`std::lower_bound` 查表 $< 15\text{ ns}$。<br>2. `kBigramTable`（`BigramEntry { uint64_t pair; double score; }`，20,000 条，每条约 16 B），按 `(uint64_t(cp1) << 32) \| cp2` 升序。<br>3. 只读段合计约 400 KB（5,000×16 + 20,000×16 = 400,000 B，两张表的条数以 `ranker_model_data.h` 为准），**加载耗时 0 ms，动态堆内存 0 B**。 |
| `clean_pinyin_syllables.lua` | 9.3 KB / 240 行 | `core/pinyin_syllables.h/.cc` | 1. 419 个全拼库存（实测 `kAllSyllables` 419 项、最长 6 字母）编译为紧凑固定分支 Trie（最大深度 6）。<br>2. `Analyze(std::string_view)` 在栈上用定长数组 `int8_t prefix[81]`（`prefix[i]` 对应前缀 `input[0..i)`，`kMaxInput = 80`）完成 DP 切分与回溯，耗时 $< 1\ \mu\text{s}$。<br>3. QWERTY 邻键距离平方（$\le 2.5625$）预计算为 `constexpr bool kNeighborMatrix[26][26]` 与 `constexpr std::string_view kNeighborsOf[26]`，查表 $O(1)$。 |
| `strict_compatibility.lua` | 7.3 KB / 186 行 | `core/compatibility_matcher.h/.cc` | 简拼/尾补与模糊音（`z_zh` / `legacy`）回退查询及 DFS 读音匹配。使用栈上 `bool visited[32][82][2]` 位表替代 Lua 字符串拼接的 `visited[index..':'..start..':'..abbreviated]` 哈希表。 |
| `strict_repair_input.lua` | 3.3 KB / 100 行 | 内联入 `processors/pinyin_batch_processor.h/.cc` | 监听 `Context::update_notifier`，用 C++ 定长数组保存最近 2 条触点邻键提示，同时同步 `strict_repair_hints` 属性以保持外部测试探针兼容。 |

### 2.3 候选重排与扩展模块（保持评测与测试探针兼容）

| 现有 Lua 脚本 | 体积 / 行数 | 目标 C++ 原生组件名 | C++ 基类 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `clean_correction_ranker.lua` | 13.0 KB / 320 行 | `liyu_correction_ranker` | `rime::Filter` | 12 维特征线性打分重排 Filter，直接调用 `RankerModel`、`PinyinSyllables` 与 `PinyinNormalizer`，保留 `\31ranker:...` 诊断注释格式。 |
| `clean_correction_context.lua` | 11.4 KB / 371 行 | `liyu_correction_context` | `rime::Filter` | 监听 `commit_notifier` / `option_update_notifier` / `unhandled_key_notifier`，在进程内维护最近 64 条上屏转移计数环形缓冲。 |
| ~~`clean_sentence_model.lua`~~ | 6.8 KB / 187 行 | ~~`liyu_sentence_model`~~ | `rime::Filter` | **已退役（提交 `d41ca62`，2026-12-03）**：中文「针对碎片化整句调用 `sentence_model` 子翻译器做二次探测」。这个 filter 从未被任何 schema 挂载，`app/src` 全树（yaml / kt / java）零引用，实测删除前后 2200 条菜单一条未变，因此组件与 423 行实现一并删除。 |
| `clean_neighbor_correction.lua` | 1.9 KB / 53 行 | `liyu_neighbor_correction` | `rime::Translator` | 包装 `smart_corrector` 产出的邻键候选为 `ShadowCandidate("neighbor_correction", ...)`。 |

---

## 三、 原生插件架构与数据流对比

```mermaid
flowchart TB
    subgraph Legacy["传统架构：librime + librime-lua 外挂（高开销）"]
        direction LR
        K1["按键 processKey"] --> P1["Lua Processor<br/>(C↔Lua 栈转换)"]
        P1 --> S1["Lua Segmentor"]
        S1 --> T1["Lua Translator<br/>(strict_local_repair / short_correction)"]
        T1 <-->|"每次 query / iter / spans()<br/>跨边界 pcall + 临时 Table/String"| N1["C++ script_translator"]
        T1 --> F1["Lua Filter<br/>(emoji_gate / ranker / evidence)"]
        M1[("748 KB ranker_model.lua<br/>初始化解析 25,018 行 Lua 表")] -.-> T1
        M1 -.-> F1
    end

    subgraph Native["目标架构：rime_liyu 纯 C++ 原生流水线（零解释器开销）"]
        direction LR
        K2["按键 processKey"] --> P2["C++ Processor<br/>(liyu_pinyin_batch / mixed_caps)"]
        P2 --> S2["C++ Segmentor<br/>(liyu_mixed_caps_segmentor)"]
        S2 --> T2["C++ Translator<br/>(liyu_strict_local_repair / liyu_neighbor_correction)"]
        T2 <-->|"直接 C++ 指针访问<br/>Phrase::spans() / Sentence::components()"| N2["C++ script_translator"]
        T2 --> F2["C++ Filter<br/>(liyu_emoji_gate / ranker / evidence)"]
        M2[(".rodata 静态表<br/>约 400 KB ranker 模型 + emoji 表；SCI1 索引已随短纠错通道删除")] -.-> T2
        M2 -.-> F2
    end
```

---

## 四、 源码目录布局与构建接入

### 4.1 目录规划

遵循 [`scripts/verify-publication.py`](../../scripts/verify-publication.py) 白名单约定（`app/src/main/jni/librime*` 为本地构建输入不入库，`app/src/main/jni/librime_jni/` 随仓库发布），所有新增 C++ 代码均放在 `app/src/main/jni/librime_jni/liyu_plugin/` 下：

```text
app/src/main/jni/librime_jni/
├── CMakeLists.txt
├── rime_jni.cc                          # 在 declare_librime_module_dependencies() 增加 rime_require_module_liyu()
└── liyu_plugin/
    ├── liyu_module.cc                   # RIME_REGISTER_MODULE(liyu)，统一注册 15 个原生组件
    ├── core/
    │   ├── pinyin_syllables.h/.cc       # 419 音节 Trie、DP 切分 Analyze()、26×26 邻键矩阵
    │   ├── pinyin_normalizer.h/.cc      # 声调剥离（ā→a, ü→v）、comment 拼写提取、Damerau-Levenshtein
    │   ├── compatibility_matcher.h/.cc  # 简拼/模糊音回退查询与读音对齐匹配
    │   ├── candidate_pool.h/.cc         # 候选池与零拷贝候选流
    │   ├── char_grammar_model.h/.cc     # 字符三元组模型
    │   ├── linear_scorer.h/.cc          # 线性打分
    │   ├── number_memory.h/.cc          # 号码记忆存储
    │   ├── ranker_model_data.h          # 由脚本从 748 KB lua 生成的 constexpr Unigram/Bigram 静态表
    │   └── ranker_model.h/.cc           # O(log N) 查表接口：UnigramScore() / BigramScore() / PrefixWeight()
    ├── filters/
    │   ├── emoji_gate_data.h            # 由脚本生成的 constexpr std::string_view 有序表
    │   ├── emoji_gate_filter.h/.cc
    │   ├── correction_evidence_filter.h/.cc
    │   ├── correction_ranker_filter.h/.cc
    │   ├── correction_context_filter.h/.cc
    │   └── char_grammar_filter.h/.cc
    ├── grammar/
    │   └── beam_char_grammar.h/.cc      # liyu_beam_char_grammar，由 cmake/LiyuPoetGrammar.cmake 接入 librime
    ├── translators/
    │   ├── strict_local_repair_translator.h/.cc
    │   ├── mixed_caps_translator.h/.cc
    │   ├── local_dictionary_translator.h/.cc
    │   ├── neighbor_correction_translator.h/.cc
    │   └── number_memory_translator.h/.cc
    ├── processors/
    │   ├── pinyin_batch_processor.h/.cc
    │   ├── mixed_caps_processor.h/.cc
    │   └── number_memory_processor.h/.cc
    └── segmentors/
        └── mixed_caps_segmentor.h/.cc
```

> 上述目录树是当前实际布局（迁移已完成）。`translators/short_correction_translator.h/.cc` 与 `core/short_correction_index.h/.cc` 曾按本方案落地，2026-12-03 随短纠错通道删除（提交 `d41ca62`），现已不在目录里。
>
> `liyu_module.cc` 现注册 15 个组件，按扩展点分类：filter 5（`liyu_emoji_gate`、`liyu_correction_evidence`、`liyu_correction_ranker`、`liyu_correction_context`、`liyu_char_grammar`）、grammar 1（`liyu_beam_char_grammar`）、translator 5（`liyu_strict_local_repair`、`liyu_mixed_caps_translator`、`liyu_local_dictionary`、`liyu_neighbor_correction`、`liyu_number_memory`）、processor 3（`liyu_pinyin_batch`、`liyu_mixed_caps_processor`、`liyu_number_memory_processor`）、segmentor 1（`liyu_mixed_caps_segmentor`）。其中 `liyu_correction_ranker` 与 `liyu_correction_context` 在 `wanxiang.schema.yaml` 的 `engine:` 段里没有任何挂载点（schema 注释写明它们被编进 `librime_jni` 但不在任何 `engine/filters` 列表里），只服务 `liyu_correction_evidence` 的诊断记录。

### 4.2 CMake 与模块注册改动

1. **`app/src/main/jni/librime_jni/CMakeLists.txt`**：
   用 `aux_source_directory` 把 `liyu_plugin`（含根目录的 `liyu_module.cc`）、`liyu_plugin/core`、`liyu_plugin/filters`、`liyu_plugin/grammar`、`liyu_plugin/translators`、`liyu_plugin/processors`、`liyu_plugin/segmentors` 汇入 `RIME_JNI_SOURCES`。
2. **`app/src/main/jni/librime_jni/rime_jni.cc`**：
   ```cpp
   extern void rime_require_module_lua();
   extern void rime_require_module_octagram();
   extern void rime_require_module_predict();
   extern void rime_require_module_liyu();

   static void declare_librime_module_dependencies() {
     rime_require_module_lua();
     rime_require_module_octagram();
     rime_require_module_predict();
     rime_require_module_liyu();
   }
   ```
   > **保留 `librime-lua` 模块的原因**：虽然随包 Schema 不再挂载任何 Lua 脚本，但保留 `librime-lua` 注册可确保用户在 `custom.yaml` 中自行编写的外部 Lua 扩展不崩，且在 A/B 性能对比测试时可通过 Schema 开关随时回切对照。

---

## 五、 关键算法与行为契约（防走偏清单）

重写为 C++ 时，必须严格遵守 [`docs/ROADMAP.md`](../ROADMAP.md) M1–M9 + M4b 验证通过的每一条边界条件，**严禁在迁移过程中顺手改策略或阈值**：

### 5.1 `PinyinSyllables` 与声调归一化 (`core/`)
- **独立叹词约束**：`m`、`n`、`ng`、`hm`、`hng` 五个音节只有在位于输入串首尾或紧邻分隔符 `'` 时才算合法音节（`STANDALONE` 规则，见 `clean_pinyin_syllables.lua:33-60`），夹在长输入中间的裸辅音不得切分为独立音节。
- **最少音节数回溯**：`Analyze(input)` 的 `prefix[i]` 记录前缀 `input[0..i)` 的**最少**音节数；`Backtrace` 从末尾向前回溯，找出满足 `prefix[stop] == prefix[first - 1] + 1` 且 `WordEdge(first, stop)` 的顶点序列 `vertices`（0-based 字节偏移，首项为 `0`，末项为 `input.size()`）。
- **未完成尾音节判定 (`incomplete_tail`)**：当 `prefix[size]` 无解时，检查末尾 `1..5` 字节是否为某个非独立音节的真前缀且前段 `prefix` 有解。
- **声调剥离 (`NormalizeSpelling`)**：必须同时处理预组字符（`āáǎà...ü`）与组合附加符号（`ü` + `\xcc\x84` / `\xcc\x81` / `\xcc\x8c` / `\xcc\x80`）、数字声调 `[1-5]`、弯引号 `’‘` 及空白符，剥离后若含非 `[a-z]` 字符则返回空串。

### 5.2 短词纠错通道：已删除（原 `LiyuShortCorrectionTranslator`）
- **删除时点**：`clean_short_correction.lua` 的原生实现 `translators/short_correction_translator.cc/.h`、`core/short_correction_index.cc/.h` 与索引资产 `clean_short_correction_index.bin` 于 2026-12-03 一并删除（提交 `d41ca62`）。`liyu_module.cc` 不再注册 `liyu_short_correction`，出货 schema 的 `translators` 里没有这个名字，`short_correction` 开关已从 schema 与 `SmartLanguageOptions.apply()` 移除（源码注释只保留「它曾是一个没人置位的开关」这段历史）。
- **随实现失效的边界条件**：原门槛常量与分支名 `LITERAL_SYLLABLE_GATE`、`IDENTITY_QUALITY_FLOOR`、`LONG_INPUT_LEN`、`MIN_LENGTH_GATE_INPUT`、`StrictFullReading`、`IdentityNoLonger` 只存在于已删除的 Lua/C++ 代码里，**现行源码树中不存在，不得再作为判据引用**；本节不再给出它们的数值。
- **现行替代（按当前代码实测）**：
  1. 2–80 键的整段输入由 `liyu_strict_local_repair` 内的 `KeyRepairCandidates` 做单键邻键改写：`KeyRepairReady` 要求 `2 <= input.size() <= 80`、全小写 ASCII、`ctx->input() == input`、`ctx->caret_pos() == input.size()`、整段覆盖，且 `smart_correction` 开、`smart_sensitive_input` / `ascii_mode` / `strict_local_repair_disabled` 全关。它刻意不套 `Eligible` 的 `kMinInput = 12` 下限，所以短输入同样进入这条路径，结果放在字面 leader 之后。
  2. 3–80 键由 `liyu_neighbor_correction` 包装 `smart_corrector` 的候选（`kMinInput = 3`、`kMaxInput = 80`），产出 `neighbor_correction` 标注的 `ShadowCandidate`。
  3. 0–1 键没有纠错通道：上面两条的最小长度分别是 2 与 3。
- **未覆盖 / 待实测**：删除前后短输入菜单的逐字对比没有留档；旧结论里 4–11 键带的短纠错命中例子明确写着「删除后没有重测」，不能继续当作现行判据。2–11 键带当前的实际召回**待实测**。

### 5.3 `LiyuStrictLocalRepairTranslator`（主翻译器与 M1–M9 策略）
- **严格读音校验 (`VerifiedReading`)**：
  - 仅接受 `cand->start() == start && cand->end() == start + spelling.size()`，且 `type` 为 `phrase`、`user_phrase` 或 `sentence`。
  - 从 `cand->comment()` 提取归一化音节 token 列表，必须全为合法音节。
  - 取 `Candidate::GetGenuineCandidate(cand)` 的 `spans().vertices()`，顶点数必须等于 `tokens.size() + 1`，且每段 `[left, right)` 切片去掉 `'` 后与对应 token 完全相等。
  - **单音节快速路径 (`TypoReading`)**：当 `#tokens == 1` 时，只需校验 `tokens[0] == head`，无需调用 `spans()`。
- **M1/M6/M8/M9 前缀分段候选 (`YieldPrefix`)**：
  - 触发条件：全长候选数 `full_count <= 6`（`THIN_MENU`）且局部修复通道可用（`smart_correction` 开、未设 `strict_local_repair_disabled`）。该路径曾由 `candidate_prefix_diversity` 开关控制，该开关已删除。
  - 动态宽度（M9）：当 `full_count <= 3`（`PREFIX_WIDE_BELOW`）或 `candidate_prefix_wide` 开启时，总上限 `limit = 8`、每边界上限 `per_boundary = 4`；否则 `limit = 6`、`per_boundary = 3`。
  - 回退深度：`depth = min(3, syllable_count - 1)`，从长到短遍历 `vertices[vertices.size() - 1 - drop]`。
  - 混合排序（M8）：当 `!candidate_prefix_rank_legacy` 时，多字候选立即产出（最多产出 `limit - 1` 条，为单字留至少 1 个槽位）；单字候选收集后按 `RankerModel::PrefixWeight(text)` 降序（同分保序）排列，权重 $< -7.5$（`PREFIX_SINGLE_FLOOR`）的弱单字仅在**已经产出过至少 1 个单字之后**才丢弃。
- **M2 解析成功纠错 (`YieldParseRepair`)**：
  - 在 `YieldFullPinyin` 产出全长候选后、`YieldPrefix` 之前执行（需 `candidate_parse_repair` 开启且 $L \ge 12$）。
  - 仅保留编辑后仍 `complete` 且**音节数不变**的 `structural_edits`，按音节边界位移总和 `SegmentationShift` 升序取前 6 条查询 `exact_main`，取位移最小且唯一文本的候选包装为 `ShadowCandidate(..., "local_correction", text, "\xe2\x81\xa3local:correction|" + input + "|" + reading, false)`。
- **M5 邻键整句纠错 (`KeyRepairCandidates`)**：
  - 在 $L < 12$ 且 `Analyze(input).complete == false` 的短词分支中，当 `compatibility` 首候选为空或为简拼扩展（`AbbreviatedReading`：comment 归一化字母总数 $> L$）时触发。
  - 遍历每个位置尝试 `kNeighborsOf[input[i]]`，若替换后整串 `Analyze(variant).complete == true`，查 `pinyin_main` 前 8 条取首条通过 `VerifiedReading` 的候选，最多产出 1 条（`KEY_REPAIR_LIMIT = 1`）。
  - 三条保护：`leader` 为前缀候选（`leader->end() != segment.end`）时不抢；`leader` 为单字时不抢；`compatible` 为空时放到 `exact_main` 之后（`trailing`）。
- **M7 错拼分段前缀 (`YieldTypoPrefix`)**：
  - 在 $L < 12$ 且 `Analyze(input).complete == false` 的分支末尾执行（需 `candidate_typo_prefix` 开启）。
  - 先取最长合法字面前缀 `edge`（`analysis.prefix[edge]` 有解且 $2 \le \text{edge} < L$）查 `pinyin_main` 产出最多 3 条（`TYPO_PREFIX_LIMIT = 3`）；若产出为 0，再尝试一次等长相邻字母交换（`RepairedSpelling`），取音节数最少（$\ge 2$）的合法变体首音节边界 `vertices[1]` 查询 `pinyin_main`，将返回候选的 `set_end(edge)` 锚定在用户实际输入的字节偏移上。

---

## 六、 Kotlin 宿主与配置文件同步清单

将 Schema 从 `lua_*` 切换为 C++ 原生组件时，必须同步更新以下 4 处，并**同时兼容新旧组件名**以防止自定义配置或测试断链：

1. **[`app/src/main/assets/shared/wanxiang.schema.yaml`](../../app/src/main/assets/shared/wanxiang.schema.yaml) 的 `engine:` 段**（按段名定位，不按行号；段内顺序本身是契约）：
   ```yaml
   engine:
     filters:
     - simplifier@emoji
     - simplifier@traditionalize
     - liyu_emoji_gate
     - uniquifier
     - liyu_char_grammar
     - liyu_correction_evidence
     processors:
     - liyu_mixed_caps_processor
     - ascii_composer
     - liyu_pinyin_batch
     - recognizer
     - key_binder
     - liyu_number_memory_processor      # 必须排在 speller 之前
     - speller
     - punctuator
     - selector
     - navigator
     - express_editor
     segmentors:
     - liyu_mixed_caps_segmentor
     - ascii_segmentor
     - matcher
     - abc_segmentor
     - punct_segmentor
     - fallback_segmentor
     translators:
     - liyu_mixed_caps_translator
     - liyu_number_memory
     - punct_translator
     - liyu_strict_local_repair
     - liyu_neighbor_correction
     - script_translator@extra_main
     - table_translator@personal
     - table_translator@learned_english
     - table_translator@english
     - table_translator@mixed
     - table_translator@emoji_pinyin
   ```

   > 这段是出货值，**以 [`wanxiang.schema.yaml`](../../app/src/main/assets/shared/wanxiang.schema.yaml) 的 `engine:` 为准**。
   > 迁移完成后 `liyu_short_correction` 已随 `short_correction_translator.cc`（提交 `d41ca62`，2026-12-03）删除，
   > `liyu_char_grammar`、`liyu_number_memory`、`liyu_neighbor_correction`、`extra_main` 是后来补进去的。
2. **[`app/src/main/java/com/liyu/core/Rime.kt`](../../app/src/main/java/com/liyu/core/Rime.kt)**：
   - `pinyinEdgeSupported()`：检查 `translators` 包含 `"liyu_strict_local_repair"` **或** `"lua_translator@*strict_local_repair"`。
   - `PINYIN_PROCESSORS`：允许槽位 0 为 `"liyu_mixed_caps_processor"` 或 `"lua_processor@*liyu_mixed_caps*processor"`，槽位 2 为 `"liyu_pinyin_batch"` 或 `"lua_processor@*liyu_pinyin_batch"`。

   > 这两个位置原本按行号引用（330 / 1005–1012），已随代码移动失效。**按符号名查，不要按行号。**
3. **[`app/src/main/java/com/liyu/ime/smart/LocalDictionaryIntegration.kt`](../../app/src/main/java/com/liyu/ime/smart/LocalDictionaryIntegration.kt)**：
   - `addTranslator()` 默认注入 `- liyu_local_dictionary`，并识别已有的 `lua_translator@*clean_local_dictionary` 避免重复注入；同时更新 [`DictionaryModelManagementTest.kt`](../../app/src/test/java/com/liyu/ime/smart/DictionaryModelManagementTest.kt)。
4. **解决老用户 `files/rime/lua` 影子副本遮蔽问题（[`docs/ROADMAP.md` §8](../ROADMAP.md#8-产品级待办2026-11-24-结项归档)）**：
   - 切换为 `liyu_*` 原生组件名后，引擎直接从 `Registry::instance()` 查找 C++ 组件，**天然免疫老设备 `files/rime/lua/` 下残留的旧版同名 `.lua` 文件遮蔽**。

---

## 七、 分阶段实施与验证路线图

新对话接手执行时，按以下 4 个阶段推进，每阶段完成后验证通过再进下一阶段：

### Stage 1：数据预编译脚本与 `core/` 基础库
1. 编写 `scripts/compile_ranker_model.py` 与 `scripts/compile_emoji_gate.py`，从现有 `clean_correction_ranker_model.lua` 和 `emoji_gate.lua` 生成 `ranker_model_data.h` 与 `emoji_gate_data.h`（若脚本需入库，同步登记到 [`scripts/verify-publication.py`](../../scripts/verify-publication.py) 的 `SCRIPTS` 白名单）。
2. 实现 `core/pinyin_syllables.cc`、`core/pinyin_normalizer.cc`、`core/compatibility_matcher.cc`、`core/ranker_model.cc`。（`core/short_correction_index.cc` 当时确实落地过，2026-12-03 随短纠错通道删除（提交 `d41ca62`），现行目录里已无这个文件。）
3. 跑通原生源码拉取（`pwsh -File scripts/fetch-native-sources.ps1`）与 CMake 编译。

### Stage 2：Filter 组件 C++ 化（Lua 端口现为 4 个）
1. 实现 `LiyuEmojiGateFilter`、`LiyuCorrectionEvidenceFilter`、`LiyuCorrectionRankerFilter`、`LiyuCorrectionContextFilter`。（`LiyuSentenceModelFilter` 也曾按此计划落地，2026-12-03 随 `liyu_sentence_model` 退役删除（提交 `d41ca62`）；`liyu_char_grammar` 是迁移后新增的第 5 个 filter，不在 Lua 映射表里。）
2. 核对 `CORRECTION_EVIDENCE\t` JSON 字段与 `\31ranker:` 注释格式与原 Lua 逐字符一致。

### Stage 3：Translator / Processor / Segmentor 全量 C++ 化与宿主切换
1. 实现 `LiyuStrictLocalRepairTranslator`、`LiyuMixedCapsProcessor/Segmentor/Translator`、`LiyuPinyinBatchProcessor`、`LiyuLocalDictionaryTranslator`、`LiyuNeighborCorrectionTranslator`。（`LiyuShortCorrectionTranslator` 曾按此计划落地，2026-12-03 随通道删除（提交 `d41ca62`）；`LiyuNumberMemoryTranslator`、`LiyuNumberMemoryProcessor`、`LiyuBeamCharGrammar` 是迁移后补进来的组件。）
2. 在 `liyu_module.cc` 统一注册全部组件（现为 15 个：filter 5 / grammar 1 / translator 5 / processor 3 / segmentor 1），更新 `wanxiang.schema.yaml`、`Rime.kt`、`LocalDictionaryIntegration.kt`。

### Stage 4：双 ABI 原生库重建、A/B 验收与回执同步
1. **重建 `arm64-v8a` 与 `x86_64` 的 `librime_jni.so`**：
   ```powershell
   # prebuilt 里的 .so 在场时 Gradle 不会配置 CMake，必须先移走（见 docs/BUILD.md）
   Move-Item app\prebuilt\arm64-v8a\librime_jni.so $env:TEMP -Force
   Move-Item app\prebuilt\x86_64\librime_jni.so $env:TEMP -Force
   $env:BUILD_ABI='arm64-v8a,x86_64'
   ./prepare-build.ps1 -Tasks ':app:assembleRelease'
   Copy-Item app\build\intermediates\stripped_native_libs\release\stripReleaseDebugSymbols\out\lib\arm64-v8a\librime_jni.so app\prebuilt\arm64-v8a\ -Force
   Copy-Item app\build\intermediates\stripped_native_libs\release\stripReleaseDebugSymbols\out\lib\x86_64\librime_jni.so   app\prebuilt\x86_64\ -Force
   ```
   取回后核对 `sha256` 变化，否则说明 C++ 没重编。
2. **模块加载**：`RIME_REGISTER_MODULE(liyu)` 只把模块登记进 `ModuleManager`，真正执行 `rime_liyu_initialize()` 的是 `LoadModules()`；而默认模块表来自 librime 的 `RIME_EXTRA_MODULES`（`(lua)(octagram)(predict)`），**不含 `liyu`**。因此必须在 `rime_jni.cc` 的 `Rime::startup()` 里、`rime->initialize()` 之后显式 `rime::LoadModules({"liyu", nullptr})`，否则 15 个组件全部创建失败、中文候选整链路消失。
3. **更新构建回执与资源清单**：
   - 更新 [`app/prebuilt/build-receipt.json`](../../app/prebuilt/build-receipt.json) 中两份 `.so` 的 `size` 与 `sha256`。
   - 更新 [`docs/resource-changes.json`](../resource-changes.json) 的 `replacements` 与 `overrides`（若退役 `.lua` 资产，在 `overrides` 中登记 `status: "removed"` 与 `reason`）。
4. **四项必过验收门禁**：
   - **JVM 单元测试**：`.\gradlew.bat :app:testDebugUnitTest` 全绿。
   - **设备菜单逐字一致性（铁律）**：在 `emulator-5554` (x86_64) 运行 `CandidateMenuProbeDeviceTest`（全部 27 项测试）及 `CandidateAndFlypyNativeDeviceTest`，断言 D13 冻结集 **948/948 行候选菜单与 Lua 基线逐字一致**（单候选 11 行、平均可见候选 5.58）。「首位命中 558」这一口径在当前 `d13-corpus.json` 上不可复算：实测 `top1==target` 为 537、`target ∈ 前 6` 为 577，两侧相同；报告须写明所采用的定义。2026-11-25 追加：同一组用例在 arm64 真机 `deb38902` 上用相同命令复跑，结论一致（941/948、27/27、7/7），且 **arm64 原生 vs x86_64 原生 948/948 逐字一致**，即候选结果与 ABI 无关。 <!-- verified-by: app/src/androidTest/java/com/liyu/ime/smart/CandidateMenuProbeDeviceTest.kt#dumpExtendedLengthMenus -->
   - **原生时延 A/B 实测**：运行 `measurePrefixLatency`、`measureKeyRepairLatency`、`measureTypoPrefixLatency`，记录 C++ 原生组件相对于 Lua 解释器的时延下降数据并按 [`docs/reporting/FIGURE-GUIDE.md`](../reporting/FIGURE-GUIDE.md) 生成对比图。
   - **发布合规检查**：运行 `python scripts/verify-publication.py` 与 `python scripts/test_verify_publication.py`；前者对整库既有历史问题仍会报错（2026-11-25 基线：HEAD 上 120 条，均为 `outside publication scope`/`local Windows path`/既有资产 receipt），因此以「本次改动路径 0 条错误」+ 后者 25 项全绿为判据，并把两侧计数写进报告。
