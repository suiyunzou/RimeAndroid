# 候选生成、组合光标与触控时序契约

适用范围：万象全拼中文 QWERTY（schema `wanxiang`），候选由原生插件 `rime_liyu`（`app/src/main/jni/librime_jni/liyu_plugin/`）产出。小鹤双拼及其他方案需要各自核对词典与模型接口后再启用。

<!-- evidence-header -->
> **可机检证据**：`docs/specs/` 每份契约都挂两样东西——`verified-by` 指针（指向真正覆盖它的测试）和 `diagnostic` 标签（设备侧观测时用这个名字）。缺一个，`scripts/check-repo-rules.py` 的 `specs-carry-evidence` 就失败；所以本段是状态，不是承诺。

diagnostic: candidate.stream-wire
diagnostic: candidate.fixed-menu-length
diagnostic: candidate.exact-before-fuzzy
diagnostic: candidate.whole-word-substitution
diagnostic: touch.tap-settlement
diagnostic: touch.dropped-letter-count
diagnostic: caret.offset-conversion
diagnostic: trace.fast-type

<!-- verified-by: app/src/androidTest/java/com/liyu/ime/smart/CandidateRankingContractDeviceTest.kt#exactSpellingOutranksFuzzyMatch -->
<!-- verified-by: app/src/androidTest/java/com/liyu/ime/smart/CandidateMenuProbeDeviceTest.kt -->
<!-- verified-by: app/src/test/java/com/liyu/ime/smart/QuickTapRetentionTest.kt -->
<!-- verified-by: app/src/test/java/com/liyu/ime/smart/TypingBlackBoxTest.kt -->


原 `work/lua-sources/` 下的同名脚本已于 2026-12-08 随研究记录删除，不得作为实现依据；现行实现一律以 `liyu_plugin/` 的 C++ 与 `wanxiang.schema.yaml` 的挂载为准。

## 一、总不变量

| 编号 | 不变量 | 依据 |
| --- | --- | --- |
| I1 | 触摸层只决定「落哪个字母」，不改组合串；组合串只由 Rime 会话推进 | `SmartKeyboardTouchController.dispatchTap` → `KeyView.onRelease` → `listener.onKey` |
| I2 | 候选菜单顺序默认等于翻译器产出顺序，但**不是恒等式**：`liyu_char_grammar` 会按候选注释里的 `local:correction\|` 标签把纠错行固定在精确行之后，即改写第 1、2 位 | `wanxiang.schema.yaml:69-74`（`engine/filters`，无 sorter）+ `char_grammar_filter.cc:109-123` |
| I3 | 智能候选路径要求 `caret_pos == input.size()`；光标一旦不在末尾，前缀、邻键、错拼、解析修复、上下文重排同时失效，只剩原生日志翻译。**例外：`LiyuNeighborCorrectionTranslator::Query` 不检查 `caret_pos`**（未覆盖 / 待实测） | `strict_local_repair_translator.cc` 的 `Eligible` / `CollectFuzzy` / `KeyRepairReady`；`char_grammar_filter.cc` 与 `correction_ranker_filter.cc` 的入口门槛（后者未挂载）。**按符号名查，不要按行号查**。`short_correction_translator.cc` 与 `sentence_model_filter.cc` 已分别随提交 `d41ca62`（2026-12-03）删除 |
| I4 | 偏移单位分两条通道，不能混用：① librime 的 `caret_pos`、`input`、`segment`、`set_caret_pos`/`get_caret_pos` 是 **UTF-8 字节**；② `CompositionProto` 的 `cursorPos`/`length`/`selStart`/`selEnd` 已被原生桥换成 **码点计数**（`app/src/main/jni/librime_jni/helper-types.h:72-95` 的 `utf8::unchecked::distance`）；③ Kotlin 字符串下标是 **UTF-16**。三者之间的换算只允许在 `PreeditOffsets` 一处实现 | `helper-types.h:92-95`；`PreeditOffsets`；`PinyinComposingScrubber.rimeCaretPosition` |
| I5 | 一个候选菜单只来自一次 Rime 任务。触摸决策不得重排已发出的候选 | `RimeDispatcher` 串行队列 |

## 二、候选生成契约

### 2.1 层级与门槛

| 层级 | 实现 | 输入长度 | 条数上限 | 开关（默认） |
| --- | --- | --- | --- | --- |
| 全拼直译 | 内嵌 `pinyin_main` / `exact_main` `script_translator` | 不限 | 由 `checked == 32` 截断 | 常开 |
| 部分跨度补充 | schema 挂载 `script_translator@extra_main`（`extra_main` 关句子 / 补全 / 用户词典，`strict_spelling: true`） | 不限 | 由词典条目决定（`max_homophones` 不约束直译） | 常开 |
| 模糊音 | `core/compatibility_matcher.cc` `Fuzzy` | `kMaxInput=80` | `kFuzzyLimit=4` | 由 `FuzzyPinyinPatch` 写入 `speller/algebra` |
| 邻键纠错 | `translators/neighbor_correction_translator.cc` | `kMinInput=3`..`kMaxInput=80` | `kMaxCandidates=32` | `smart_correction`（开） |
| 局部修复 | `translators/strict_local_repair_translator.cc` | `Eligible`：`kMinInput=12`..`kMaxInput=80`（只决定是否打 `strict_full` 探测日志，不参与候选生成） | `kMaxCandidates=8` | `smart_correction` 且非 `strict_local_repair_disabled` |
| 漏字母/近邻键修复 | 同上的 `KeyRepairCandidates`（门槛 `KeyRepairReady`） | `KeyRepairReady`：`input.size() >= 2`..`kMaxInput=80` | 每个修复串只取 1 条（取到即 `break`），串数 ≤ `min(kRepairVariants, query_limit)` ≤ `kRepairQueries=24`；每串扫描 `checked < kMaxCandidates=8` | 同上 |

