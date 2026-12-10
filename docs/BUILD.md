# 构建说明

## 默认构建方式

在 Android Studio 打开仓库根目录。Gradle 从根目录的 `settings.gradle.kts` 加载 `:app`、`:codegen` 和 `build-logic`。默认直接使用仓库内自编译的 arm64-v8a 与 x86_64 `librime_jni.so`，无需先编译 C++ 或初始化 Git 子模块；只有重建原生库时才需要下面的「原生库构建」。

需要的环境：

| 组件 | 项目配置 |
| --- | --- |
| JDK | **17**（必须显式设置 `JAVA_HOME`，见下方说明） |
| Android SDK Platform | 37 |
| Android Build Tools | 36.0.0 |
| Gradle | 9.8.1，由仓库包装器下载 |
| Android Gradle Plugin / Kotlin | 9.4.1 / 2.3.21 |
| CPU 架构 | 支持 arm64-v8a、x86_64；默认只出 x86_64，按需覆盖（见「构建哪个 ABI」） |
| 原生库 | 仓库内自编译，见 [构建回执](../app/prebuilt/build-receipt.json) |

这些版本来自项目当前配置，首次构建需要下载依赖。无需另装系统 Gradle。

### 构建哪个 ABI

日常开发与设备测试都跑 x86_64 模拟器，验收通过后才出 arm64 真机包。默认值与覆盖方式如下：

| 场景 | 命令 | 产出的 APK |
| --- | --- | --- |
| 日常（模拟器） | `./gradlew.bat :app:assembleDebug` | `x86_64` |
| 验收后出真机包 | `$env:BUILD_ABI='arm64-v8a'; ./gradlew.bat :app:assembleRelease` | `arm64-v8a` |
| 两个都要 | `$env:BUILD_ABI='arm64-v8a,x86_64'; ./gradlew.bat :app:assembleRelease` | 各一份，互不包含 |

优先级：环境变量 `BUILD_ABI` **高于** `gradle.properties` 的 `buildABI`。仓库默认 `buildABI=x86_64`，所以不设环境变量只出模拟器包；真机打包必须显式覆盖。

只声明 `app/prebuilt` 里真有原生库的 ABI（`Versions.supportedAbis` 为 arm64-v8a 与 x86_64）。写进无库的 ABI 会切出缺 `librime_jni.so` 的坏包。

APK 文件名带 ABI 后缀，例如 `com.liyu.ime-<versionName>-x86_64-release-unsigned.apk`（版本号取自 `app/build.gradle.kts`，`validation-version-parity` 会核对）；每个包只含自己那一个 `lib/<abi>/`。

