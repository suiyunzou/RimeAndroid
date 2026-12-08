# 归档与证据索引

本文件回答一个问题：**某项工作结束后，结论、证据和脚本分别在哪，后续如何取用。**
仓库里只放"当前有效"的东西；历史证据放本机资料根与备份根，靠本文件索引。

本机资料根与恢复备份根的定义只在 `AGENTS.md` 的「文档与目录」一节（资料根由环境变量
`RIMEANDROID_LOCAL_ROOT` 指定，入口是该目录的 `README.md`）；本页用 `<资料根>` / `<备份根>` 指代，
不再另立定义。

## 一、三层存放约定

| 层 | 位置 | 放什么 | 生命周期 |
| --- | --- | --- | --- |
| 长期·结论 | `docs/`（正文）、`docs/specs/`（契约） | 当前有效的结论、数据、图示 | 随仓库发布，被推翻时原地改写 |
| 长期·可执行 | `scripts/` | 去掉了临时路径的可复用工具 | 随仓库发布 |
| 短期·过程 | `scratch/YYYYMMDD-任务名/` | `raw/` 原始证据、`tmp/` 可重建中间物、`findings.md` | 任务验收后清理 |
| 长期·证据 | 备份根 `<日期>-<用途>/` | 已清理沙盒中仍需复算的原始数据 | 不随仓库发布 |

`scratch/` 整体被 `.gitignore` 与 `.rgignore` 屏蔽，不会误提交、也不会污染检索。

三条补充约定：

1. **备份根不可用时**（本机未设 `RIMEANDROID_LOCAL_ROOT` 或不可写）：需要长期保留的证据只留在
   本机资料根，并在报告里写明「原沙盒已清理、证据仅在本目录」；不要为了凑备份把原始数据留在 `scratch/`。
2. **报告类证据随报告走**：截图、量测数据的存放位置由报告目录决定，不再单独进备份根；只有「需按原样复算
   的原始日志/大样本」才进外部备份。
3. **研究/审计报告不进仓库**：2026-12-08 发布前瘦身后，仓库只保留源代码、词库与契约；历史报告与其
   `evidence/` 目录（`docs/reports/`、`docs/wetype-eval/`、`docs/specs/evidence/`）已删除，本页只留记录。

## 二、现行归档索引

| 归档 | 位置 | 内容 | 入口 |
| --- | --- | --- | --- |
| 2026-11-24 原生库替换 | `<备份根>/20261124-native-wrapup/` | `ab-evidence/`：948 条菜单转储、时延计时、设备测试记录、复现脚本 | 同目录 `ab-evidence/ARCHIVE-MANIFEST.md` |
| 2026-11-24 仓库清理 | `<备份根>/20261124-repo-cleanup/` | 被删文件原文（`.gitignore`、`lua.patch`、文档基线）、JVM 崩溃日志 | 同目录 `REPORT.md`；崩溃复现日志在 `jvm-crash/` |
| 2026-11-28 `scratch/` 根目录遗留文件 | `<资料根>/archives/20261128-scratch-root-leftovers/` | M5–M7 文档改写期的一次性脚本、设备截图与 uiautomator 转储共 84 个文件（9.4 MB） | 同目录 `ARCHIVE-MANIFEST.md` |
| 恢复备份（设备/词典/APK） | 各目录 | 见 `<备份根>/README.md` 台账 | 该 README 的恢复入口列 |
| 2026-12-04 ROADMAP 历史台账 | `<资料根>/archives/20261204-doc-audit/roadmap-history.md` | M0–M9 实验台账、历史排期、会话交接、失效代码坐标 | 同目录 `ARCHIVE-MANIFEST.md` |
| 2026-12-06 grammar-beam 原始实验数据（仓库内保留） | `scratch/20261130-grammar-beam/` | 25 份设备端探针录制 `outputs-*.jsonl`（不可重跑）、`reanalyze.py` / `show_reanalysis.py`、`reanalyze.json`、`findings.md`，共 206 文件 / 35.4 MB | 同目录 `findings.md`；复算命令原在 `reports/longsentence-beam-20261130/REPORT.md` §7（该报告已随研究记录删除） |
| 2026-12-06 微信横屏对照证据（已删除） | 原 `docs/reports/landscape-wetype-20261206/evidence/`，随研究记录一并删除 | 微信输入法横屏三形态截图 5 张 + 本机悬浮缺陷图 1 张（原始像素、未缩放，各带 `.spec.json` 记来源路径与 SHA-256）；量测数字在同目录 `data/measurements.json` | 原同目录 `REPORT.md`；结论留在 [`specs/landscape-ime-geometry.md`](specs/landscape-ime-geometry.md) |

