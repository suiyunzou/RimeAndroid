# RimeAndroid 开发规则

## 协作

- 纯问答、方案讨论和只读审阅直接进行。局部改动在当前工作区完成，按受影响范围验证。
- 开工前看相关路径的 Git 状态，保留已有的暂存、未暂存和未跟踪改动；只提交被授权的范围。
- 并行支线只在文件归属互斥时同工作区进行。共用 Gradle、模拟器、签名输入或产物路径的操作串行执行；产生独立构建产物时用仓库外的 `git worktree`。
- 跨模块契约、数据迁移、批量清理先列出影响面与恢复方式再动手。出现冲突或被拒绝时停手保留现场，不要自动覆盖。
- 提交回退按提交范围与合并主线操作（`git revert`，冲突即 `--abort`）。需要隔离现场时用干净检出或 `git stash push -u`，不要丢弃未知改动。

## 验证

- 机器检查一条命令：`python scripts/verify.py`，加 `--tests` 连 pytest 一起跑。
- 用户可见的构建或打包改动，再用 `.\gradlew.bat :app:assembleDebug` 核对实际 APK；改动测试运行器时核对 Gradle 报告里确有预期测试类。
- 涉及 Android 生命周期、Room 迁移或 JNI 交互时跑对应设备测试，并记录设备与 ABI。
- 交付说明区分「本次实测 / 旧数据复算 / 静态检查 / 推断」，写明没覆盖的设备、ABI 和步骤。

## 文档与目录

- 找文档从 `docs/INDEX.md` 开始；历史结论查 `docs/ARCHIVE.md`；实现契约在 `docs/specs/`。
- 构建、原生库、签名和发布细节只看 `docs/BUILD.md` 与 `docs/PUBLICATION.md`，不要在这里复述。
- 临时文件放 `scratch/YYYYMMDD-任务名/`：`raw/` 存要保留的原始证据，`tmp/` 存可重建的中间物。结项后按 `docs/ARCHIVE.md` 的三层约定迁出，需长期保留的进本机资料根。
- 本机资料根由环境变量 `RIMEANDROID_LOCAL_ROOT` 指定（入口是该目录的 `README.md`）；脚本通过参数或环境变量接收资料路径，不写死绝对路径。
- 正式 APK、签名校验、混淆映射与构建回执归资料根的 `outputs/<版本>/`，恢复备份归资料根的 `backups/<日期-用途>/`。

## 两个反直觉约束

- `com.osfans.trime` 包名是随 `librime_jni.so` 出货的 JNI ABI，不是历史包袱；改名前先读 `docs/BUILD.md`。
- 默认 `buildABI=x86_64` 是模拟器验收口径；出真机包用 `BUILD_ABI=arm64-v8a` 覆盖环境变量，不要改 `gradle.properties`。

## 报告

- 给人看的报告先给结论并配图，图由结果文件生成（规范见 `docs/reporting/FIGURE-GUIDE.md`）；机器报告（JSON/XML/日志）不配图。