**JDK 版本必须固定为 17，这一点在这台机器上会真的让构建崩掉。** 系统默认 `java` 若是更高版本
（实测为 JDK 25），Gradle 守护进程会在随机阶段直接 `EXCEPTION_ACCESS_VIOLATION` 退出，
报错形如 `Gradle build daemon disappeared unexpectedly`，并留下 `hs_err_pid*.log`。
崩溃点每次不同（C2 编译线程、GC 线程、R8 混淆、`packageRelease`），换 JDK 17 也仍会偶发，
改用 `--no-daemon --no-parallel` 串行构建可稳定通过。复现与处置记录见
[ROADMAP 坑 13](ROADMAP.md#115-设备与构建事实省得重新踩)。

语音模块还使用本地 `app/libs/sherpa-onnx.aar`。现用文件的 SHA-256 为 `07e042d97f3a6bd5b7fe74d4eef0513dc01a714b16c15a903250095aba43a575`。该文件由本地提供并保留在 Git 忽略范围。新检出的工作区需先从现有构建工作区取得相同依赖，否则语音相关代码无法编译。

### Windows / PowerShell

先将 `JAVA_HOME` 指向 JDK 17 的安装目录，将 `ANDROID_HOME` 指向 Android SDK 根目录。也可以用 Android Studio 生成项目自己的 `local.properties`；该文件会被 Git 忽略。

```powershell
./prepare-build.ps1 -Tasks ':app:assembleDebug'
```

`prepare-build.ps1` 只是 Gradle 包装：校验 JDK 与 SDK、按系统代理设置传 `-Dhttp.proxyHost` 等参数，再调用 `./gradlew.bat`。不经过代理或想直接看 Gradle 输出时，等价写法是：

```powershell
./gradlew.bat :app:assembleDebug --console=plain --no-configuration-cache
```

脚本读取环境变量，不包含作者电脑的路径。Windows 上会按已有系统代理设置传递 HTTP 代理；已有 `JAVA_OPTS` 会保留。

### Linux / macOS

配置好相同的环境变量，在仓库根目录运行：

```sh
./gradlew :app:assembleDebug --console=plain --no-configuration-cache
```

调试安装包在 `app/build/outputs/apk/debug/`，应用 ID 为 `com.liyu.ime.debug`，由本机调试密钥签名。正式版为 `com.liyu.ime`，使用 `:app:assembleRelease`，产物在 `app/build/outputs/apk/release/`。项目通过 `KEYSTORE_PROPERTIES` 读取本机的签名配置；配置文件和密钥应放在仓库之外。后续升级同一应用需继续使用同一签名。

Android `versionName` 统一控制应用详情、设置页“关于”和 Gradle 生成的 APK 文件名中的版本。

## 资源边界

- 仓库内含万象全拼及其英文、混合编码依赖、笔画资源和参考主题。
- 滑行候选表来自公开万象数据，已保留来源、许可和校验值。
- 内置公开“万象 LTS · 千万键”整句模型（`local-models/wanxiang-top10m.gram`，70,885,420 字节，约 67.6 MiB）**不纳入版本控制**：`.gitignore` 以 `*.gram` 拒绝它，构建前需要本地放置或按需获取，见下节「模型与词典资产」。来源、许可与 SHA256 仍记录在 [资源校验](RESOURCE_RECEIPTS.md) 中。手机上的个人配置、个人词库及邮箱规则不在本仓库。
- `app/prebuilt/arm64-v8a/` 与 `app/prebuilt/x86_64/` 下的 `librime_jni.so` 是自编译库，字节与提交记录见 [构建回执](../app/prebuilt/build-receipt.json)。[来源收据](../prebuilt-provenance.json)保留原版库和基础资源的初始哈希。修改、退役和替代文件见 [资源变更清单](resource-changes.json)，滑行词表和按键音见 [资源校验](RESOURCE_RECEIPTS.md)。构建将 `checksums.json` 写到 `app/build/generated/` 后打包进 APK。
- `app/src/main/assets/candidate-policy/` 下的三张表由仓库内数据生成，不要手改，需要时重跑对应脚本：`t2s.txt` 与 `common-chars.txt` 来自 `scripts/gen-candidate-policy-assets.py`（OpenCC 繁简表、GB2312 一级字与词库用字）；`pinyin-readings.txt`（20 912 字 / 24 050 读音）来自 `scripts/gen-pinyin-readings.py`，供词库导入与「我的词条」校验「码与词语是否对应」。三张表都不参与构建，生成后随提交入库。**改过 `dicts/zi.dict.yaml` 后必须重跑 `gen-pinyin-readings.py`**，否则读音表与词库漂移，导入校验会按旧读音判断。

应用代码按功能放在 `com.liyu.*`。旧 `com.osfans.trime` 包只保留 JNI 需要的原生入口和数据类型；

### 模型与词典资产

模型文件不随仓库发布（`.gitignore` 的 `*.gram` 规则），这是刻意的体积边界，不是遗漏：

| 文件 | 是否入库 | 构建时怎么办 |
| --- | --- | --- |
| `app/src/main/assets/local-models/wanxiang-top10m.gram` | **否** | 放到该路径即可；缺失时仍能构建，只是 APK 不含整句模型，应用内可从模型管理页下载 |
| `app/src/main/assets/local-models/NOTICE.txt` | 是 | 模型的来源与许可声明，必须保留 |
| `app/src/main/assets/shared/dicts/*.dict.yaml` | 是 | 随仓库发布（`jichu` 约 47 MB，属词库而非模型） |

判断口径是「可再生成的派生权重」而不是单纯按大小：`.gram` 是训练产物、训练过程不在本仓库，因此不进版本控制；词典是纯文本、可直接审阅 diff，仍随仓库走。

`scripts/verify-publication.py` 的行为随之改变：它现在要求索引里**不存在**任何 `*.gram`，而不是放行某个已审核的 blob。若你误把模型加进 `git add`，发布检查会直接失败。

### 为什么 `com.osfans.trime` 这个包名还在

它**不是**遗留垃圾，而是原生库的 ABI，去不掉：`librime_jni.so` 用的是**静态 JNI 导出**（`Java_<包名>_<类名>_<方法名>`），不走 `RegisterNatives` 动态注册（库内 `RegisterNatives` 出现 0 次）。包名一变，符号就对不上，加载即 `UnsatisfiedLinkError`。

绑定面的数字不在本页复述，只留指针：以 [`app/prebuilt/build-receipt.json`](../app/prebuilt/build-receipt.json) 的
`libraries[].jniExports` 与 `scripts/check-repo-rules.py` 的 `jni-abi` 规则为准——后者直接读两份 `.so` 的 ELF
动态符号表，核对 `Java_com_osfans_*` 导出数与回执一致，并要求 `JNI_OnLoad` 在场。Kotlin 侧
`app/src/main/java/com/osfans/trime/` 下的 `external fun` 与导出**按符号名**一一对应。

**署名与许可由 [`THIRD_PARTY.md`](../THIRD_PARTY.md)、`AUTHORS`、`LICENSE` 承担，与包名叫什么无关。所以本项目**有意保留**该包名，纯形式收益不值得承担全部 JNI 符号重命名的回归风险。若将来确实要改，完整清单是：改 7 个文件的 `package`、56 个文件的 97 行 `import com.osfans.trime.*` → 改 5 个 `.cc`（`rime_jni.cc`、`levers.cc`、`config.cc`、`key.cc`、`opencc.cc`）里的 `Java_com_osfans_*` 导出名 → 重编两份 so → 同步 `build-receipt.json` 与 `resource-changes.json` 的哈希 → 全量单测 + 设备测试（计数为 2026-12-08 在 `app/src` 下的实测值）。

## 原生库构建

`app/prebuilt` 下的两个库由本仓库的 `app/src/main/jni/CMakeLists.txt` 从固定源码提交编译，不是官方预编译文件。[构建回执](../app/prebuilt/build-receipt.json)记录 NDK、CMake、ABI、源码提交、字节数和 SHA-256，发布检查会逐项核对；[`prebuilt-provenance.json`](../prebuilt-provenance.json) 只保留最初导入官方库时的哈希，不再描述当前出货文件。

### 拉取原生源码

原生源码是仅构建输入，不随仓库发布，所以新检出的工作区必须先拉取一次。版本固定记录在 [`native-source-lock.json`](native-source-lock.json)，拉取脚本按该文件下载各组件对应的 codeload 提交归档：

```powershell
pwsh -File scripts/fetch-native-sources.ps1
pwsh -File scripts/fetch-native-sources.ps1 -Component 'app/src/main/jni/librime' -Force
```

- 已存在的目录默认跳过，`-Force` 会先删除再重新解包。
- Boost 1.92.0 不在清单内：`app/src/main/jni/cmake/Boost.cmake` 在首次 configure 时按固定 SHA-256 下载 `boost-1.92.0-cmake.tar.xz` 并解包到 `app/src/main/jni/boost`。
- 上述目录全部被 `.gitignore` 和发布白名单排除；仓库只发布 `CMakeLists.txt`、`cmake/` 和 `librime_jni/`。

仓库里**没有孤立的 `.patch` 文件**：需要改第三方源码时，一律写成 CMake 里显式、幂等的步骤，`native-source-lock.json` 锁定的提交保持上游原样。目前有两处这样的步骤，见 [`cmake/LiyuPoetGrammar.cmake`](../app/src/main/jni/cmake/LiyuPoetGrammar.cmake) 与 [`cmake/LiyuCorrectorUnlock.cmake`](../app/src/main/jni/cmake/LiyuCorrectorUnlock.cmake)：

- [`cmake/LiyuPoetGrammar.cmake`](../app/src/main/jni/cmake/LiyuPoetGrammar.cmake)：它给 `Poet` 加一个可选的名字空间参数，并让 grammar 组件名按 `<name_space>/grammar/component` → `grammar/component` → `grammar` 的顺序解析。目的只有一个：让字符三元模型能按预设选择进入诗人搜索（`liyu_beam_char_grammar`），而不影响其它 schema。
- [`cmake/LiyuCorrectorUnlock.cmake`](../app/src/main/jni/cmake/LiyuCorrectorUnlock.cmake)：只做一件事，修掉 `EditDistanceCorrector::ToleranceSearch` 里 `jump_pos[key_len]` 的越界读（`jump_pos` 只有 `key_len` 个元素，`del_pos` 却跑到 `max_match == key_len`）。那段代码在上游的 `#if 0` 里，今天不可达；按上游的 bug 修，不是特性开关。
- 两处都遵守同一条规矩：每个替换都以一段精确的上游片段为锚点，锚点缺失或不唯一时 `configure` 直接失败，所以升级 `native-source-lock.json` 的提交只会暴露差异，不会静默丢掉改动；重复 `configure` 命中标记后跳过，不会叠加。

`liyu_beam_char_grammar` 复合 grammar 是承重件，不是残骸：同一 APK 只改 `grammar/delta_weight`（0.0 vs 0.9）的受控 A/B，让 2200 条菜单里 2084 条、1100 条首行里 394 条发生变化。这也是它必须留在原生库里的原因——字符模型要在诗人搜索**内部**参与打分（理由与实测见 `wanxiang.schema.yaml` 的 `grammar` 段注释）。注意出厂值不等于那次 A/B 的测量值：2026-12-10 的止血轮把出厂 λ 改回 `0`（`0.9` 是 2026-12-03 到该轮之间的值），组件与开关都保留，改的是一个 YAML 数字，不需要重编原生库。

历史上曾存在过一个 `patches/lua.patch`（给 `lua5.4/liolib.c` 的 `LUA_USE_POSIX` 分支加 Android 判断），但它从未被任何脚本或 CMake 引用，因为无引用已从仓库移除。若要改 Lua 源码，仍按上面的规矩办。


### 编译并替换预编译库

```powershell
./prepare-build.ps1 -Tasks ':app:assembleRelease'
```

Linux / macOS 用 `./gradlew :app:assembleRelease --console=plain --no-configuration-cache`。两侧都是同一条 Gradle 任务，原生库由 `externalNativeBuild` 产出，与调用方式无关。

**先移走 `app/prebuilt` 里的两个 `.so`。** `NativeBaseConventionPlugin` 用「`app/prebuilt/<abi>/librime_jni.so` 是否存在」来决定走预编译库还是 `externalNativeBuild`：文件在场时不会配置 CMake，Gradle 只是把旧 `.so` 重新打进 APK，看起来构建成功但字节没变。所以重建原生库的完整顺序是：

```powershell
Move-Item app\prebuilt\arm64-v8a\librime_jni.so <临时目录>\ -Force
Move-Item app\prebuilt\x86_64\librime_jni.so       <临时目录>\ -Force
$env:JAVA_HOME = '<JDK 17>'; $env:ANDROID_HOME = '<Android SDK>'
$env:BUILD_ABI = 'arm64-v8a,x86_64'
./gradlew.bat :app:assembleRelease --console=plain --no-configuration-cache --no-daemon --no-parallel
```

构建完成后按下面的路径取回产物（两个 ABI 一起出时目录是 `release/stripReleaseDebugSymbols`，不是 `universalRelease`）：

```powershell
Copy-Item app\build\intermediates\stripped_native_libs\release\stripReleaseDebugSymbols\out\lib\arm64-v8a\librime_jni.so app\prebuilt\arm64-v8a\ -Force
Copy-Item app\build\intermediates\stripped_native_libs\release\stripReleaseDebugSymbols\out\lib\x86_64\librime_jni.so   app\prebuilt\x86_64\ -Force
```

取回后核对 `sha256` 是否变化——没变就说明 C++ 其实没重编（大概率是忘了移走 `prebuilt`）。

只改原生源码、不打算出新 APK 时，可以只跑原生产物链路，省掉 Kotlin/R8：

```powershell
$env:BUILD_ABI = 'x86_64'
./gradlew.bat :app:stripReleaseDebugSymbols --console=plain --no-configuration-cache --no-daemon --no-parallel
```

输出在 `app/build/intermediates/stripped_native_libs/release/stripReleaseDebugSymbols/out/lib/<abi>/librime_jni.so`，
与 `assembleRelease` 的同一路径一致。**一次只能带一个 ABI**：`mergeReleaseNativeLibs` 会清掉上一次
另一个 ABI 的产物，两个都要就先 `x86_64` 取回、再 `arm64-v8a` 取回。该任务的 strip 结果与
`llvm-strip --strip-unneeded`（NDK 自带）逐字节相同，可直接拿 CMake 产物手工核对。

**改完源文件要核对产物真的重编了。** AGP 的 `buildCMakeRelWithDebInfo[<abi>]` 偶尔会判成
up-to-date 而根本不调用 ninja：Gradle 报 `BUILD SUCCESSFUL`、`.so` 的字节却和上次一样。判据是
目标文件的时间戳，不是 Gradle 的输出：

```powershell
Get-ChildItem app\.cxx\RelWithDebInfo -Recurse -Filter 'levers.cc.o' | Select-Object LastWriteTime
```

时间戳没变就在同一个构建目录里直接跑 ninja（它会把 `.so` 写回 `build/intermediates/cxx/...`，
后续再 strip）：

```powershell
& "$env:ANDROID_SDK_ROOT\cmake\4.1.2\bin\ninja.exe" -C app\.cxx\RelWithDebInfo\<hash>\x86_64 rime_jni
```

替换后必须同步三处哈希，否则发布检查会失败：

1. `app/prebuilt/build-receipt.json` 的 `libraries[].size` 与 `sha256`。
2. [`resource-changes.json`](resource-changes.json) 的 `replacements`；arm64 还要更新 `overrides` 里的 `sha256`，`original_sha256` 保持最初导入值不变。
3. 版本行：`NativeAppConventionPlugin.kt` 从 `build-receipt.json` 的 `sources` 生成 `BuildConfig.LIBRIME_VERSION` 与 `BuildConfig.OPENCC_VERSION`（`<版本>-g<提交>`）。重建后若源码提交变了，回执里的 `sources` 必须同步更新，否则生成的两个版本串会指向旧提交。

### 版本上报

- 原生库版本串由 `build-logic/convention/src/main/kotlin/NativeAppConventionPlugin.kt` 的 `buildConfigField` 生成：
  读 [`build-receipt.json`](../app/prebuilt/build-receipt.json) 的 `sources`，`librimeVersion` + `librime` 拼成形如
  `1.17.0-g56737cd29a4d…`，`openccVersion` + `opencc` 拼成形如 `1.4.2-g025f371dc76b…`，写进
  `BuildConfig.LIBRIME_VERSION` 与 `BuildConfig.OPENCC_VERSION`。
- 回执缺失时退回 `git -C <源码目录> describe --tags --long --always --exclude=latest`，所以原生源码树没拉取时
  也能生成；回执是权威事实来源，不依赖本地 `git describe`。
- **这两个字段在应用内已没有读取点**（`app/src` 的 Kotlin/Java 代码里检索不到 `BuildConfig.LIBRIME_VERSION` /
  `BuildConfig.OPENCC_VERSION`）：关于页只显示对外版本名 `Const.VERSION_NAME`
  （= `BuildConfig.VERSION_NAME`），不显示提交哈希或 librime/OpenCC 版本串，也没有「点版本串跳提交页」的入口
  ——原 `AboutFragment.getCommitFromVersionName` 与 `DASH_G_PATTERN` 已不在 `app/src` 中。改回执的 `sources`
  仍会改变 APK 内的 `BuildConfig`（构建产物变化，需重新构建核对），但不改变关于页。
- JNI 侧另有运行期版本：`Rime` 启动时把 `BuildConfig.VERSION_NAME` 作为 `version_name` 实参传给 `startupRime`，
  `rime_jni.cc` 的 `Java_com_osfans_trime_core_Rime_startupRime` 用 `setenv("RIME_DISTRIBUTION_VERSION", …)`
  落成环境变量，`Rime::Instance().startup()` 再读它填 `RimeTraits.distribution_version`，作为部署版本键参与
  用户目录的升级判定。替换原生库本身不改这个值。

## 上传前检查

在仓库根目录运行：

```powershell
python scripts/verify-publication.py
python scripts/test_verify_publication.py
git diff --cached --check -- README.md THIRD_PARTY.md docs scripts
```

检查工具只读取 Git 暂存区。修改后先将准备公开的文件加入暂存区，再检查。它能拦截常见敏感文件和密钥格式，但不能代替截图、数据来源和文本内容的人工复核。
