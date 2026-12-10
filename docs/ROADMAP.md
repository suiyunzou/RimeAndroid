# 当前状态 · 仍生效的约束

- 更新：2026-12-05
- 状态：**V1.0.10 已发布**（悬浮键盘改成拖动条 + 四角等比缩放、分割两半各一条空格、顶栏图标统一），无在排期的主线。
  候选多解（M0–M9 + M4b + P4）2026-11-24 结项、M10 验证后否决；Lua→C++ 原生插件迁移 2026-11-25 结项；
  输入法体验六项 2026-11-26 合入；长句拼音纠错 2026-12-03 验收通过；V1.0.7 2026-12-05 交付验收；
  V1.0.8 2026-12-05 交付验收（遗留项见 §1.5；界面逐项对照记录已随研究记录删除）；
  V1.0.9 2026-12-05 交付（横屏分割/悬浮几何修正）；V1.0.10 2026-12-05 交付（悬浮交互重做与分割底排）。
- 读者：要改输入链路、重新验收或接手维护的人。新对话先读本文件，再按第 3 节进入具体文档。
- 本文只写仍然约束实现与验收的东西。原先 76 KB 的实验台账已按节归档，入口见第 4 节。

## 1. 仍然生效的契约

契约细节一律归 `docs/specs/`（每个主题一份主入口），本文只给指针和少数必须钉在这里的数值。

### 长句拼音纠错

- 权威文档：[`specs/sentence-correction-architecture.md`](specs/sentence-correction-architecture.md)。
  两条互补生成路径、第 1 位字面契约、第 2 位插槽 `Row2Eligible`、本地化准入 `IsLocalReading` 的
  定义与判据都在那里，不要另立第二份。
- **I1–I5 必须同时成立**才算验收通过（只满足 I2 而纠错句抢第 1 位即判失败）。判据、门槛与分组表见该文 §2、§5.2。
- **出厂 `grammar/delta_weight` 与整句槽数是一组标定点**，落在 `app/src/main/assets/shared/wanxiang.schema.yaml`。
  2026-12-10 止血轮取值：λ = `0`、`smart_corrector/max_homophones: 7` / `max_sentences: 1`、
  `mixed_caps/max_sentences: 1`（`exact_main/max_sentences: 8` 不动）。改 λ 或槽位会整体移动菜单，
  不是随手可调的旋钮；0.9 / 12 / 4 那一组的历史实测与取舍见该文 §4。
- **验收配置不得留在设备侧**：设备 `wanxiang.custom.yaml` 若覆盖成非出厂值，验收脚本会打印原文并 `exit 3`，
  一条探针都不跑（该文 §4）。注意该脚本的 `FACTORY_OVERRIDES` 仍钉着止血前的 0.9 / 12，本轮未同步，
  做设备验收前必须先改这两项。
- 时延按绝对值判：mean ≤ 35 ms/键、p95 ≤ 90 ms/键（该文 §5.3）。

### 原生实现边界

- 15 个 Lua 脚本已迁为 librime 原生插件 `rime_liyu`，schema 里的 translator 是 `liyu_strict_local_repair`，
  不再有 Lua 挂载。迁移契约与 Stage 4 验收口径见
  [`specs/native-cpp-lua-migration.md`](specs/native-cpp-lua-migration.md)：重写时必须逐条遵守
  M1–M9 + M4b 验证过的边界条件，不得顺手改策略或阈值。

### 开关面

- 运行时开关的真源是 `SmartLanguageOptions.apply()`，不是 schema 里的 `reset` 值；排查“某个开关没生效”
  先看这个方法有没有对应的 `setRuntimeOption`。
- 纠错通道只保留 `strict_local_repair_disabled`、`strict_local_repair_probe` 与用户可触达的 `smart_correction`；
  不新增 schema、不动 `schema_list`（该文 §6 连带约束）。

### 工程约定

- 改动一律落仓库 `app/src/main/assets/shared/`，设备侧靠安装时 `DataManager` 增量同步，不手改部署快照。
- 新增行为挂 schema switch，保证设备上可 A/B、可回滚。
- 人读报告不随仓库发布（放在本机资料根或备份根），每份至少 1 张由结果文件生成的图
  （规范见 [`reporting/FIGURE-GUIDE.md`](reporting/FIGURE-GUIDE.md)）。

## 1.5 下一阶段（未排期）

V1.0.8 的遗留项与外部参考实现的引擎项一起挂在下一阶段。条目原维护在
界面对照记录的「遗留与已知边界」一节（该文件已随研究记录删除），设备与验收口径在
[`VALIDATION.md`](VALIDATION.md) 的 V1.0.8 节；本文只列分类。

- **通用后续词（V1.0.8 新功能）**：
  - 上下文只做**整串**匹配，不退化到末两字，3–4 字冷僻上下文命中率低；
  - `next` 只收 2–3 字，1 字后续词被有意排除（否则按覆盖率会永远先给「的 / 是 / 我」）；
  - 装载耗时**要重采设备实测**：二进制索引的设计目标是冷启动 < 800 ms，在册实测是索引化后的
    538 ms（`20261205-v108-verify7b` B1），但那次读的是旧 `gram-pairs.bin`（192,003 行）；
    索引已重建为 186,991 行，重建后未复测，「< 800 ms」仍按目标值记；
  - `generic_association` 已在设置 › 输入 ›「词语联想（实验性）」的正下方接线（默认开），
    不再需要连整条联想一起关掉。