`kTopSlots=3`（首页精确槽预算）、`kRepairVariants=kRepairQueries=24`、`kRepairWorkBudget=120`、`kRepairMinQueries=4`、`kRepairMidSyllableQueries=4` 见 `strict_local_repair_translator.cc` 的匿名命名空间常量。`CollectPrefix` / `kPrefixLimit` / `kPrefixWideLimit` / `kPrefixDepth` / `kPrefixPerBoundary` / `kThinMenu` / `kPrefixWideBelow` / `RepairedCandidate` 已不在 `app/src` 全树，前缀截断通道随之消失。**该文件约 912 行，代码位置一律按符号名查，不要按行号查。**

### 2.2 契约条款

- **C1 覆盖区间与缺口。** 现行纠错通道只有两条带：邻键 `kMinInput=3`..`kMaxInput=80`（`neighbor_correction_translator.cc` 的 `LiyuNeighborCorrectionTranslator::Query`）与漏字母/近邻键修复 `input.size() >= 2`..`kMaxInput=80`（`strict_local_repair_translator.cc` 的 `KeyRepairReady`），在 3–80 整段重叠。`strict_local_repair_translator.cc` 的 `kMinInput=12` 只进 `Eligible`，而 `Eligible` 只决定是否打 `strict_full` 探测日志，因此 12 不是修复通道的下界。**缺口：输入长度 1 与 >80 没有任何纠错通道覆盖**（未覆盖 / 待实测是否需要）。历史上 4–11 的专用通道 `short_correction_translator.cc` 已于 2026-12-03（提交 `d41ca62`）删除。**改任一条带的边界都要重算这组覆盖。**
- **C2 菜单下限。** 首位为完整读音候选时，菜单必须仍可分页，或明确表示无更多候选。树内已无 `CollectPrefix` / `kThinMenu` 这类「菜单够厚就整体退出」的门槛；现行唯一的首页预算是 `kTopSlots=3`（`strict_local_repair_translator.cc` 的 `kTopSlots`，Branch 1 与 Branch 3 各用一次），它只决定精确行与模糊行的分界，不退出菜单。**「菜单薄时不得退出」在当前代码里没有对应实现，属未覆盖 / 待实测。**
- **C3 完整输入的漏字母修复必须可达。** 输入能被切分为合法音节（`PinyinSyllables::Analyze` 的 `SyllableAnalysis.complete == true`）不等于用户意图正确。树内已无 `RepairedCandidate`；现行修复由 `KeyRepairCandidates` 产出，形态是类型为 `missing_letter` 的 `SimpleCandidate`。`KeyRepairReady` 不看 `complete`，Branch 1 / Branch 2 / Branch 3 与 `first` 兜底都通过同一个 `take_repairs` 取这份列表；`Analyze` 只用来选查询额度（`mid_syllable` 时 `kRepairMidSyllableQueries`，否则按 `kRepairWorkBudget / keys` 与 `kRepairMinQueries` 取阶梯）。因此「完整输入拿不到漏字母修复」在当前代码里不成立；§7 的 `wokankanetan` 基线是旧包实测，不要按它推断现行行为。
- **C4 歧义不得静默丢弃。** 漏字母修复出现多种可能时必须按词典权重取前 N（N ≤ 2 次查询），不得直接放弃。
- **C5 预算显式。** 任何新增修复搜索必须带可计数的预算：`analyze()` 调用次数、候选查询次数。沿用既有 `checked == 32`（`strict_local_repair_translator.cc` Branch 1 的收集循环）与 `checked < kMaxCandidates`（`KeyRepairCandidates`）的计数约定，修复串的查询额度是 `kRepairQueries` / `kRepairWorkBudget` / `kRepairMinQueries` / `kRepairMidSyllableQueries`；禁止无上界扫描。**按符号名查，不要按行号查。**
- **C6 开关默认值以「不改变既有菜单」为准。** 新增候选路径必须同时落地 schema `switches` 条目与 `SmartLanguageOptions.apply()` 映射，二者缺一不可；判据是 `CandidateMenuProbeDeviceTest` 的 D13 冻结集在开关关闭时逐行不变。
- **C7 模糊音只负责召回，不负责排序。** 拼写（候选注释里的音节串去声调后）与输入归一化串完全一致的候选为 `exact`，其余为 `fuzzy`。**首页前 3 位不得出现 `fuzzy`**：存在 `exact` 时，`fuzzy` 只能在 `min(exact 条数, 3)` 条 `exact` 之后出现。反例（2026-11-25 真机）：`zai` 的顺序是 在 / 摘 / 债 / 窄 / 宅 / **再** / 载 / 灾，同音精确候选「再」掉到第 6；`zhanli` 里精确的「战力」掉到第 8，前面全是黏腻/占你/詹妮这类模糊命中。 <!-- verified-by: app/src/androidTest/java/com/liyu/ime/smart/CandidateRankingContractDeviceTest.kt#exactSpellingOutranksFuzzyMatch -->
- **C7a 首页前 3 位是硬预算，不是「精确全排完再轮到模糊」。** 把 `fuzzy` 一律排到所有 `exact` 之后会同时打破两条既有断言：① `zhonggup` 这类切不开的输入根本没有 `exact`，模糊召回是唯一通路（实测首位退化成 `种股票`/`中古品`）；② `xunxianshi` 能完整切分（xun+xian+shi），但用户要的是 `虚拟现实`（xu ni xian shi）这种跨音节模糊读法，实测退化成只剩 `巡线是`。因此：`exact` 条数 < 3 时 `fuzzy` 紧跟其后；`exact` 条数 ≥ 3 时 `fuzzy` 从第 4 位开始。判据是 `CandidateMenuProbeDeviceTest.dumpExtendedLengthMenus` 的「first three slots」断言与 `CandidateRankingContractDeviceTest.exactSpellingOutranksFuzzyMatch`。
- **C8 整词替换不得抢首屏。** 任何通道（现在只剩邻键与局部修复）把整段输入替换成跨音节的整词猜测时，不得占据首页前 2 位。反例（2026-11-25 真机，当时由 `short_correction` 的单音节替换触发，该通道已于 2026-12-03（提交 `d41ca62`）删除）：输入 `danshixuyao` 时首候选是「但是不要」，把正确的整句「但是需要」压到第 2 位，用户退格 10 次重打（29.7 秒）。判据保留为 `CandidateRankingContractDeviceTest` 的 `wholeWordSubstitutionMustNotTakeFirstSlot`。 <!-- verified-by: app/src/androidTest/java/com/liyu/ime/smart/CandidateRankingContractDeviceTest.kt#wholeWordSubstitutionMustNotTakeFirstSlot -->
- **C9 部分跨度候选必须可达。** 输入能被完整切分时，局部修复通道的 `VerifiedReading` 只收「全覆盖读音」候选（`strict_local_repair_translator.cc` 的 `VerifiedReading`，按符号名查、不要按行号查），因此首音节单字、部分跨度楼盘词只能由 `extra_main` 补充通道提供。该通道**只允许词典直译**：`enable_sentence` / `enable_completion` / `enable_word_completion` / `enable_user_dict` 必须全部为 false，`strict_spelling: true`，否则会重新引入整句猜测与学习噪声。判据是 `PrefixRemainderProbeDeviceTest#dumpCandidateCounts`：`COUNT input=qingchu` 的条数 ≥ 20，且前 7 位仍是「清楚 / 清除 / 轻触 / 清初 / 请出 / 清出 / 倾出」。反例（2026-11-27 模拟器实测）：只挂 `liyu_strict_local_repair` 时 `qingchu` 只有 9 条，用户看到的「候选词太少」正是这条漏斗造成的，不是 UI 截断（UI 首屏 32 / 滑动 32 / 原生单次 64 都远大于 9）。

