# 数字串记忆补全（number memory）与数字联想

> 状态：引擎已实现；**宿主侧联想本轮补齐**，单测已写、待统一构建执行，真机未验收。
> 行为参照微信输入法 4.0.1 的 Number Association，调研证据原在
> `docs/specs/evidence/number-memory/findings.md`（含两轮静态取证的符号与字节事实；同目录另有 `findings-java-dex.md`、`findings-native.md`；证据目录已随研究记录删除）。

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: number-memory.processor-order
diagnostic: number-memory.candidate-strip

<!-- verified-by: app/src/test/java/com/liyu/ime/smart/NumberAssociationControllerTest.kt -->


本文件是「数字联想」的唯一事实来源。句子联想（下一词续写）是另一条能力，结论见
[`sentence-association.md`](sentence-association.md)。

## 1. 目标与非目标

**目标**：用户上屏过或复制过的纯数字串（手机号、证件号、卡号、单号），在下次输入其前缀时以候选形式补全。

**非目标**（本版明确不做）：
- 非数字长串（姓名、地址、邮箱）的记忆；
- 实体识别——不判断"这是手机号"，只按数字长度与来源分层（与微信输入法一致）；
- 云端同步；
- T9 schema 下的补全（数字是编码本体，明确禁用）。

## 2. 组件

数字联想有**两条互不依赖的路径**，出厂主题只走宿主那条：

| 路径 | 触发 | 是否进 Rime 组合 | 本版状态 |
|---|---|---|---|
| 宿主侧（数字页「1」…「0」） | `commit` 直提 | 否 | **出厂生效路径** |
| 引擎侧（`liyu_number_memory_*`） | 数字 keycode 进 composition | 是 | 就绪但软键盘不产生该事件；保留给物理键盘与后续布局 |

两条路径读写同一份存储（`<user_data_dir>/number-memory.tsv`），因此「打一次、两处都能联想」。

### 2.1 引擎侧

| 层 | 文件 | 职责 |
|---|---|---|
| 存储 | `liyu_plugin/core/number_memory.{h,cc}` | 归一化、前缀索引、打分、过期与淘汰、TSV 持久化 |
| processor | `liyu_plugin/processors/number_memory_processor.cc` | 数字键进 composition；无匹配时提交并放行 |
| translator | `liyu_plugin/translators/number_memory_translator.cc` | 前缀命中出候选（最多 3 条） |
| 注册 | `liyu_plugin/liyu_module.cc` | `liyu_number_memory_processor` / `liyu_number_memory` |
| JNI | `rime_jni.cc` | `setNumberMemoryDirectory` / `configureNumberMemory` / `upsert` / `list` / `delete` / `clear` |

**加载顺序（关键）**：`engine.cc:167-195` 的 processor 链遇 `kRejected` 直接 break，而 `speller` 对非 alphabet 键即 reject。因此 processor 必须排在 `speller` 之前，且排在 `selector` 之前：

```
liyu_mixed_caps_processor, ascii_composer, liyu_pinyin_batch,
recognizer, key_binder, liyu_number_memory_processor, speller,
punctuator, selector, navigator, express_editor
```

### 2.2 宿主侧（本版新增，出厂生效）

| 文件 | 职责 |
|---|---|
| `com.liyu.ime.smart.NumberAssociationController` | 数字串缓冲、前缀过滤、后缀计算、记忆库快照、T9 门 |
| `com.liyu.ime.smart.NumberMemoryBridge` | 推开关与限额；`settle`/`cacheNumberMemory` 负责写库与读缓存 |
| `com.liyu.ime.candidates.compact.CompactCandidateDelegate` | 把联想行注入紧凑候选条（`showNumberAssociation`） |
| `com.liyu.ime.bar.InputBarDelegate` | 有候选时标点条让位；数字页隐藏应用图标并回收格位 |
| `com.liyu.ime.candidates.CandidateForgetting` | 长按菜单按族门控（数字行「忘记该号码」） |
| `AppPrefs.NumberMemory` | 开关（默认开）、上限、过期天数、最短长度 |

## 3. 宿主侧链路

数字页的 `1`…`0` 是 `click: { label, commit }`，点击走
`KeyView` → `CommonKeyboardActionListener` → `commitPanelText` → `ic.commitText`，
**不建立组合、不产生 `CommitTextMessage`**，所以引擎那条路径看不见这些数字。宿主因此自己接管：

```mermaid
flowchart LR
  K[数字页 commit 直提] --> CT[commitTextWithResult]
  CT --> H[NumberAssociationController.onCommittedText]
  H -->|读光标前真实文本| B[数字串缓冲]
  B --> S[suggestions: 前缀过滤 ≤3 条]
  S --> R[CompactCandidateDelegate 注入联想行]
  R --> BAR[候选条: 显示全文, directCommit=后缀]
  H -->|数字串结束| M[NumberMemoryBridge.settle: upsert + 缓存]
```