### 2026-11-30 批量归档（仓库瘦身 20.4 GB → 3.4 GB）

`scratch/` 下已结项的任务沙盒全部移入 `<资料根>/archives/`，每个目录内都有
`ARCHIVE-MANIFEST.md`，写明原位置、迁移字节、剔除项与取用方式。迁移前统一删掉了可重建的构建产物
（APK 副本 18 个、`counts.sqlite` 训练中间库、`node_modules`、旧原生构建树、解包的 Gradle 发行包）
以及 wetype-eval 每次 run 重复解包的 34 份 rime 资产副本与 17 份 `*-files.tar`。

| 归档 | 字节 | 内容 |
| --- | ---: | --- |
| `20261119-wetype-analysis/` | 744 MB | wetype 复刻各轮结果 JSONL 与用例对齐数据 |
| `20260417-candidate-caret-touch/` | 639 MB | 候选光标/触控真机 31 回合数据集与完整 logcat |
| `20261128-char-grammar-corpus/` | 569 MB | 字符三元模型的 HuggingFace parquet 原始语料（重训才需要） |
| `20261120-rea-survey/` | 110 MB | REA 工具调研的样本与清单 |
| `20261125-native-cpp-migration/` | 104 MB | Lua→C++ 迁移的分阶段证据 |
| `20261119-wetype-eval/` | 83 MB | Stage 0–6 评测用例与阶段输出（结论原在 `docs/wetype-eval/`，该目录已删除） |
| `20261123-candidate-diversity/` | 66 MB | 候选多样性 raw 日志与 `tmp/` 脚本 |
| `20261122-correction-attribution/` | 60 MB | 设备日记与归因统计 |
| `20261126-ime-six-features/` | 36 MB | 六项输入法功能的验证记录 |
| `20261126-soa-pool-stream/` | 28 MB | SoA 候选池与零拷贝候选流的过程证据 |
| 其余 19 个（各 ≤13 MB） | 29 MB | `20261125-候选与打字时序优化`、`20261127-ime-optimization`、`20261127-prefix-candidate-refresh`、`20261124-architecture-diagram`、`20261128-keycap-punct`、`20261124-git-size`、`20261129-lead-review`、`20261127-theme-geometry`、`20261126-punct-fix`、`20261126-worktree-cleanup`、`20261126-wxhld-re`、`20261127-candidate-policy`、`20261122-correction-flow`、`20261124-failure-diagnosis`、`20261125-acl-diagnose`、`local-rule-tests`（空目录）、`dexcheck`、`emulator-runtime`、`settings-unification-baseline` |

`local-rule-tests` 是空目录，不计字节；仓库内 `scratch/local-rule-tests/` 的同名空目录已于
2026-12-08 补删（见下方「2026-12-06 清理记录」的事后复核）。

签名材料的恢复备份不在归档区：`<备份根>/20261130-scratch-backups/backups/`。

### 2026-11-18 ~ 11-20 归档（早于本轮瘦身）

这批目录用 `README.md` + `MANIFEST.json` 作为入口，早于 `ARCHIVE-MANIFEST.md` 的约定；内容与逐字节校验记录都在。

| 归档 | 字节 | 内容 | 入口 |
| --- | ---: | --- | --- |
| `20261118-workspace-history/` | 318 MB | 工作区历史快照，980 个文件 / 178 组，SHA-256 校验通过 | 同目录 `README.md`、`MANIFEST.json` |
| `20261120-scratch-leftovers/` | 32 MB | 20261118/20261119 沙盒中未进入 `archives/`、`outputs/`、`specs/`、`work/` 的 72 个脚本与结论；已剔除反编译产物、原始 APK/IPA 解包与 frida 二进制 | 同目录 `README.md`、`MANIFEST.json` |
| `20261119-wetype-reproduction/` | 13 MB | WeType 4.0.1（59201）的反向笔画表与原生库（按 APK 内相对路径）、APK 复核样本、librime 1.17.0 候选测试材料 | 同目录 `README.md` |
| `20261118-pinyin-validation-reproduce/` | 0.2 MB | 全拼验收复现所需的 21 个运行器、测试源码与对照输入，保留原 `scratch/` 相对布局 | 同目录 `README.md`、`SHA256.json` |