### 2.3 显示层过滤与重排

候选**菜单**顺序仍由翻译器产出顺序决定（I2：唯一的例外是 `liyu_char_grammar` 改写第 1、2 位，本节的显示层规则不参与）；下面四条只作用于**显示列表**（`CandidatePolicy`），不改引擎下标、不去重、不改分页游标：

| 规则 | 判定 | 默认 | 依据 |
| --- | --- | --- | --- |
| 中文隐藏纯拉丁 | 组合处于中文（非 `ascii_mode`、非拉丁方案、输入只含拼音字母/分隔符）时，整条候选只由 ASCII 字母/数字/空格/`'`/`-` 组成且含拉丁字母 → 隐藏 | 开 | 设备实测 `wo` 菜单混入 `woe / won / work / word / world` |
| 简体隐藏繁体 | 候选含任一「繁→简会变成另一个字」的字形 → 隐藏；`traditionalization` 开时不过滤 | 开 | 实测 `wo` 含 窩臥蝸渦萵撾齷，`qing` 含 請輕慶傾淸；数据 `assets/candidate-policy/t2s.txt`（3203 条，`scripts/gen-candidate-policy-assets.py` 从 OpenCC `TSCharacters` 生成） |
| 生僻字后置 | 候选的 CJK 字形全部在常用字集合内 = 常用，出现集合外字形 = 生僻；稳定分区，常用在前、两段内部顺序不变 | 开 | 数据 `assets/candidate-policy/common-chars.txt`（3871 字 = GB2312 一级 3755 + `〇` + 词库前 2 万词用字） |
| 候选长度上界 | 组合处于中文、且能从 preedit 撇号切分或整串最少音节切分算出音节数时，候选可见字符数 > 音节数 × 1 → 隐藏（`enen` 两音节挡掉 3 字的 `额呢恩`） | 开（兜底） | 上游靠切分隐式保证长度，句法模式 / 纠错透传 / 多通道拼接会绕过它，见 D8 |