**数字串来源**：不是自己累计按键，而是**上屏后读光标前的真实文本**（`InputConnection.getTextBeforeCursor`）取末尾连续数字。退格、删除、移动光标、宿主改写都能自然反映，不会出现「删掉的数字还留在缓冲里」导致的错位补全。只有可能牵涉数字串时（本次上屏是数字，或上一段数字串还没结束）才多这一次跨进程读取，普通汉字上屏不付这个代价。

**写入记忆**：只把**本输入法自己上屏的那一段**写进库（`typedCount` 与数字串长度一致的判据）。输入框里本来就有、用户没打的号码不会被存下来。数字是一位一位直提的，单次上屏永远够不到最短长度，所以写库发生在**数字串结束时**（非数字上屏、切输入框、编辑器被外部清空），并附带 `use_count++`。

**读取缓存**：`listNumberMemory()` 是全表返回（上限 2000 条），不能每次按键都读。快照只在需要时读一次（首次、超过 10 s、写完库之后、删除之后），随后前缀过滤在内存里做。

**展示与提交**：候选**显示全文**（不脱敏，脱敏只发生在引擎 translator 内部），点按只提交**缺少的后缀**（`IndexedCandidate.directCommit`），所以已打出的数字不会被重复提交。手打 `86` 国家码时按归一化前缀匹配（与 `NormalizeNumberMemoryKey` 同口径），后缀按去掉 86 的键计算。

**让位与格位**：数字页顶部原本被标点条独占（`barAnimator` 被 `GONE`）。现在只要候选行非空，标点条完全隐藏、候选条完整可点；联想行消失后标点条恢复。数字页同时隐藏左端应用图标，那一格宽度返回给标点条/候选行；「隐藏输入栏」开启时整条仍一起隐藏。

## 4. 数据模型与持久化

```
key    : 归一化数字串（仅 0-9；13 位且以 86 开头且第 3 位为 1 时去掉 86）
value  : raw / first_seen / last_used / use_count / source(0=上屏,1=剪贴板)
```

存储：`<user_data_dir>/number-memory.tsv`，首行 `# rime-liyu-number-memory 1`，每行 6 个 TAB 字段。
写入走"临时文件 + rename"的原子替换，与 `smart_imported.tsv` 同一套做法；不引入第二个存储引擎。
上限 2000 条（可配），文件读取上限 4 MiB。

## 5. 匹配与排序

- 触发（宿主）：光标前连续数字达到 `min_length`；无组合（`composition.length == 0`、无 preedit）。
- 触发（引擎）：当前 composition 全为数字；`HasPrefix` 命中才接管该键。
- 匹配：归一化后前缀；完全相同的 key 不再补全。
- 上限：3 条（宿主 `MAX_ASSOCIATIONS` 与引擎 translator 同值）。
- 打分：`log2(1 + use_count) × exp(-Δdays·ln2 / half_life)`（引擎侧 `ScoreLocked`）；宿主快照按 `use_count` 降序、`last_used` 降序排，同 key 去重。
- 半衰期不是独立默认值：宿主下发的 `halfLifeDays = expireDays() / 2 + 1`（整数除法），`expireDays()` 读 `AppPrefs.NumberMemory.numberMemoryExpireDays`（默认 7，可配 1–365），所以出厂半衰期是 **4 天**（`expireDays()` 取 1 时为 1，365 时为 183）。
- 限额下发的参数顺序：`configureNumberMemory(maxEntries, expireDays, halfLifeDays, minLength)`（`RimeApi`、`Rime.kt` 与 JNI `Java_com_osfans_trime_core_Rime_configureNumberMemory` 同序）；`NumberMemoryBridge.configure` 依次填 `maxEntries()`、`expireDays()`、`expireDays() / 2 + 1`、`minLength()`。
- 引擎初值与下发值：原生 `NumberMemoryStore` 的成员初值是 `expire_days_ = 7`、`half_life_days_ = 7`，但每次 `onStartInputView` 与切方案（`SchemaMessage`）都会重推一次 `SetLimits`（`expire_days`、`half_life_days` 各自 clamp 到 1–3650），运行时取值以宿主推导的 4 天为准。
- 过期：`use_count < 2` 且超过 `expire_days`（默认 7）不参与（引擎侧；宿主只读引擎已过滤的库）。
- 展示：引擎侧 `sensitive`（≥15 位）只显示后四位；**宿主侧显示全文**，选中后上屏完整串。

## 6. 写入

| 来源 | 触发点 | 门槛 |
|---|---|---|
| 上屏（引擎提交） | `TrimeInputMethodService` 的 `RimeMessage.CommitTextMessage` | 归一化后纯数字且 ≥ `min_length` |
| 上屏（键盘直提） | `commitTextWithResult` 成功后 `NumberAssociationController.onCommittedText` | 数字串结束且整段都由本输入法打出 |
| 剪贴板 | `ClipboardHelper.OnClipboardUpdateListener` | 同上；另受开关与敏感框约束 |

