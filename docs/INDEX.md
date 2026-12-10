# 文档索引

**想知道 X，就来这里找 Y。** 本页是全部项目文档的唯一入口，按「你想做什么」组织，不按文件组织。

三条约定：

- `README.md` 只做对外介绍（是什么、看界面、怎么装），不放构建细节与内部流程。
- 本页负责导航；内容各自留在对应文档里，避免同一事实写两遍而逐渐互相矛盾。
- 仓库只放当前有效的内容；历史证据在外部归档，由 [`ARCHIVE.md`](ARCHIVE.md) 索引。

---

## 一、按目的查找

### 我只是想用这个输入法

| 想做的事 | 去哪 |
| --- | --- |
| 下载安装包 | [GitHub Releases](https://github.com/suiyunzou/RimeAndroid/releases) |
| 学会各功能怎么用 | [`USAGE.md`](USAGE.md) |
| 了解键盘布局与按键 | [`KEYBOARD_LAYOUT.md`](KEYBOARD_LAYOUT.md) |
| 看界面截图 | `docs/images/` |
| 知道哪些版本验证过 | [`VALIDATION.md`](VALIDATION.md) |

### 我要编译或改代码

| 想做的事 | 去哪 |
| --- | --- |
| 日常构建、环境要求 | [`BUILD.md`](BUILD.md) |
| 重建原生库（librime_jni.so） | [`BUILD.md`](BUILD.md)「原生库构建」 |
| 还原原生源码树 | [`native-source-lock.json`](native-source-lock.json) + `scripts/fetch-native-sources.ps1` |
| 改包名、动 JNI 前必读 | [`BUILD.md`](BUILD.md)「为什么 `com.osfans.trime` 这个包名还在」 |
| 为什么仓库里没有补丁文件 | [`BUILD.md`](BUILD.md)「没有补丁是现状」 |
| 面向实现的公开行为契约 | `docs/specs/` |
| 长句纠错（整句重排、模型格式、开关）契约 | [`specs/long-sentence-correction.md`](specs/long-sentence-correction.md) |
| 长句拼音纠错的架构与验收（两条生成路径、第 2 位契约、本地化准入、五条不变式、三个固定宽度闸门、测量陷阱） | [`specs/sentence-correction-architecture.md`](specs/sentence-correction-architecture.md) |
| 字符模型进入诗人搜索（`liyu_beam_char_grammar`，出厂 λ=0.9） | [`specs/char-grammar-poet.md`](specs/char-grammar-poet.md) |
| 候选数量、组合光标、触控时序的契约与门槛 | [`specs/candidate-caret-touch.md`](specs/candidate-caret-touch.md) |
| 候选分层呈现（L0/L1/L2：层内保序、不改 translator 相对顺序、不发明权重；长度上界兜底；纠错反馈只做层内升降权） | [`specs/candidate-layering.md`](specs/candidate-layering.md) |
| Lua 脚本迁移 C++ 原生插件方案 | [`specs/native-cpp-lua-migration.md`](specs/native-cpp-lua-migration.md) |
| SoA 候选池与零拷贝候选流（三桶 / Last-wins 折叠 / JNI 线格式） | [`specs/candidate-pool-stream.md`](specs/candidate-pool-stream.md) |
| 数字串记忆补全（数字联想：前缀补全打过/复制过的号码，候选条让位与长按忘记） | [`specs/number-memory.md`](specs/number-memory.md) |
| 词联想（本地自学习二元联想：相邻词共现、排序与衰减、门控、TSV 上限与淘汰；V1.0.8 起叠加随包通用后续词） | [`specs/word-association.md`](specs/word-association.md) |
| 句子联想（下一词续写）为什么本轮不做、缺模型/语料/选项 | [`specs/sentence-association.md`](specs/sentence-association.md) |
| 中文大写混合缓冲契约 | [`specs/chinese-caps-composition.md`](specs/chinese-caps-composition.md) |
| 中文模式英文词候选与中英混排契约（不成拼音才查词、前缀补全、混排合成、大小写归一、点选整段替换） | [`specs/english-word-candidates.md`](specs/english-word-candidates.md) |
| 横屏几何契约（224 dp 总高、32 dp 键高、悬浮 278×236、中缝 145、字号与配色、候选行/工具行同槽互斥、零 inset 六条判据、`default_land` 生效条件） | [`specs/landscape-ime-geometry.md`](specs/landscape-ime-geometry.md) |
| 看懂项目全貌（架构图 + 拼音→候选上屏流程图） | [`specs/architecture.md`](specs/architecture.md) |
| 键名映射表怎么生成的 | `codegen/`（KSP 处理器，产出 `app/build/generated/ksp/…/RimeKeyMapping.kt`） |
| 构建约定在哪里改 | `build-logic/convention/src/`（composite build，见下） |
| 出货字体从哪来 | `work/trime-theme/`（`wechat-outline.ttf` 的生成源码，见下） |
| 构建崩溃、ABI、设备坑位 | [`ROADMAP.md`](ROADMAP.md) §11.5 |

### 我要发布或核对边界

| 想做的事 | 去哪 |
| --- | --- |
| 发布范围与隐私边界 | [`PUBLICATION.md`](PUBLICATION.md) |
| 当前终态验收（V1.0.14：版本与出货包、设备、问题与改法、实测数字、遗留项） | [`VALIDATION.md`](VALIDATION.md) 顶部「V1.0.14 终态验收」 |
| 历史版本各轮结论对应哪个 commit | [`VALIDATION.md`](VALIDATION.md)「历史版本索引」 |
| 跑发布检查 | `python scripts/verify-publication.py` |
| 核对文档相对链接是否还有效 | `python scripts/check-docs-links.py` |
| 资源来源与哈希收据 | [`RESOURCE_RECEIPTS.md`](RESOURCE_RECEIPTS.md)、[`resource-changes.json`](resource-changes.json) |
| 随包「通用后续词」数据（两张搭配表的来源、许可、体积与生成脚本） | [`RESOURCE_RECEIPTS.md`](RESOURCE_RECEIPTS.md)「随包续词数据」 |
| 第三方代码与许可 | [`THIRD_PARTY.md`](../THIRD_PARTY.md) |
| 构建回执（so 的哈希、工具链、源码提交） | [`build-receipt.json`](../app/prebuilt/build-receipt.json) |

### 我要查历史结论与证据

| 想做的事 | 去哪 |
| --- | --- |
| 找某项已结项工作的结论、证据、脚本 | [`ARCHIVE.md`](ARCHIVE.md) |
| 当前主线、验收口径、明确不做的事 | [`ROADMAP.md`](ROADMAP.md) |
| 给报告配图 | [`reporting/FIGURE-GUIDE.md`](reporting/FIGURE-GUIDE.md) |

---

## 二、文档职责划分

避免「一份文件既介绍又技术」，各文件边界如下：

| 文件 | 只负责 | 不写 |
| --- | --- | --- |
| `README.md` | 项目是什么、界面、安装、许可 | 构建步骤、内部流程、动态版本号 |
| `docs/ARCHIVE.md` | 归档索引与存放约定 | 具体技术结论 |
| `docs/BUILD.md` | 构建、原生库、版本上报 | 使用功能、发布边界 |
| `docs/USAGE.md` | 用户功能操作 | 构建、契约 |
| `docs/KEYBOARD_LAYOUT.md` | 参考主题按键几何、数字页、手势与横屏形态的维护口径 | 发布范围、使用教程 |
| `docs/VALIDATION.md` | 当前终态验收（顶部）与历史版本记录 | 构建命令、功能说明 |
| `docs/PUBLICATION.md` | 发布范围与隐私 | 构建、功能 |
| `docs/RESOURCE_RECEIPTS.md` | 资源哈希与来源 | 构建命令 |
| `docs/ROADMAP.md` | 主线、里程碑、坑位 | 通用使用说明 |
| `THIRD_PARTY.md` | 第三方来源与许可 | 构建配置 |

---

## 三、三个容易误解的目录

这三个目录都不在 `app/` 下，容易被当成遗留物，实际各有硬用途：

| 目录 | 是什么 | 为什么必须单独存在 |
| --- | --- | --- |
| `codegen/` | KSP 符号处理器，把 Rime 键名与 Android keycode 生成双向映射 | 必须在编译 App 源码**之前**由宿主 JVM 执行。若放进 `app/`，就变成「用 app 的代码生成 app 的代码」，形成循环依赖 |
| `build-logic/` | Gradle composite build，五个约定插件 | 构建插件必须在主构建配置**之前**编译完成，所以要有自己的 `settings.gradle.kts`，不能被 `includeBuild` 之外的方式内联 |
| `work/trime-theme/` | 出品字体的生成源码（`fontTools`） | 产物 `wechat-outline.ttf` 已随 `app/src/main/assets/height-editor/` 出货。保留源码是为了让这个字体可追溯、可重新生成；它不参与构建，只在需要改字体时才用 |

`work/trime-theme/` 的生成脚本是纯 Python、无本机路径依赖，按 `build_outline_font.py` 可直接重跑。
注意：该目录**曾**被一个单元测试当作「仓库根」的判断依据，现已改为用 `settings.gradle.kts` 判定；改动或清理 `work/` 不再影响测试。

## 四、维护规则

1. 同一事实只保留一处权威来源，其他位置用链接指过去；重复的段落会被评审视为缺陷。
2. 本页的完整性、链接可解析、`scratch/` 引用必须注明归档位置、发布文件不得含本机绝对路径，
   分别由 `scripts/check-repo-rules.py` 的 `docs-index-completeness`、`scripts/check-docs-links.py`、
   `scratch-references-annotated` 与 `scripts/verify-publication.py` 强制；跑 `python scripts/verify.py` 一次覆盖。