- **D1 下标语义不变。** 过滤只隐藏行，引擎下标仍是 `collect(start + 序号)`；横条、滑动加载与展开窗共用同一份规则与字形表，避免「横条滤掉、展开窗还在」。
- **D2 高亮行永不过滤。** 空格会提交的那一行即使命中规则也保留，否则用户按空格提交的是看不见的行。 <!-- verified-by: app/src/test/java/com/liyu/ime/candidates/CandidatePolicyTest.kt#引擎高亮行（空格提交的那一行）永不过滤 -->
- **D3 空屏兜底。** 整屏被过滤空时退回原列表，候选栏不得变空。 <!-- verified-by: app/src/test/java/com/liyu/ime/candidates/CandidatePolicyTest.kt#整屏候选都被过滤时退回原列表，候选栏不会变空白 -->
- **D4 资产失败安全。** 两个字形表缺失或解析失败时，依赖它们的规则退化为「不过滤 / 不分区」，纯拉丁判定不依赖资产照常生效；字形表在后台线程加载并进程内只读一次，禁止逐候选调用 OpenCC JNI。
- **D5 顺序固定。** 过滤 → 长度上界 → 分层（L0 → L1 → L2，层内保序，见
  [`candidate-layering.md`](candidate-layering.md)）→ 生僻分区（按层各做一次）→
  `CandidateOrdering.applyEmojiFloor`。
- **D6 分页/候选窗常显不在范围。** `popup.PagedCandidatesUi` 的 `index` 是页内下标，加过滤会破坏点选映射；该路径暂不应用本策略。
- **D7 切换即时生效。** `OptionMessage` 的 `traditionalization` / `ascii_mode` 必须触发一次按当前响应重排（`InputView.DISPLAY_POLICY_OPTIONS`），否则切换后要等下一次按键。
- **D8 长度上界是兜底，不是主手段。** 原生长度机制由**切分**隐式保证：`script_translator` 的普通路径只按切分查词（逐音节单词 + 整段短语），候选覆盖的音节数天然等于切分音节数，所以同文/Rime 原版不需要任何「字数」判断。三层绕开它：① **句法模式**（`enable_sentence`，`max_sentences`）——librime 的「句子」是覆盖整串的任意词序列，会把同一串字母的每种合法切分都拼出来；② **纠错通道透传**——`liyu_neighbor_correction` 对「改完仍是原串读音」的行不改类型、不写 `⁣local:` 头、不降权（`neighbor_correction_translator.cc`）；③ **多 translator 按块拼接**——各通道词长分布不同，拼完必长短混排。2026-12-10 的止血轮改配置（`smart_corrector` / `mixed_caps` 的 `max_sentences: 1`、`smart_corrector/max_homophones: 7`、`grammar/delta_weight: 0`）压掉枚举量，但不能关句法模式本身（长句纠错与多余音节出自同一路径），所以这里保留一条显示层上界作为下限保证；音节数拿不到（英文直出、混输、9 宫格、单音节回退、切不开的串）时**不拦**，宁可不拦也不误杀。原生过滤器（JNI 跨度 + 重编 `librime_jni.so`，见 `docs/BUILD.md`）落地后把 `CandidatePolicy.LENGTH_BOUND_ENABLED` 改 `false` 即可整条下线。 <!-- verified-by: app/src/test/java/com/liyu/ime/candidates/CandidateLengthBoundTest.kt#enen 两个音节：三字的「额呢恩」被挡，两字的「恩恩」留下，引擎下标不前移 -->

判据：`CandidatePolicyTest`（29 例）+ `CandidateLengthBoundTest`（13 例）+ `CandidateLayeringTest`（10 例）+ `CandidateGlyphsTest`（11 例）+ 设备 `PrefixRemainderProbeDeviceTest#displayPolicyFiltersEngineMenu`（真实 `wo` 菜单 64 → 55 行，无纯拉丁、无繁体、生僻行连续落在尾部）。

## 三、组合与光标契约

- **E1 光标在末尾是不变量，不是可选状态。** 任何把光标移到组合中间的操作，必须在界面上可见，并且必须预期候选通道退化（I3）。
- **E2 迟到回声不得覆盖更新的组合状态。** `onUpdateSelection` 在比较前必须取组合快照，参照 `handleExternalEditorEdit` 的 `compositionAtDetection` 写法（`TrimeInputMethodService.kt:841-849`）。`handleCursorUpdate` 不能直接把 `newSelStart - candidatesStart` 与已推进的 `composingText.length` 比较：2026-11-27 实测该写法会把一次迟到回声当成「用户在组合串中间放光标」，`moveCursorPos` 把 librime 光标从末尾钉到中间（`caret 9 → 3`，preedit 变 `我q‸ingchu`），随后候选退回整句直译，等价于「选词后候选不刷新」。现行实现要求回声区域长度等于当前持有的 `composingText` 才承认中间光标，光标落在回声末尾时直接不动。判据是 `PrefixCandidateRefreshDeviceTest` 的迟到回声用例。
- **E2a 候选页与「响应」绑定，不与 `CompositionProto` 对象绑定。** 内联 preedit 模式下每个响应都会把缓存 composition 换成新的空 `CompositionProto`，所以候选页不能再用 `composition === composition` 判当前（同响应的页会自我失效），改用 `CandidateDisplayStamp.responseId` 单调响应号：同响应的页有效，更晚响应的页失效（`CandidateDisplayGateTest`）。点击/长按授权仍走 `CandidateContext.matches` 的引用判等。
- **E3 组合串的插入点必须可辨。** 组合串本身已由 librime 的 `soft_cursor` 在光标处插入 `‸`（U+2038，`context.cc:40-41`；开关默认开，`AppPrefs.kt:186`、`TrimeInputMethodService.kt:434`）。所以问题不是「没有光标字符」，而是：① `PreeditUi.stringWithCursor` 重建同内容字符串、对显示毫无作用（`PreeditUi.kt` 旧 164-173），② `‸` 在主题字体里对比度低、容易被读成「拼音被截断」。契约要求：光标在**末尾**时输出与既有渲染逐字节相同；光标在**中间**时必须有可辨的插入点标记，且标记不得改变文本内容、长度与测量。
- **E4 单次换算。** 所有 offset → caret 的换算只在 `PreeditOffsets`（`PreeditUi.kt`）实现。禁止在调用点各自 `text.substring(0, offset).toByteArray().size`（旧 `PreeditTextView.kt:94-95` 即此写法）。