同 key 重复写入 → `use_count++`、`last_used=now`、`source` 取最新。

## 7. 隐私

- `OfflinePrivacyPolicy.sensitiveEditor` 为真时：宿主不喂缓冲、不写库、不出候选；引擎侧 `smart_sensitive_input` 是第二道门。
- **默认开启**（`AppPrefs.kt` 的 `NUMBER_MEMORY_ENABLED`）：前缀补全是主流输入法的基础能力，且存储只在本机（不联网、不上传）。设置里可随时关闭，关闭后既不写也不联想。
- 只记「用户自己打出来的数字」：输入框里原有的号码不会被存。
- 管理页脱敏展示、可单删、可清空；候选条长按也能直接「忘记该号码」。
- 不打印内容到日志。

## 8. 异常与恢复

| 情况 | 行为 |
|---|---|
| 目录未绑定 | 组件退化为 no-op，输入不受影响 |
| TSV 头不符 / 文件过大 | 记 WARNING 并从空库开始，旧文件留在原处 |
| 写入失败 | 临时文件删除，内存态保留，下次写入重试 |
| 超过上限 | 按 `last_used` 淘汰最旧 |
| 读缓存失败 | 保留上一次快照；联想最多晚一次刷新，不阻塞输入 |
| 删除失败（长按忘记） | Toast 提示，候选行保留 |
| T9 方案 | 数字是编码本体：不联想、不写库（与原生 `SchemaUsesDigitAlphabet` 同判据） |

## 9. 验收用例

1. 手输 `13800138000` 上屏 → 输 `138` 前六位 → 候选条出现完整号码，点按只补后缀。
2. 复制 `13900139000` → 输 `139` → 候选出现，注释显示"剪贴板"。
3. 密码输入框 → 输 `138` → 无补全候选。 <!-- verified-by: app/src/androidTest/java/com/liyu/ime/smart/NumberMemoryDeviceTest.kt#sensitiveEditorSuppressesCompletion -->
4. T9 schema → 输数字 → 走原有编码，无补全。
5. 记忆一条后 8 天不用（且只用过 1 次）→ 不再出现。
6. 管理页删除该条 → 立即不再出现；候选条长按「忘记该号码」→ 该行当场消失。
7. 关闭总开关 → 既不写入也不输出。
8. 输入不在记忆里的数字（如 `{{PHONE_0ldj4hpn}}`）→ 与改动前逐键一致。

## 10. 已验证 / 未验证

- **设备测试（真 librime + 真 schema，模拟器 x86_64，上一轮）**：`app/src/androidTest/.../NumberMemoryDeviceTest.kt`，8 个用例全过——上屏号码补全、剪贴板号码补全、未匹配数字不接管、总开关关闭不出候选、敏感框不出候选、删除后不再补全、输入完整号码不再补全、T9 schema 下不出补全。**注意：这些用例全部用 `processKey` 驱动，覆盖的是引擎路径，不是数字页直提。**
- **存储行为测试（上一轮，交叉编译后在 `/data/local/tmp` 直跑）**：27 项断言全过，含归一化、去掉 86 国家码、长度门槛、前缀命中、`use_count` 累加、来源保留、重载持久化、单删、清空、脱敏、过期。
- **宿主侧单测（本轮新增，尚未执行）**：
  - `app/src/test/java/com/liyu/ime/smart/NumberAssociationControllerTest.kt`：前缀命中、同 key 去重、上限 3、短于 `min_length` 不出、总开关关闭不出、敏感框不出、打完整串不再补全、86 国家码后缀、T9 不出、数字串结束写库、输入框原有数字不写库、退格以编辑器文本为准、空闲超时断开。
  - `app/src/test/java/com/liyu/ime/smart/NumericPageMarksTest.kt`：数字页键盘识别与键帽可提交字符（内联 / 预设键 / 滑动）。
  - `app/src/test/java/com/liyu/ime/smart/ReferencePunctuationCatalogTest.kt`：全角半角归一化、按键帽做差集、空目录兜底。
  - `app/src/test/java/com/liyu/ime/candidates/CandidateForgettingTest.kt`：长按菜单的族门控。
- **仍未覆盖**：候选条与标点条的触摸时序、联想行的点击级 UI 测试、`getTextBeforeCursor` 在各家输入框上的时延、真机（arm64）验收。

**实现与早期草案的差异**：持久化从 LevelDB 改为 TSV（沿用 `smart_imported.tsv` 的做法，避免引入第二个存储引擎）；`SetDirectory` 现在会 `mkdir` 目标目录，否则目录不存在时写入会静默失败（上一轮测试发现的 bug）；总开关默认值由「关」改为「开」（本版，理由见 §7）。