### `scratch/` 沙盒的现状

`scratch/` 根目录只允许出现 `YYYYMMDD-任务名/` 目录；三个屏蔽文件（`.gitignore` / `.rgignore` / `.ignore`，内容均为 `*`）
负责挡住误提交与检索，`scratch/` 也已写入 `.git/info/exclude`。

沙盒清单以目录本身为准，本页不再维护名单：名单每轮回收都会过期（2026-12-03 本节还写着「只剩 29 个」，
之后又新增了多轮沙盒）。结项后按第 1 节「验收后清理」处理：需复算的 `raw/` 证据先移入备份根并在上表登记一行，再删目录。
文档引用 `scratch/` 路径时，按第 4 节规则 4、5 注明归档位置。

**2026-12-08 回收后只剩一个沙盒**：`20261130-grammar-beam/`（35.4 MB，含不可重跑的设备端探针录制，
保留理由见下方归档索引）。同期删除的 5 个沙盒（悬浮缺陷排查、代理文本审计、上一轮 UI 收尾、会话恢复、
文档归档台账）已结项、结论已晋升、`raw/` 无不可再生数据，合计约 101.6 MB；删除时逐目录
`Remove-Item -LiteralPath` 并复核 `Test-Path` 为 `False`。`scratch/CLEANUP-INVENTORY.md` 是 2026-12-05
针对旧 42 个目录的一次性台账，已随本轮清理删除。

仍在使用的定点：长句纠错验收的五条不变式台账与运行器原迁入
`reports/longsentence-correction-20261128/evidence/acceptance/`（该目录已随研究记录删除），[`ROADMAP.md`](ROADMAP.md) 第 3 节直接指向它，不再引用 `scratch/`。

### 2026-12-06 清理记录

本轮把「已结项且无长期价值」的沙盒一次性清掉：**删除 39 个目录 / 2723 个文件 / 2401.4 MB**，
逐项 `Remove-Item -LiteralPath <绝对路径> -Recurse -Force`（禁止通配符）。
**事后复核（2026-12-08）**：名单 39 项现在**全部 `Test-Path` 为 `False`**。复核时曾有两项在场——
空目录 `local-rule-tests`（0 文件）与 `20261206-phone-v111`（35 个文件 / 3.0 MB：`tmp/h-fix2/` 下
27 张截图、6 个量测脚本、2 个文本）；两者经确认无保留价值，已按本人要求于同日补删。
`20261206-phone-v111/raw/` 里被引用的 5 张微信横屏截图与 1 张悬浮缺陷图此前已迁入
`reports/landscape-wetype-20261206/evidence/`（该目录已随研究记录删除），结论未丢。

| 去向 | 内容 |
| --- | --- |
| 迁入仓库（后于 2026-12-08 随研究记录删除） | `scratch/20261206-phone-v111/raw/` 的 5 张微信横屏截图 + 1 张本机悬浮缺陷图 → 原 `docs/reports/landscape-wetype-20261206/evidence/`（各带 `.spec.json` 记原始路径与 SHA-256），结论写成同目录 `REPORT.md`；现行结论见 [`specs/landscape-ime-geometry.md`](specs/landscape-ime-geometry.md) |
| 外部备份 | **本轮无**。本机 `RIMEANDROID_LOCAL_ROOT` 未设置（不可写），按第 1 节补充约定 1，需长期保留的证据只留仓库内报告目录 |
| 删除 | 见下方名单；逐项清单（路径 + 文件数 + 大小 + 删后复核表）在执行时留在本机沙盒 `scratch/20261206-docs-archive/inventory.md`（该沙盒未提交，`scratch/` 被 gitignore 屏蔽，已于 2026-12-08 连同其余 4 个沙盒一并删除） |
| 保留（当时 8 个，被现行文档引用） | `20261128-longsentence-correction`、`20261130-eval-scale`、`20261130-restore-beam`、`20261130-grammar-beam`、`20261130-model-parity`、`20261130-acceptance`、`20261203-ime-brainstorm`、`20261204-doc-audit`（合计 1836 文件 / 1287.6 MB）；按「先移出被引用的 findings/manifest，再删」的顺序处理，见下一节 |