## 四、触控时序契约

- **T1 顺序键是 DOWN 时钟，不是 UP 时钟。** 同一批重叠按下，字母顺序必须与 DOWN 顺序一致。
- **T2 抬指判定优先于 T1。** flick、长按、滑出键面、滑动输入成立时，该指不产生字母；此时顺序契约对该指不再适用。
- **T3 重叠结算只在「仍是本指按键」时生效。** 结算要求：仍在 `Mode.KEY`、无 `pendingFlick`、未进入滑动输入、指针几何位置落在原键面内。累计资格位 `tapEligible` 用于抬指路径，不得用作结算的唯一依据——它会在指针离开键面后永久失效，把一次正常的双拇指滚打降级成丢字母。
- **T4 丢字母必须可计数。** `SmartKeyboardTouchController` 的 `branch=CANCEL` 分支（`:287`）在 `flick.up` 返回 `TAP` 却未分发时必须计数，不得静默。
- **T5 迟到事件丢弃必须可计数。** `PointerEventPolicy.belongsToGesture` 拒绝归属时（`SmartKeyboardPointerDispatcher.kt:58-61`）必须计数。
- **T6 主线程预算。** `KeyView.onDraw` 不得每帧构造 prefs 对象、不得每帧写无障碍描述、不得每帧重复查询 Rime 会话。已完成：`ReferenceDisplayPrefs` 改为复用（原每键每帧构造两次）、`contentDescription` 与 `setStateDescription` 改为「值变了才写」（原每次绘制都触发无障碍树更新）、`getFirstSessionOrNull()` 每键每帧只查一次（原两次，会话查询是加锁的列表快照）。**不缓存**的是 `uppercaseLabels`/`cornerAction`/`flickDirection`/`showFinals`/`hintStyle`/`glideEnabled` 这类取值：`getSharedPreferences` 返回的内存实例上，`getBoolean`/`getString` 只是一次内存 map 查找，而字段缓存要引入 `OnSharedPreferenceChangeListener` 与失效时机，多出的状态不同步风险大于收益。判据是：只有跨进程/加锁/分配/无障碍通知这类非内存读才必须搬出绘制。
- **T7 不改变「滑出键面即取消字母」的产品语义。** `QuickTapRetentionTest` 已固化该行为，改动结算路径不得让滑动越界重新产生字母。
- **T8 边界命中按几何二次裁定，但只在强偏好时替换。** 命中测试把触点分配给包含它的那个键面；当触点已经贴近键面边界时，这个分配并不代表用户意图。契约：门槛是 `PinyinNeighborCommit.reachesNeighbor` 的 `|dx| ≥ EDGE_RATIO` 或 `|dy| ≥ EDGE_RATIO`，其中 `EDGE_RATIO = 0.485f`（**不是 0.40**；相对键心、以键宽/键高为单位的比例，见 `TypingBlackBox` 的 `TouchKeySample.dxRatio`），且 `PinyinTouchModel.allowsAlternate` 通过、且备选键是共享边界的邻键（`PinyinNeighborCommit.commits`）时，才**允许**改发邻键。**出厂默认只观测、不改字**：`SmartInputPrefs.neighborCommitEnabled` 默认 `false`，`CommonKeyboardActionListener` 把它传给 `PinyinNeighborCommit.typedLetter(letter, alternate, substitute, enabled)`，`enabled` 为 false 时返回原键字母；命中只写进 `TypingBlackBox` 的 `sub:true`（判据 `TypingBlackBoxTest` 的 `a neighbor replacement candidate is recorded as a substitution`）。反例（2026-11-25 真机）：`k` 键 `dx=0.49`（已算出 `alt=l`）仍发出 `k`，`b` 键 `dx=0.50` 发出 `b` 而非 `n`——两者都过 0.485 门槛，是开关关闭才不改字；`e` 键 `dx=-0.48`（`alt=w`）发出 `e` 则连门槛都不到。替换只走单指普通 tap 路径：`commits` 对 `settled`（T3 的重叠结算路径 `settleOverlappingTap`）、`pendingFlick`、`glideAllowed`、`calibrationEditor`、`calibrationEnabled == false` 与非字母键一律返回 false——结算路径的历史成功率是 68/68，任何退化都不可接受。
- **T9 边缘延迟必须与丢键区分。** 屏幕右边缘的区域在部分 ROM 上会被系统防误触延迟下发（实测 33 次 > 20ms 的按键 **全部**是 `⌫`，`ev.x ∈ [1010, 1027]`，屏宽 1080，P95 = 106ms、最大 156ms；同机字母键 lag 恒 3~5ms）。契约：① 键盘必须对自身右边缘区域声明系统手势排除区，把可消除的那部分延迟消掉；② 剩余延迟若应用层不可消除，连续删除必须按事件时间补步，不得丢步或卡死；③ 验收说明必须明确标注该延迟是系统行为而非 UI 线程卡顿。
- **T10 丢字母的判定阈值必须按位移比例而非绝对像素。** `TAP_DROPPED` 只在横向或纵向位移超过键宽/键高的 30%、或已构成 flick 时成立。反例（2026-11-25 真机）：`fouze` 首遍 `o` 键横向位移 28px（键宽 104px 的 27%）就被判滑出吞键，用户看到的是「按了没反应」。该阈值与 T7 不冲突：T7 约束的是「滑出键面即取消」，T10 约束的是「多少位移才算滑出」。