- **界面遗留**：导入预览不自动滚入视野、键库偶显「4/3」、恢复默认无二次确认、`LocalDictionaryActivity` 死入口、
  输入页小标题重复、T9 角标 `t9` 参数不一致、旧 `correction_style=squiggle` 静默回落；
  「显示按键提示」在随包主题下没有 `hint:`，真机与预览都无可视变化。
- **横屏几何**：悬浮把手位移曾约为手指的 0.47–0.5 倍（V1.0.8 已按 `rawX/rawY` 校正，需在真机复验）；
  横屏按键 28 dp / 22 dp 与「≥44 dp」互斥（55% 面板高与 44 dp 不可同时满足）；
  九宫格横屏按设计不提供分割钮。
- **引擎能力（对标外部实现）**：九宫格英文词、同键连击叠字、小鹤双滑纠正、带数字/符号词、候选栏续页；
  整句 rerank 需先解决 `char-grammar.cpg`（36 MB）随包。

## 2. 明确不做

- 解 `.bin` 词库；扩词库；无上下文字符 n-gram / HMM / NN；表情线；C++ 重编（除非证明“触点必须进 decoder”
  或“索引性能压不进预算”）；Lua 精简删脚本；外部实现的打分复刻。
- 多字弱前缀的词级权重表；B 方案后半的 sorter 重排；typo 段单字排序（M10 已否决）；富菜单加宽；
  把 D13 并入主线回归；`files/rime/lua` 影子副本的产品级迁移。
- 窄纠错棱镜 / 第二 schema；`EditDistanceCorrector`；8 邻域 `keyboard_map`；删 `smart_corrector`；
  把字符模型搬出 beam —— 每条都有否证证据，见纠错架构文 §6。
- 弹窗候选不做符号注入（展开的候选列表只含引擎候选）；不做标点本地化转换，也不按应用或输入框类型
  做标点策略，设置里不提供标点开关。用户侧说明见 [`USAGE.md`](USAGE.md) 与
  [`KEYBOARD_LAYOUT.md`](KEYBOARD_LAYOUT.md)。
- 不绕过 Android 在默认输入法进程被杀后把 IME 切走的行为：这是系统策略，不做静默自愈，也不加自启或后台拉活。

## 3. 重启 / 继续工作的入口

1. 读契约：`specs/sentence-correction-architecture.md`（§1 架构、§3 三个固定宽度闸门、§5 验收方法）；
   动原生实现再读 `specs/native-cpp-lua-migration.md`。
2. 对齐基线：原 `docs/reports/longsentence-correction-20261128/REPORT.md`（邻键通道 + 字符 trigram 重排）与
   `docs/reports/longsentence-beam-20261130/REPORT.md`（字符模型进入诗搜索的门禁复核 G1–G9），两份报告已随
   研究记录删除；现行口径以 `specs/sentence-correction-architecture.md` §5 为准。
3. 跑机器检查：`python scripts/verify.py`（文档链接、仓库规则、发布范围；加 `--tests` 连 pytest 一起跑）。
4. 跑验收：按纠错架构文 §5 的两臂判据；五条不变式的验收台账与 `accept.ps1` 原在
   `reports/longsentence-correction-20261128/evidence/acceptance/`（台账 `criteria.md` / `verdicts.md` /
   `disposition.md`，运行器 `accept.ps1.txt`），该目录已随研究记录删除。
5. 不要重跑 wetype Stage 0–6，也不要重新逆向 WeType 与外部参考实现：结论已固化（原记录在评测报告，
   该目录已删除）。

## 4. 历史去哪找

- 原文逐字快照：`<资料根>/archives/20261204-doc-audit/roadmap-history.md`（原 §0–§6、§8–§14 全部小节），
  同目录 `ARCHIVE-MANIFEST.md` 记录迁移字节与取用方式。
- 已结项工作的结论、证据与脚本位置：`docs/ARCHIVE.md`。
- 逐轮验收报告不再随仓库发布（历史上放在 `docs/reports/`）；文档总入口：`docs/INDEX.md`。

## 11.5 设备与构建事实（省得重新踩）

只留一条仍会咬人的，其余坑位（1–12）已归档。标题沿用旧节号，是为了不打断
`docs/BUILD.md` 里指向本节的「坑 13」链接。

- **Gradle 守护进程非确定性崩溃**（`Gradle build daemon disappeared unexpectedly` + `hs_err_pid*.log`）：
  根因是 JIT 代码缓存打满（`profiled nmethods` 打到 120 MB 上限），放大因素是 C2 编译线程并发。
  处置是 `gradle.properties` 的 `org.gradle.jvmargs` 保留
  `-XX:ReservedCodeCacheSize=512m -XX:+UseCodeCacheFlushing -XX:CICompilerCount=2` ——
  这三项是本机 12 核能稳定构建的前提，不要为了“恢复默认”删掉；每个参数解决什么写在
  `gradle.properties` 的注释里。仍偶发时把 `JAVA_HOME` 固定到 JDK 17 并加 `--no-daemon --no-parallel`
  串行构建（见 [`BUILD.md`](BUILD.md) 的 JDK 说明）。崩溃日志含本机路径，不要提交。
