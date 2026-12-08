# 句子联想（下一词续写）：可行性结论

> 已改为本地自学习实现（相邻词 bigram，不依赖 `predict.db`），见 [`word-association.md`](word-association.md)。
>
> 状态：**判定为「本轮不可行」，未实现、未挂载、未暴露设置项。**
> 本文件记录判断依据、缺什么、以及将来要做时需要谁提供什么。行为主体仍是引擎插件
> `librime-predict`，宿主侧尚未接入任何入口。

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: association.sentence-retired

<!-- verified-by: app/src/test/java/com/liyu/ime/smart/WordAssociationControllerTest.kt -->


## 1. 结论先行

**「组件在、管线通、产品线全空」**：`librime-predict` 已编进 `librime_jni.so` 并在
`JNI_OnLoad` 里注册，但整条产品线缺三样东西，缺任何一样都只能得到「挂上也不崩、
静默没有候选」：

| 缺口 | 具体是什么 | 谁能补 |
|---|---|---|
| 1. 模型文件 `predict.db` | 仓库里没有任何 `predict.db`，也没有能生成它的可运行工具链 | 需要一次宿主（桌面）端 librime 构建，或外部提供成品 |
| 2. 语料 | `make_predict_data` 吃的是「词A\t词B\t频次」的二元组语料，仓库里没有 | 需要一份离线中文 bigram 语料及其许可 |
| 3. 宿主选项 | 没有 `setRuntimeOption("prediction", …)`，也没有 `switches:` 里的 `prediction` | 纯宿主，1 行 + yaml 3 行；可随时补 |

因此本轮**不写句子联想代码**，也不在设置里暴露成可点项（避免用户开了没效果）。

## 2. 依据（源码事实）

### 2.1 编译与注册：确实已经进库

- `app/src/main/jni/cmake/Rime.cmake:6` — `set(RIME_PLUGINS librime-lua librime-octagram librime-predict)`
- `app/src/main/jni/librime_jni/rime_jni.cc:28,34` — `rime_require_module_predict()`；同文件 `:327-331` 在 `JNI_OnLoad` 里 `declare_librime_module_dependencies()`
- `app/src/main/jni/librime-predict/src/predict_module.cc:14-16` — 注册名 `predictor` / `predict_translator`
- 出货库字符串含 `rime_require_module_predict` / `predict_translator`

结论：**挂载与开关都不需要重编 `librime_jni.so`**；重编只在「要区分联想候选的 type/视觉」时才需要（也可以走注释协议绕过）。

### 2.2 运行条件：四件套缺一不可

| 条件 | 代码位置 | 现状 |
|---|---|---|
| processors 里有 `predictor` | `predictor.cc:17-25`（构造函数连 `select_notifier` / `update_notifier`） | 全仓 yaml 零挂载 |
| translators 里有 `predict_translator` | `predict_translator.cc:25` 要求 segment `HasTag("prediction")` | 零挂载 |
| `prediction` 开关 | `predictor.cc:58` `ctx->get_option("prediction")` | 无 `switches:` 项、无宿主推送 |
| 可加载的 `predict.db` | `predict_engine.cc:81-104` | **不存在** |

`predict_engine.cc:81-104` 的失败模式是「静默」：库打不开 → `Create()` 返回 `nullptr` →
`Predictor` 拿空引擎 → `ProcessKeyEvent` / `OnContextUpdate` 全部早退（`predictor.cc:32-34,56-61`）。
所以「先挂上、事后再补模型」不是渐进上线，而是**假开关**。

### 2.3 模型格式：为什么不能就用仓库里的 `.gram`

| | `predict.db` | 仓库现有的 `wanxiang-lts-zh-hans.gram` |
|---|---|---|
| 格式标识 | `Rime::Predict/1.0`（`predict_db.cc:11`） | `Rime::Grammar/1.0`（`librime-octagram/src/gram_db.cc:10`） |
| 结构 | `Metadata{format, db_checksum, key_trie(Darts), value_trie(StringTable)}` + `Array<table::Entry>`（`predict_db.h:14-24`、`predict_db.cc:80-161`） | `Metadata{format, double_array(Darts)}`，**没有字符串表**（`gram_db.cc:59-103`） |
| 值语义 | 「上下文 key → 若干后继文本 + 权重」（`predict_engine.cc:63-69` 逐条 `GetEntryText`） | 「词对 → 一个整数分」`int(log(weight)*scale)`（`gram_db.cc:68`），用于**给已有候选打分** |
| 用途 | 产生下一词候选 | 重排当前整句候选（`octagram`） |
| 来源 | `tools/build_predict.cc` 读 `key text weight` 三元组，链接 `rime_library` + `rime_dict_library`（`tools/CMakeLists.txt:6-11`） | 上游万象模型，随包/下载分发（`smart/ModelManagerStore.kt:20-27`） |