## 五、观测口径

`FastTypeTrace` 必须可在运行期开启，不重建 APK。指标集合固定为：

| 指标 | 含义 | 用途 |
| --- | --- | --- |
| `settleTry` / `settleOk` | 重叠结算尝试与成功次数 | T1/T3 是否生效 |
| `droppedTap` | `flick.up` 判为 TAP 但未分发的次数 | T4，直接对应「字母丢失」 |
| `staleEvent` | 归属校验丢弃的事件数 | T5，对应主线程卡顿 |
| `orderBreak` | 提交顺序与 DOWN 序号不一致的次数 | T1 违例 |
| 按键→组合 p50/p95 | 既有 `FluencyMetrics` | 区分卡顿与丢键 |
| `keys[].dx` / `dy` / `alt` | 每个字母键触点相对键心的比例与几何偏好邻键 | T8，边界命中的证据 |
| `down ... lag=Xms` | 事件下发延迟（`eventTime` 到主线程处理） | T9，区分系统边缘延迟与主线程卡顿 |

`TypingBlackBox` 的 JSONL 是上述指标的唯一落盘形态（`files/diagnostics/badcases.jsonl`，512 KB 滚动）；设备侧读数统一走 `adb exec-out run-as com.liyu.ime.debug cat files/diagnostics/badcases.jsonl`。

## 六、验收口径

- JVM：`.\gradlew.bat :app:testDebugUnitTest`，新增纯决策单测覆盖 T3/T4 分支与 C1 长度覆盖。
- 构建：`.\gradlew.bat :app:assembleDebug`。
- 设备：x86_64 模拟器（`sdk_gphone64_x86_64`，API 35）运行 `CandidateMenuProbeDeviceTest` 的 D13 冻结集，改动前后逐行对比；候选类改动必须先有关闭开关的等价比对。
- 原生库重建时才更新 `app/prebuilt/build-receipt.json`、`resource-changes.json` 与版本行（见 `docs/BUILD.md`「原生库构建」）。

### 6.1 本次实跑记录（2026-11-25 第二轮，x86_64 模拟器 `emulator-5554`，API 35）

本轮依据真机 31 回合数据集修 P0-A/P0-B/P2 与 P1-A/P1-B。数据与判据见 `scratch/20260417-candidate-caret-touch/`（`findings.md` + `raw/`）。该沙盒已归档到 `<资料根>/archives/20260417-candidate-caret-touch/`。

| 验证 | 结果 |
| --- | --- |
| `:app:testDebugUnitTest` | 813 用例通过（首轮 762，新增 51）；同时修掉「`org.junit.Test` 类从不执行」的空跑问题，5 个触控类迁到 Kotest |
| `:app:assembleDebug` | 通过（x86_64 与 arm64-v8a 均出包） |
| 原生库重建（双 ABI） | 6,842,760 / 6,895,680 字节，回执与 `resource-changes.json` 已同步并回读校验 |
| `CandidateMenuProbeDeviceTest` | **27/27 通过**（含 `zhonggup`、`xunxianshi` 的首页前 3 位断言） |
| `CandidateRankingContractDeviceTest`（新增） | **5/5 通过** |
| `ShortCorrectionDeviceTest` | 1/1 通过 |
| `RepairMenuProbeDeviceTest` | 1/1 通过 |
| `CandidateEdgeTapDeviceTest` | 失败：`Timed out: test activity focus`（断言未执行到业务逻辑，判为模拟器环境问题，待复核） |

设备侧排序实测（`adb logcat -d -s CandidateRankingContract:I`，保留于 `raw/emulator-ranking-final.txt`）：

| 输入 | 修复前 | 修复后 |
| --- | --- | --- |
| `danshixuyao` | 0 但是不要 / 1 但是需要 | **0 但是需要**，共 7 条 |
| `zai` | 5 再（0 在 / 1 摘 / 2 债 / 3 窄 / 4 宅） | **0 在 / 1 再 / 2 载**，fuzzy 摘/债/窄/宅 在 3..6 |
| `zhanli` | 7 战力 | **0 站立 / 1 战力 / 2 战栗**，fuzzy 在 3..6 |
| `zhonggup` | 0 种股票 / 1 中古品 | **0 中国** |
| `xunxianshi` | 只剩 巡线是 | **0 虚拟现实 / 1 巡线是** |
| 对照 `zhongguo` / `nihaoma` / `queding` / `fouze` / `zongguo` | — | 首候选均未变化；`zongguo` 仍能模糊召回中国 |