删除名单（39）：长句纠错与诗人搜索实验 16 个、错码实验 1 个、文档与界面收尾 9 个、版本验收过程物 6 个，
以及空目录 `local-rule-tests`（这两项于 2026-12-08 补删，见本节的事后复核）。
这些沙盒的目录名含第三方产品名，自 2026-12-08 起不再在文档里重印；按主题归类足以定位当时的结论。
结论未丢：历史上分别落在 `docs/reports/longsentence-*`、`docs/reports/doc-audit-20261204/`、
`docs/VALIDATION.md` 的历史版本索引与上述报告目录（前两者已随 2026-12-08 瘦身删除）。

#### 第二轮（同日）：被引用的 8 个沙盒

原则：**被引用的内容不许丢，只把引用点搬进 `docs/`**。逐目录处理，搬完即删——**删除 7 个目录 / 1630 个文件 / 1252.2 MB**，
删后 7 项 `Test-Path` 复核全为 `False`；搬入仓库的证据共 61 个文件 / 2.4 MB（59 份搬入 + 2 份说明 README）。

| 原沙盒 | 被引用的内容 | 当时的落点（2026-12-08 随 `docs/reports/` 一并删除） |
| --- | --- | --- |
| `20261128-longsentence-correction` | LS-300 数据集 manifest/本体/结果、训练切分 manifest | `reports/longsentence-correction-20261128/evidence/ls300/`、`evidence/train/` |
| `20261130-eval-scale` | 五套扩容集的 manifest（行数、sha256、种子、源 revision） | `reports/longsentence-correction-20261128/evidence/eval-scale/`；语料本体原按种子 20261130 用 `scripts/char-grammar/eval/build_eval_sets.py`（已删除）重建 |
| `20261130-acceptance` | 五条不变式台账（`criteria.md`/`verdicts.md`/`disposition.md`/`env.md`）+ `accept.ps1` + 26 份探针输入 | `reports/longsentence-correction-20261128/evidence/acceptance/`（`.ps1` / `.jsonl` 以 `.txt` 后缀入库：发布白名单只放行 md/json/txt/py/tsv） |
| `20261130-restore-beam` | 回滚取证 `findings.md`、部署前后 schema、部署 logcat 与验收日志 | `reports/longsentence-beam-20261130/evidence/restore-beam/` |
| `20261130-model-parity` | 模型档位复算 `findings.md`、`golden-200.json`、`analysis.py`、`rrlib.py`、`results.json` | `reports/longsentence-beam-20261130/evidence/model-parity/` |
| `20261203-ime-brainstorm` | 微信数字联想的两轮静态取证（`findings.md` + dex/原生两份分册） | `docs/specs/evidence/number-memory/` |
| `20261204-doc-audit` | 无（仓库 `evidence/` 已含全部复算输入；一次性探针脚本未入库） | 报告与 `evidence/README.md` 的引用行已改写为「沙盒已清理、未入库」 |

未入库（格式不允许或可重建）：`.cpg` 模型（34.5 MB）、`outputs-*.jsonl` 探针录制、沙盒内 APK、`corpus/*.jsonl` 语料本体；
`reports/longsentence-beam-20261130/REPORT.md` §5/§7 已写明重建或重训入口。

**保留项（已定，不再瘦身）**：`scratch/20261130-grammar-beam/`（206 文件 / 35.4 MB）。它的 `outputs-*.jsonl` 是设备端探针录制、
不可重跑，且 `.jsonl` 不在发布白名单，转 `.txt` 入库会多占约 20 MB；本机没有可用外部备份根（`RIMEANDROID_LOCAL_ROOT` 未设），
35 MB 留在仓库内可接受。`reports/longsentence-beam-20261130/REPORT.md` §7 的复算命令继续指向它，见上方归档索引行。