两者不是同一种东西：`.gram` 里没有「后继文本列表」，要从它反推 `predict.db` 只能把 Darts
数组整个遍历出来按首词分组，再**重新生成** Darts 与 librime `StringTable` 二进制——
等于自己实现 `predict_db.cc` 的写入端，且没有任何本地手段验证产物能被引擎读回。

### 2.4 语料：没有可用的二元组数据

`tools/make_predict_data/src/main.rs` 的输入是每行 `词A\t词B\t频次`（或 `$ \t 首词 \t 频次`），
`data/sample.txt` 只有 34 行示例（`$	我	7`、`其	一	7` …），是给工具跑的**冒烟样本**，
不是模型。仓库内没有中文 bigram 语料；`app/src/main/assets/` 只有主题、词典、候选策略资产。

### 2.5 生成路径的真实门槛

`build_predict` 是**宿主可执行文件**，链接 librime 的 `rime_library` 与 `rime_dict_library`
（`tools/CMakeLists.txt`）。本仓库的 librime 只按 Android NDK 目标构建（`app/src/main/jni/cmake/Rime.cmake`），
没有桌面目标；也就是说「构建期生成」在当前工程里没有可执行的落点：

- 在 Gradle 构建里跑 → 需要桌面 cmake + librime 依赖（boost/darts/leveldb…）与一份语料，
  构建机环境不可控，且产物无法在本轮验证；
- 首次运行时在设备上生成 → 需要在 Android 上跑 `build_predict`（NDK 目标可以编，但要以可执行
  文件形式打包并在 `run-as`/应用私有目录执行，体积与机型兼容风险都高），
  且 sdcard 上没有语料；
- 纯 Python 复写 `predict.db` 写入端 → 要逐字节匹配 librime `MappedFile` 的 chunk 布局、
  `ShrinkToFit` 与 `StringTable` 二进制格式，且**本轮禁止构建、无法验证**。产出坏文件的后果
  是静默无候选（见 §2.2），属于「假实现」，因此不做。

## 3. 需要谁提供什么

| 方案 | 需要的输入 | 工作量与风险 |
|---|---|---|
| **A. 外部提供成品 `predict.db`**（推荐） | 一份符合 `Rime::Predict/1.0` 的库（上游 `librime-predict` 生态或自建），带来源与许可 | 宿主侧只剩「下载/随包 + 挂载 + 开关」，约 1 天；体积与首屏时延需实测 |
| B. 工程内加桌面构建目标 | 桌面 cmake + librime 源码 + bigram 语料 + 产物校验脚本（放 `tools/`） | 需要构建体系改动（`docs/BUILD.md` 级别），2~3 天；产物需真机验证 |
| C. 设备端生成 | NDK 编 `build_predict` + 语料随包 + 首次运行生成 | 体积/时长/兼容性都难控，不建议 |
| D. 宿主侧自造「下一词」 | 不经引擎：宿主维护 bigram 统计（用户自己打过的词对） | 与用户预期（通用续写）差距大，且是一套新的本地学习系统，另立项评估 |

无论走哪条，**候选区分**还可以二选一：
- 走注释协议（像 `\u2063local:correction|…` 那样标记联想行）→ 纯宿主，无需重编；
- 扩候选流线格式加 1 byte type → 需重编 `librime_jni.so`（`candidate_pool_stream.h` 的线格式）。

## 4. 本轮实际做了什么

- 不改任何 yaml（`prediction` 开关**不挂**），不改宿主选项推送，不加设置项。
- 结论固化在本文件与 `docs/INDEX.md` 的一行入口里，供下一轮直接接手。

## 5. 与数字联想的关系

两者共用候选条承载点，但**互不依赖**：

- 数字联想（宿主渲染，已生效）只在「无组合 + 数字串在」时注入，与句子联想不冲突；
- 若将来句子联想上线，排序契约见 `number-memory.md` §3 的让位规则与
  `CandidateOrdering` 的「只做受控交换、不改引擎下标」不变式：数字在前（确定性补全），
  续写在后（概率），两者不交错。