### 6.2 未覆盖的验证

| 项 | 缺口 | 原因 |
| --- | --- | --- |
| T1/T8 双拇指顺序与邻键改判 | 只有纯决策单测，缺设备级多指实测 | 需要向 IME 窗口注入多指 `MotionEvent`；`adb shell input` 只支持单指。P0-A 的改字能力已默认关闭，只保留 `sub:true` 观测 |
| T9 退格边缘延迟 | 只有排除区与连删补发，无真机复测 | 模拟器无 MIUI 边缘防误触。`setSystemGestureExclusionRects` 是否被 MIUI 采信未知；这是系统行为，应用层只能消除其中一部分 |
| E3 中间光标底衬 | 无截图 | 需要真实双指/拖拽把组合光标移到中间 |
| T6 无障碍守卫 | 无 TalkBack 实测 | 语义上只是「值相同则不写」，但未做读屏验证 |
| `zhanli` 的 `战力` | 仍排第 4 | `simplifier@emoji` 把 `站立` 的两个 `🧍` 影子插在其后；属过滤器层行为，未在本轮范围 |

### 6.3 2026-11-27 本轮实跑记录（x86_64 模拟器 `emulator-5554`，API 35，debug 包 `V1.0.5`）

本轮三件事：让「完整切分输入」也能拿到部分跨度候选（C9）、给候选栏加显示层策略（2.3）、修「选前缀候选后候选栏停在旧页」（E2/E2a）。设备包为 `pm clear` 后的全新部署。

| 验证 | 结果 |
| --- | --- |
| `:app:testDebugUnitTest` | 全绿（含新增 `CandidatePolicyTest` / `CandidateGlyphsTest` / `CandidateDisplayGateTest` / `ShippedThemeGeometryTest`） |
| `:app:assembleDebug` / `:app:assembleDebugAndroidTest` | 通过（x86_64） |
| `PrefixRemainderProbeDeviceTest#dumpCandidateCounts` | `qingchu` **9 → 64 条**（原生单次读上限），前 7 位仍是 清楚/清除/轻触/清初/请出/清出/倾出 |
| `PrefixRemainderProbeDeviceTest#selectPrefixKeepsRemainderForWoQingchu` | 选中「我」后 `preedit=我qing'chu`、剩余菜单 清楚/清除/轻触/清初/请出/清出/倾出（7 条不变） |
| `PrefixRemainderProbeDeviceTest#displayPolicyFiltersEngineMenu` | 字形表 3203/3871 条装载成功；`wo` 菜单 64 → **55 行**，无纯拉丁、无繁体、生僻行尾部连续 |
| `PrefixCandidateRefreshDeviceTest`（新增） | **3/3 通过**：前缀选词后横条刷新为剩余菜单；迟到回声不再把光标钉到中间；过期页仍被拒 |
| `CandidateRankingContractDeviceTest` | **6/6 通过**（新增部分跨度通道后排序契约未变） |
| `CandidateMenuProbeDeviceTest` | **27/27 通过**（冻结集未因新通道改变；两处 `selectCandidate(index, true)` 由分页下标改为全局下标） |
| `RepairMenuProbeDeviceTest` / `ShortCorrectionDeviceTest` | 1/1、1/1 通过 |

`wo` 菜单实测（`PrefixRemainderProbe:#displayPolicyFiltersEngineMenu`）：引擎 64 条含 `woe/won/work/word…`、`窩臥蝸渦萵撾齷`、`肟踒硪偓涴呙仴楃瓁臒…`；显示层输出 55 行，前段为 我/握/沃/卧/窝/涡/蜗/挝/斡/渥/莴/龌/倭/幄，生僻行（`肟` 起）连续在尾部。

## 七、实测基线（2026-11-25，x86_64 模拟器 API 35，`RepairMenuProbeDeviceTest`）

改动前的真实菜单，用作回归判据。命令：`adb logcat -d -s RepairMenuProbe:I`。

`wokankanetan`（12 字母，`analysis.complete == true`）共 5 条：

| 序号 | 文本 | 来源 |
| --- | --- | --- |
| 0 | 我看看额谈 | 全拼直译 leader |
| 1 | 我看看特案 | `ParseRepairCandidate`（同长度编辑，加不出漏字母） |
| 2 | 我看看额 | 前缀 drop 1 |
| 3 | 我看看 | 前缀 drop 2 |
| 4 | 我看 | 前缀 drop 3 |

这张表是 2026-11-25 旧包的实测记录：`kPrefixDepth` 与它所在的前缀截断通道、以及表中的 `ParseRepairCandidate`，现已都不在 `app/src` 全树，「菜单里没有漏字母修复」不要按它推断现行行为（现行修复通道见 C3）。

`zongguo`（zh/z 容错）只有 2 条：总过、宗。**没有 中国**，证实模糊音通道恒空。`zhongguo` 作对照有 8 条且 中国 居首，说明直译链路正常。