## 三、已结项工作的取用方式

| 想知道什么 | 去哪看 |
| --- | --- |
| 原生库现在是不是自编译的、哈希多少 | `app/prebuilt/build-receipt.json` |
| 换库有没有让打字变慢 | 原 `docs/reports/native-wrapup-20261124/REPORT.md` + 同目录 `results.json`（已随研究记录删除）；结论并入 [`VALIDATION.md`](VALIDATION.md) |
| 换库的 948 行菜单原始转储 | 备份 `20261124-native-wrapup/ab-evidence/raw/menudump-*.txt` |
| 设备测试失败项与原因 | 同上 `raw/suite-*.txt`；结论见原 REPORT「未覆盖与已知问题」（已删除） |
| 构建为什么必须串行、JDK 为什么必须 17 | `docs/ROADMAP.md` §11.5 坑 13 |
| 为什么包名还叫 `com.osfans.trime` | `docs/BUILD.md`「为什么这个包名还在」 |
| 为什么仓库里没有补丁文件 | `docs/BUILD.md`「没有补丁是现状」 |
| 已下线的 Lua 脚本在哪 | 已删除（2026-12-08 发布前瘦身删掉 `work/lua-sources/` 的 14 个脚本）；迁移契约仍在 `docs/specs/native-cpp-lua-migration.md` |
| 原生源码如何还原 | `docs/native-source-lock.json` + `scripts/fetch-native-sources.ps1` |
| 各历史版本（V1.0.8–V1.0.13）的终态验收结论 | [`VALIDATION.md`](VALIDATION.md)「历史版本索引」（版本号 + 一句话 + 对应 commit）；随包续词数据见 [`RESOURCE_RECEIPTS.md`](RESOURCE_RECEIPTS.md)「随包续词数据」 |
| 横屏几何当前生效取值与判据 | [`specs/landscape-ime-geometry.md`](specs/landscape-ime-geometry.md)（dp 契约、零 inset 六条判据、候选行/工具行互斥）、[`KEYBOARD_LAYOUT.md`](KEYBOARD_LAYOUT.md)「横屏三形态」（行为与手势） |
| 微信输入法横屏三形态的真机实测与偏差分析 | 原 `reports/landscape-wetype-20261206/REPORT.md` + 同目录 `data/measurements.json`、`evidence/`（已随研究记录删除）；现行取值见 [`specs/landscape-ime-geometry.md`](specs/landscape-ime-geometry.md) |

## 四、维护规则

1. 任务验收后清理 `scratch/YYYYMMDD-任务名/`；需复算的原始证据先移入备份根，并按上表登记一行。
2. 归档目录内放 `ARCHIVE-MANIFEST.md`，写明原位置、迁移内容、剔除项与复算入口。
3. **旧路径解析约定**：历史报告里残留的已归档沙盒路径按 `<资料根>/archives/<同名目录>/` 解析，
   不再逐条改写；唯一改名的一条是 `scratch/wetype-eval/` → `<资料根>/archives/20261119-wetype-eval/`。
4. **证据副本的例外**：`*/evidence/` 下的归档副本（原 findings、日志、台账）里残留的原沙盒路径算**来源标注**，
   不要求逐条改写；其「已清理、搬到哪」由同目录 `README.md` 统一说明。

「新归档补一行」「引用 `scratch/` 必须注明已清理及归档位置」这两条已由
`scripts/check-repo-rules.py` 的 `archive-index-completeness` 与 `scratch-references-annotated` 强制，
本页不再复述。

## 五、已知未执行项

1. **2026-12-04 文档审计的偏离**：`reports/doc-audit-20261204/REPORT.md`（已删除）
   的预登记规则字面上要求删掉 `docs/` 的 27 份文档，实际只删了「指令层」——`docs/specs/` 的 9 份契约与
   `docs/reports/` 的历史报告当时保留为按需参考。该偏离已于 2026-12-08 的发布前瘦身补齐：`docs/reports/`、
   `docs/wetype-eval/` 与 `docs/specs/evidence/` 整目录删除，`docs/specs/` 保留 12 份实现契约。
