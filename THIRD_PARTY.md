# 来源、致谢与许可

本项目保留各来源的署名和许可证。下面说明各项目实际提供了什么，避免把界面参考、应用代码和词典数据混为一谈。

## Trime / Rime

Android 代码基于 [osfans/trime](https://github.com/osfans/trime) 的提交 [`b5cad1a49095a3652e9188982de400ca3a653f37`](https://github.com/osfans/trime/commit/b5cad1a49095a3652e9188982de400ca3a653f37)，对应 Trime 3.3.13。

本项目在此基础上增加原生面板、按键设置和输入交互等修改。当前构建版本见 [项目入口](README.md)。原作者信息见 [`AUTHORS`](AUTHORS)，代码许可见 [`LICENSE`](LICENSE)，为 GPL-3.0-or-later。

本项目**保留**了 Trime 的 `com.osfans.trime` 包名（`core` 与 `data` 两个子包，共 7 个源文件）。这不是未完成的迁移，而是原生库的 ABI：`librime_jni.so` 采用静态 JNI 导出 `Java_com_osfans_trime_*`（库内无 `RegisterNatives` 动态注册），包名与类名一旦改变，46 个 JNI 符号即失配。保留原包名也更准确地标明了这些代码的上游出处。完整绑定清单与迁移代价见 [构建说明](docs/BUILD.md#为什么-comosfanstrime-这个包名还在)。

原生库 `librime_jni.so` 由本项目从固定源码提交自行编译，提供 arm64-v8a 与 x86_64 两个 ABI，字节数和 SHA-256 见 [构建回执](app/prebuilt/build-receipt.json)。最初导入原版 Trime 3.3.13 库时的哈希仍保留在 [`prebuilt-provenance.json`](prebuilt-provenance.json)，当前出货文件与它的差异登记在 [`resource-changes.json`](docs/resource-changes.json)。源码提交见 [`native-source-lock.json`](docs/native-source-lock.json) 与 [上游源码](https://github.com/osfans/trime/tree/b5cad1a49095a3652e9188982de400ca3a653f37)。

上游基础资源来源包括 [rime-prelude](https://github.com/rime/rime-prelude)、[rime-stroke](https://github.com/rime/rime-stroke) 和 [rime-essay](https://github.com/rime/rime-essay)。当前默认中文方案及配套词库为万象全拼，来源与改编说明保留在资源中。具体署名与许可遵循各来源，不用本项目许可覆盖原有条款。

## 小鹤双拼

新增 `wanxiang_flypy` 方案复用已有万象词库和模型，双拼映射及拼音显示规则改编自 Rime 官方 [double_pinyin_flypy.schema.yaml](https://github.com/rime/rime-double-pinyin/blob/master/double_pinyin_flypy.schema.yaml) v0.18（小鹤布局：鹤；Rime 方案：佛振）。上游仓库采用 GPLv3；原始署名、来源和本项目修改说明保留在方案文件及生成脚本中。原有词库、模型的数据许可不因此改变。

## ReRime

**明确感谢 [ReRime-IME](https://github.com/ReRime-IME)。** 本项目参考了 ReRime 展示的键盘布局和交互，包括拨动、长按变体和面板组织，并使用其公开发布的万象词典资源作为滑行词表的来源。

- 官方组织：<https://github.com/ReRime-IME>
- 官方网站：<https://rerime.com>
- 公开词典与构建工具：[rerime-dictionaries](https://github.com/ReRime-IME/rerime-dictionaries)

ReRime 的公开词典仓库不包含其应用源码。本项目没有把 ReRime iOS 应用源码或专有滑行模型作为开源来源，也不代表其官方 Android 版本。参考视频未随仓库分发。

应用界面、随包资源与应用内文案不使用任何第三方产品名；本节保留该署名只为说明参考关系与资源出处。

## Typeless 布局参考

26 字母键的间距、圆角、字号和按压放大比例参考用户提供的截图及本地 Typeless 2.12.0 安装包中的布局常量。本项目以 Android 原生绘制实现，保留自己的配色、角标和底栏。参考安装包、反汇编产物和第三方应用素材不随仓库分发。参数与实现入口见 [键盘布局](docs/KEYBOARD_LAYOUT.md)。

## 万象滑行词表

`app/src/main/assets/glide` 来自 ReRime 公开资源版本 `wanxiang-precompiled-50-880ac18dd08e`，词典上游为 [amzxyz/rime-wanxiang](https://github.com/amzxyz/rime-wanxiang)。原版本号用于识别当时的输入数据，不保证上游永久保留历史下载文件。

本项目的处理包括去除拼音声调、将 `ü` 转成 `v`、筛选字母编码，并保留高权重的 80,000 条中文和 30,000 条英文记录。这些来自公开词表，未加入用户学习数据。

保留的文件：

- [CC BY 4.0 原许可](app/src/main/assets/glide/LICENSE-wanxiang.txt)
- [上游 NOTICE](app/src/main/assets/glide/NOTICE-wanxiang.md)
- [本地改编说明](app/src/main/assets/glide/NOTICE-glide.txt)
- [来源和输出哈希](app/src/main/assets/glide/source-receipt.json)
- [提取源码](scripts/android/generate_glide_lexicon.py)

ReRime 构建工具的 Apache-2.0 许可与万象词典数据的 CC BY 4.0 许可不同，不应互相替代。

## 其他资源

### 公开输入方案目录

目录使用固定版本与 SHA-256 校验的公开原始数据，完整下载清单见 [catalog.json](app/src/main/assets/schema_catalog/catalog.json)。应用生成独立命名的基础输入方案，避免覆盖个人配置；这些资源不是 ReRime 的专有下载包。

| 基础方案 | 来源与改编范围 | 许可 |
| --- | --- | --- |
| 仓颉五代 | [rime-cangjie 固定提交](https://github.com/rime/rime-cangjie/tree/fcb3d7dd94ac1304663d575727d24d8107f6b082) 的基础码表，23,936 条，不含扩展/反查/词组模块 | 码表原文标 GPL，仓库标 LGPL-3.0；保留 [完整说明](app/src/main/assets/schema_catalog_licenses/cangjie.txt) |
| 粤语拼音 | [rime-cantonese 固定提交](https://github.com/rime/rime-cantonese/tree/259f0e48bba840c3a2e0d117539e96937f3d89bc) 的字符与词语码表，137,439 条，不包含另行许可的地名表及反查/Emoji 模块 | CC-BY-4.0；保留 [完整说明](app/src/main/assets/schema_catalog_licenses/cantonese.txt) |
| 彝文音节 | [Unicode 16.0.0](https://www.unicode.org/versions/Unicode16.0.0/) 中 A000–A48C 的 1,165 个 YI SYLLABLE 名称生成拉丁字母编码，仅单音节字符 | Unicode License V3；保留 [许可证](app/src/main/assets/schema_catalog_licenses/unicode.txt) |

仓颉与粤拼适配保留原表空权重、绝对权重与百分比语义，排序复用应用已提供的 [rime-essay](https://github.com/rime/rime-essay) 通用词频（LGPL-3.0），不修改学习库，也不宣称等同于专用粤语语料排序。

### 历史检索

剪贴板历史的正则检索使用 [Google RE2/J](https://github.com/google/re2j) 1.8，采用线性匹配；保留 [BSD 许可证](app/src/main/assets/licenses/re2j-1.8.txt)。原剪贴板去重与过滤规则继续采用原有正则语义。具体依赖版本见下表的版本清单。

### 其他依赖与素材

| 资源 | 来源及说明 |
| --- | --- |
| 简繁转换数据 | [OpenCC](https://github.com/BYVoid/OpenCC)，Apache-2.0；保留 [许可证](docs/licenses/OpenCC-LICENSE.txt) |
| 原生库内嵌组件 | 编译进 `librime_jni.so` 的 [Boost](https://github.com/boostorg/boost) 1.92.0（Boost Software License）、[Snappy](https://github.com/google/snappy)（BSD-3-Clause）、[glog](https://github.com/google/glog)（BSD-3-Clause）、[LevelDB](https://github.com/google/leveldb)（BSD-3-Clause）、[yaml-cpp](https://github.com/jbeder/yaml-cpp)（MIT）、[marisa-trie](https://github.com/s-yata/marisa-trie)（BSD-2-Clause / LGPL-2.1 双许可）、Lua 5.4（MIT）与 [librime-lua](https://github.com/hchunhui/librime-lua)（GPL-3.0-or-later）；版本与提交见 [构建回执](app/prebuilt/build-receipt.json) 和 [`native-source-lock.json`](docs/native-source-lock.json)。这些源码不随仓库发布，由 `scripts/fetch-native-sources.ps1` 拉取，Boost 由 CMake 校验哈希后下载 |
| Emoji 字符清单 | 从 Trime 原主题整理，文件内保留出处；显示字形由设备系统提供，未打包 Apple Emoji 字体 |
| `wechat-outline.ttf` | 本项目自行绘制的线条图标，生成源码在 [`work/trime-theme`](work/trime-theme)，随项目使用 GPL-3.0-or-later |
| 按键音 | 7 组 [Mechvibes](https://github.com/hainguyents13/mechvibes) 与 10 组 [KBSim](https://github.com/tplai/kbsim) 键盘录音，共 136 个 WAV，均为 MIT；旧合成音已退役。见 [来源及修改](app/src/main/assets/feedback-tones/NOTICE.txt)、[最终文件哈希](app/src/main/assets/feedback-tones/manifest.json)、[Mechvibes 许可](app/src/main/assets/feedback-tones/LICENSE-Mechvibes.txt) 和 [KBSim 许可](app/src/main/assets/feedback-tones/LICENSE-kbsim.txt) |
| 文本摘录 | [eBible.org 新标点和合本（简体）](https://ebible.org/find/details.php?id=cmn-cu89s)；来源提供方声明为公有领域，保留 [来源记录](app/src/main/assets/book-quotes/SOURCE.json) 和随包版权说明 |
| Gradle Wrapper | [Gradle](https://github.com/gradle/gradle)，Apache-2.0；见 [许可证](docs/licenses/Gradle-LICENSE.txt) |
| Kotlin / Android 依赖 | 版本见 [`libs.versions.toml`](gradle/libs.versions.toml)；各库继续遵守自身许可，应用使用 AboutLibraries 汇集依赖信息 |

README 的界面图片由本项目的 Android 模拟器生成，不是 ReRime 的产品截图。

## 整句模型与在线词库

内置万象 LTS 千万键模型（70,885,420 字节），可从应用设置下载并切换万象 LTS 完整版（418,080,812 字节）。两者来源为 [万象数据 LTS](https://github.com/amzxyz/rime-wanxiang-data/releases/tag/LTS)，CC BY 4.0；作者为 amzxyz 及 Wanxiang / RIME-LMDG 贡献者。内置版本按分数保留前一千万键，原始整数权重不变，不是 ReRime 的专有模型。具体裁剪规则与 SHA256 见 [模型说明](app/src/main/assets/local-models/NOTICE.txt)。

在线词库目前提供万象名人、艺人、多音字词三个公开词库，来源为 [万象 dicts](https://github.com/amzxyz/rime-wanxiang/tree/wanxiang/dicts)，CC BY 4.0。应用将声调拼音转为不带调全拼，并剥离附加注释列，合并到本地用户词库。文件导入及手动添加的个人数据不随源码或 APK 发布。