`wozjendezhidao`（15 字母，`analysis` 无效）返回 40 条以上、全部是首音节单字（我/握/沃/窝/涡…）。这是 `exact_main` 的部分跨度候选被原样拼进菜单，属既有行为，本轮不改；但它是「菜单全是废候选」的主因之一，需单独立项。

### 7.1 改动后的菜单（同机同包，原生库重建后）

| 输入 | 改前 | 改后 |
| --- | --- | --- |
| `wokankanetan` | 5 条，无漏字母修复 | 7 条，**idx1 = 我侃侃而谈** |
| `zongguo` | 2 条，无 中国 | 6 条，**idx1 = 中国** |
| `wozhendezhidao` | 7 条 | 6 条，首位仍为 我真的知道，未新增噪声 |

`wokankanetan` 的最终菜单：我看看额谈 / **我侃侃而谈** / 我看卡了谈 / 我看看特案 / 我看看额 / 我看看 / 我看。

修复候选不抢占首位的理由：引擎自身的 `quality()` 把「我看看诶谈」排在「我侃侃而谈」之前（我/看/谈 是高频单字），所以排序改用「成分词数」——修复读法的 `Sentence::components()` 必须严格少于字面 leader 才入选。这条闸门同时守住两件事：`wokankanetan` 得到修复，`wozhendezhidao`（本就切分良好）一条都不加。

### 7.2 C1（覆盖区间）的实测证据

这张表是 2026-11-25 旧包的实测记录，当时局部修复的下界还是 12：

| 输入 | 长度 | 结果 |
| --- | --- | --- |
| `wokankanetan` | 12 | 第二位 `我侃侃而谈`（局部修复生效，≥12 带） |

`womwnde`（7 键，首位「我们的」）当年由 4–11 的专用通道 `short_correction` 命中；该通道于 2026-12-03（提交 `d41ca62`）
随 `short_correction_translator.cc` 删除。按现行 C1，2–80 由 `KeyRepairReady` 覆盖、3–80 由邻键通道覆盖，
但**这两条输入在现行包上都没有重测**，不要把它们当作现行判据。

### 7.3 邻键纠错组件的挂载实测

`liyu_neighbor_correction` 现为**常驻挂载**：`wanxiang.schema.yaml` 的 `engine/translators` 列有 `liyu_neighbor_correction`，`liyu_module.cc` 的 `rime_liyu_initialize` 注册同名组件，门槛在 `LiyuNeighborCorrectionTranslator::Query`（`smart_correction` 开、非 `ascii_mode`、非 `smart_sensitive_input`、`kMinInput=3`..`kMaxInput=80`）。下面是 2026-11 把它加进 `engine/translators` 那一轮的实测，**该挂载没有回滚**：

| 输入 | 挂载前 | 挂载后 |
| --- | --- | --- |
| `wokankanetan` | 7 条 | 37 条 |
| `dexjaoguo` | 5 条 | 37 条 |
| `zhognguo` | 4 条 | 32 条 |
| `penyou` | 6 条 | 32 条 |

四个输入的首位候选**一条都没变**，新增的全是 `地/得/的` 单字尾与 `色彩各异`、`度厄星君`、`大额蟹` 一类 `local:correction` 噪声。这组数字是挂载当轮的实测，其后的邻键通道与 `liyu_char_grammar` 改动未在此表内复测（未覆盖 / 待实测），因此它只能说明挂载当时的取舍，不能当作现行菜单判据。

## 八、明确不做

- 不在 `ACTION_DOWN` 直接落字母。会破坏 flick、长按、滑动输入与滑出取消四项既有语义。
- 不给 `engine/filters` 加 sorter。菜单顺序由产出顺序决定，加 sorter 只会掩盖产出侧的根因。
- 不复用已删除的 `work/lua-sources/` Lua 脚本作为修复落点。
- 不给仍未挂载的组件加挂载。`liyu_neighbor_correction` 已经常驻挂载（见 §7.3），不在本条范围；仍未挂载的是 `liyu_correction_ranker`、`liyu_correction_context`（filter）与 `liyu_local_dictionary`（translator）：挂载前必须先证明能改善首位，否则只增加分页。`liyu_sentence_model` 在 `app/src` 全树零引用，已于 2026-12-03（提交 `d41ca62`）连同实现一起删除；`liyu_module.cc` 的 `rime_liyu_initialize` 现注册 15 个组件（5 filter + 1 grammar + 5 translator + 3 processor + 1 segmentor）。
- 不为了提高前缀条数而加深前缀截断深度。`kPrefixDepth` 与它所在的前缀截断通道已不在 `app/src` 全树；`strict_local_repair_translator.cc` 的 Branch 1 只收 `VerifiedReading` 全覆盖读音行，短于全输入的行由 `script_translator@extra_main`（C9）补充。
- 不在引擎侧加「去英文 / 去繁体 / 生僻后置」的过滤器。这三条是显示层策略（2.3），只隐藏或分区显示行；引擎菜单必须保持可复核（I2），否则点选下标与诊断日志都会与显示不一致。分页模式（`popup.PagedCandidatesUi`）在改造页内下标映射之前同样不套用。
- 不给 `extra_main` 开句子 / 补全 / 用户词典。它存在的唯一理由是 C9 的部分跨度召回；打开这三项会把整句猜测与学习噪声重新灌回菜单（实测未开时 `qingchu` 前 7 位稳定，开 `enable_completion` 会额外引入整句候选）。
