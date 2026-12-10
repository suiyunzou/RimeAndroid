package com.liyu.ime.smart

import android.content.Context

/** Small, app-private preferences shared by the live keyboard and its settings panel. */
class SmartInputPrefs(private val context: Context) {
    private val prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    var smsCodeSuggestion: Boolean
        get() = prefs.getBoolean("sms_code_suggestion", false)
        set(value) { prefs.edit().putBoolean("sms_code_suggestion", value).apply() }
    var wheelSlots: List<String>
        get() = prefs.getString("wheel_slots", null)?.split(',')?.filter { it in ACTIONS }?.distinct()?.take(6)
            ?: RadialMenuGeometry.DEFAULT_SLOTS
        set(value) { prefs.edit().putString("wheel_slots", value.filter { it in ACTIONS }.distinct().take(6).joinToString(",")).apply() }
    var wheelStyle: String
        get() = prefs.getString("wheel_style", "rainbow") ?: "rainbow"
        set(value) { prefs.edit().putString("wheel_style", value).apply() }
    var originGlow: Boolean
        get() = prefs.getBoolean("origin_glow", true)
        set(value) { prefs.edit().putBoolean("origin_glow", value).apply() }
    var followFinger: Boolean
        get() = prefs.getBoolean("follow_finger", true)
        set(value) { prefs.edit().putBoolean("follow_finger", value).apply() }
    var wheelIconVisibility: String
        get() = prefs.getString("wheel_icon_visibility", "all") ?: "all"
        set(value) { prefs.edit().putString("wheel_icon_visibility", value).apply() }
    var wheelFocusStyle: String
        get() = prefs.getString("wheel_focus_style", "lens") ?: "lens"
        set(value) { prefs.edit().putString("wheel_focus_style", value).apply() }
    var wheelCursorPlacement: String
        get() = prefs.getString("wheel_cursor_placement", "finger") ?: "finger"
        set(value) { prefs.edit().putString("wheel_cursor_placement", value).apply() }
    var wheelMotionStyle: String
        get() = prefs.getString("wheel_motion_style", "snappy") ?: "snappy"
        set(value) { prefs.edit().putString("wheel_motion_style", value).apply() }
    var wheelOriginPlacement: String
        get() = prefs.getString("wheel_origin_placement", "finger") ?: "finger"
        set(value) { prefs.edit().putString("wheel_origin_placement", if (value == "space_center") value else "finger").apply() }
    /** Function bound to the keyboard's bottom-right key; "voice" keeps the offline microphone. */
    var cornerAction: String
        get() = prefs.getString("corner_action", "voice")?.takeIf { it == "voice" || it in ACTIONS } ?: "voice"
        set(value) { prefs.edit().putString("corner_action", if (value == "voice" || value in ACTIONS) value else "voice").apply() }
    var uppercaseLabels: Boolean
        get() = prefs.getBoolean("uppercase_labels", false)
        set(value) { prefs.edit().putBoolean("uppercase_labels", value).apply() }
    /**
     * 「模糊音」last chosen switch state. The effective folding lives in the schema's owned
     * `speller/algebra` block (see `FuzzyPinyinIntegration`); this flag only records the user's
     * choice. It used to be declared in the removed opening-animation preferences, so the store
     * and key are kept unchanged (`smart_input` / `fuzzy_pinyin_enabled`) and values saved by
     * older installs still read back here.
     */
    var fuzzyPinyin: Boolean
        get() = prefs.getBoolean("fuzzy_pinyin_enabled", false)
        set(value) { prefs.edit().putBoolean("fuzzy_pinyin_enabled", value).apply() }

    /**
     * 模糊音八对的页面缓存（形如 `z_zh,n_l`，空串表示全关）。
     *
     * 真正的开关状态在所选方案 `patch:` 段的 `speller/algebra` 里，由
     * [FuzzyPinyinIntegration] 读写；这里只保存最近一次读到的结果，供输入页入口
     * 显示「未开启 / n 对已开启」。它不参与输入运行时，写错也不会改变引擎。
     */
    var fuzzyPairs: String
        get() = prefs.getString("fuzzy_pairs", "").orEmpty()
        set(value) { prefs.edit().putString("fuzzy_pairs", value).apply() }

    /** 旧版「全部模糊音」布尔值是否已迁移成八对规则；迁移只做一次。 */
    var fuzzyPairsMigrated: Boolean
        get() = prefs.getBoolean("fuzzy_pairs_migrated", false)
        set(value) { prefs.edit().putBoolean("fuzzy_pairs_migrated", value).apply() }
    var candidateBold: Boolean
        get() = prefs.getBoolean("candidate_bold", false)
        set(value) { prefs.edit().putBoolean("candidate_bold", value).apply() }
    var candidateSize: Int
        get() = prefs.getInt("candidate_size", 0)
        set(value) { prefs.edit().putInt("candidate_size", value.coerceIn(0, 40)).apply() }
    var candidateEmoji: Boolean
        get() = prefs.getBoolean("candidate_emoji", true)
        set(value) { prefs.edit().putBoolean("candidate_emoji", value).apply() }
    /**
     * 「键盘布局」：26 键全键盘（`qwerty`）或九宫格（`t9`）。
     *
     * 设置页写它之后，服务通过 [KEY_LAYOUT] 的存储变更监听让在屏键盘立即换板面
     * （见 `TrimeInputMethodService.onSmartInputPreferenceChanged`），不需要用户再切一次
     * 123/符 或重启输入法。
     */
    var layout: String
        get() = prefs.getString(KEY_LAYOUT, "qwerty") ?: "qwerty"
        set(value) { prefs.edit().putString(KEY_LAYOUT, value).apply() }
    var correction: Boolean
        get() = prefs.getBoolean("correction", true)
        set(value) { prefs.edit().putBoolean("correction", value).apply() }

    /**
     * 中英文混输：中文组合时候选条是否保留纯英文/混输候选。
     *
     * **默认开启**，与输入页那一行原来的静态说明「自动识别」一致：开着交给显示策略
     * （[com.liyu.ime.candidates.CandidatePolicy]）自己判，关掉则由
     * [com.liyu.ime.candidates.CandidateVisibility] 在收集候选时统一丢掉
     * `CandidateSourceClassifier.ENGLISH`（纯 ASCII 且含字母）的行。
     * 只作用于显示列表，引擎下标与分页语义不变。
     */
    var mixedInput: Boolean
        get() = prefs.getBoolean("mixed_input", true)
        set(value) { prefs.edit().putBoolean("mixed_input", value).apply() }

    /**
     * 成对符号：输入左括号/引号自动补右括号，⌫ 成对删除。
     *
     * **默认开启**，与改造前的固定行为一致。关闭后只叠加在「成对插入 / 成对删除」这
     * 两条路径上（见 `KeyboardWindow.allowPairPunctuation`），其余上屏与按键行为不变。
     */
    var pairPunctuation: Boolean
        get() = prefs.getBoolean("pair_punctuation", true)
        set(value) { prefs.edit().putBoolean("pair_punctuation", value).apply() }

    var experimentalRanker: Boolean
        get() = prefs.getBoolean("experimental_ranker", true)
        set(value) { prefs.edit().putBoolean("experimental_ranker", value).apply() }
    var contextCorrection: Boolean
        get() = prefs.getBoolean("context_correction", true)
        set(value) { prefs.edit().putBoolean("context_correction", value).apply() }
    /**
     * 整句重排：字符三元模型把纠错通道产出的整句提到可见位置。
     *
     * **默认关闭（2026-12-10 起）。** 这个开关此前只存在于 schema（`reset: 0`），
     * `apply()` 从未 set 过它，所以真机上它一直是关的——纠错通道明明生成了正确整句
     * （`wozhendexuanggaosinowoxuhuanni` 实测在 32 条候选的第 10 位），却停在第一页
     * 之外。2026-12-03 接上推送时顺手把默认改成 `true`，代价是 `liyu_char_grammar`
     * 会把纠错整句**固定插到第 2 位**（`char_grammar_filter.cc` 的行 2 槽），于是
     * 「读错的整句」开始挤掉真正常用的短候选——2026-12-10 的候选审计把它列为
     * 「纠错被提到前面」的代码级主犯。
     *
     * 现在恢复默认关：`SmartLanguageOptions.apply()` 仍然按这个值推送
     * `char_grammar_rerank`，所以**显式打开过的用户继续按 `true` 走**，只是没动过
     * 这个开关的人拿到关的出厂状态。原生过滤器在选项关时原地返回菜单
     * （`if (!context->get_option("char_grammar_rerank") …) return translation;`），
     * 行 1 不抬、行 2 不插。
     */
    var charGrammarRerank: Boolean
        get() = prefs.getBoolean("char_grammar_rerank", false)
        set(value) { prefs.edit().putBoolean("char_grammar_rerank", value).apply() }
    /**
     * 邻键二次裁定：触点落在原键与邻键的共享边界上时，直接发出邻键的字母。
     *
     * **默认关闭，Debug 也关闭。** 真机 31 回合里只有 5 次真正算出过 alternate，
     * 逐条对成文后 3 次用户按的其实是原键（`怎么能知道` 的 e、`丁香花` 的 a、
     * `你说是不是` 的 n），另 2 次（`bizhe` 的 b→n、`nikibulihai` 的 k）本就被引擎的
     * 整句模型修好了（`CORRECTION_EVIDENCE`：输入 `nikibulihai` 时 `你厉不厉害` 已排第 1，
     * 该轮 outcome 是 `commit_top1`）。也就是说几何边界上的一次点击在原键/邻键之间
     * 接近抛硬币，收益无法证明、风险真实存在，所以只保留观测：
     * `TypingBlackBox` 仍会记录 `sub:true`（候选命中），据此统计误伤率，
     * 将来有数据再决定是否默认打开。
     */
    var neighborCommitEnabled: Boolean
        get() = prefs.getBoolean("neighbor_commit", false)
        set(value) { prefs.edit().putBoolean("neighbor_commit", value).apply() }
    /**
     * 触摸证据：把「这一键可能按偏了」按修复点的百分之一（1..100）喂给引擎，
     * 只用来在同代价的修复串之间调次序，不占查询额度、不进代价预算。
     *
     * **默认关闭**，与 `neighborCommitEnabled` 同一档态度：几何边界上的一次点击在
     * 原键/邻键之间接近抛硬币，离线复算的召回是 2/5，误证对干净串第 1 条修复行的
     * 损伤上限 25.69%。发射阈值卡在「手指跨过键边界」（`favor ≥ 0`）把旧数据里
     * 0.47–0.48 键宽的 3 次误报挡在外面，但真机上还没有第二轮触点数据来复核，所以
     * 先只把通道接通、开着可验，默认不出门。
     */
    var strictRepairTouch: Boolean
        get() = prefs.getBoolean("strict_repair_touch", false)
        set(value) { prefs.edit().putBoolean("strict_repair_touch", value).apply() }
    var flickDirection: FlickDirection
        get() = FlickDirection.fromId(prefs.getString("flick_direction", "down"))
        set(value) { prefs.edit().putString("flick_direction", value.id).apply() }
    fun allowsFlick(up: Boolean): Boolean = flickDirection.allows(up)

    /**
     * 拨动方向选「关闭」时，⌫ 的拨动是否照常可用（官方「按键 → 拨动输入 → 退格键」开关）。
     *
     * 打开后字母不拨、⌫ 继续按清空/恢复的语义工作；方向选上拨或下拨时这个开关不参与判定。
     * **默认关闭**，与官方一致：不选这个开关就等于整套拨动都关掉。
     */
    var flickBackspaceOnly: Boolean
        get() = prefs.getBoolean("flick_backspace_only", false)
        set(value) { prefs.edit().putBoolean("flick_backspace_only", value).apply() }

    /**
     * 全键盘 123 打开的数字页形态（历史偏好，只保留读取兼容）。
     *
     * 形态已经定死是九宫格数字面板（[NumberPageLayout.DEFAULT_STYLE]），设置里的「全键盘 123」
     * 切换项已删除：这里**恒返回九宫格面板**，旧的 `row` 值读过即忽略，不会再让用户看到
     * 横排页。写入口保留给「恢复默认」这类历史路径，写进去的值不再影响运行时。
     */
    var numberPageStyle: String
        get() = NumberPageLayout.DEFAULT_STYLE
        set(value) {
            prefs.edit()
                .putString(
                    KEY_NUMBER_PAGE_STYLE,
                    if (value == NumberPageLayout.STYLE_T9) NumberPageLayout.STYLE_T9 else NumberPageLayout.STYLE_ROW,
                )
                .apply()
        }

    /**
     * 九宫格键盘自己的数字页里 0 的位置。
     *
     * 默认 [NumberPageLayout.ZERO_BOTTOM]：全键盘 123 新面板固定 `. 0 ⌫`，`0` 就在末行
     * 中间；这一项只影响九宫格键盘自己那张数字页（`T9Window` 把右栏的 0 与底排第一格
     * 对调），对全键盘的两种数字页没有第二种摆法。
     */
    var numberPageZero: String
        get() = prefs.getString("number_page_zero", NumberPageLayout.ZERO_BOTTOM)
            ?.takeIf { it == NumberPageLayout.ZERO_RIGHT || it == NumberPageLayout.ZERO_BOTTOM }
            ?: NumberPageLayout.ZERO_BOTTOM
        set(value) { prefs.edit().putString("number_page_zero", if (value == NumberPageLayout.ZERO_BOTTOM) NumberPageLayout.ZERO_BOTTOM else NumberPageLayout.ZERO_RIGHT).apply() }

    /**
     * 长按回车换行：开启后按住回车输入换行，点按仍然执行编辑器动作（发送/搜索）。
     * 官方 1.5 起默认打开，全键盘与九宫格共用一个开关。
     */
    var holdReturnLineBreak: Boolean
        get() = prefs.getBoolean("hold_return_line_break", true)
        set(value) { prefs.edit().putBoolean("hold_return_line_break", value).apply() }

    /**
     * 横屏悬浮面板的不透明度百分比，30–100，默认 80。
     *
     * 键盘侧渲染与设置页滑杆共用这一处：写入取整并夹到 [FLOATING_ALPHA_RANGE]，读取时
     * 历史缺失值回落到 [DEFAULT_FLOATING_ALPHA]，旧版本写入的越界值同样夹回来。
     */
    var floatingPanelAlpha: Int
        get() = prefs.getInt("floating_panel_alpha", DEFAULT_FLOATING_ALPHA)
            .coerceIn(FLOATING_ALPHA_RANGE.first, FLOATING_ALPHA_RANGE.last)
        set(value) {
            prefs.edit()
                .putInt("floating_panel_alpha", value.coerceIn(FLOATING_ALPHA_RANGE.first, FLOATING_ALPHA_RANGE.last))
                .apply()
        }

    /**
     * 退格手势总开关：长按后的距离加速、同手势右滑恢复、拨动清空/恢复全部挂在它下面。
     *
     * **默认开启。** 关掉之后 ⌫ 回到改造前的样子：点按删一个字符、长按按固定节拍连删、
     * 拨动仍然空转，一个行为都不会被替换成别的。
     */
    var backspaceGesture: Boolean
        get() = prefs.getBoolean("backspace_gesture", true)
        set(value) { prefs.edit().putBoolean("backspace_gesture", value).apply() }

    /**
     * 长按 ⌫ 后向左滑得越远删得越快，滑回起点立刻回到慢速。
     *
     * **默认开启。** 只有真实水平位移才加速，不滑动的长按手感与改造前完全一致，
     * 所以打开它不会改变「按住不动连续删」这件事；关掉则退回固定节拍的传统连删。
     */
    var backspaceSwipeAccel: Boolean
        get() = prefs.getBoolean("backspace_swipe_accel", true)
        set(value) { prefs.edit().putBoolean("backspace_swipe_accel", value).apply() }

    /**
     * 距离加速的灵敏度，百分比：100 表示滑满 96 dp 达到最快速，[BACKSPACE_SWIPE_SPEED_RANGE]
     * 内可调。数值越大越容易加速（需要的距离越短），越小越保守。
     */
    var backspaceSwipeSpeed: Int
        get() = prefs.getInt("backspace_swipe_speed", DEFAULT_BACKSPACE_SWIPE_SPEED)
        set(value) { prefs.edit().putInt("backspace_swipe_speed", value.coerceIn(BACKSPACE_SWIPE_SPEED_RANGE)).apply() }

    /**
     * ⌫ 同一手势内右滑，把本次手势删掉的内容原样补回来。
     *
     * **默认开启。** 只回填本手势自己删的字（手势结束就清空），组合态下不动作，
     * 敏感输入下不记账，因此不会把别的应用/别的输入法写入的文本还回去。
     */
    var backspaceGestureUndo: Boolean
        get() = prefs.getBoolean("backspace_gesture_undo", true)
        set(value) { prefs.edit().putBoolean("backspace_gesture_undo", value).apply() }

    /**
     * ⌫ 的拨动：沿当前拨动方向（默认下拨）清空本输入法本次连续上屏的文本，反方向原样恢复。
     *
     * **默认开启。** 只在 26 键的 smart 键盘上、且方向键没有自定义绑定为短语/指令时接管；
     * 清空范围仅限这台输入法在同一个编辑器里连续上屏的内容，回读校验不通过就不动。
     * 关掉之后下拨维持原样空转，不会改成别的行为。
     */
    var backspaceFlickClear: Boolean
        get() = prefs.getBoolean("backspace_flick_clear", true)
        set(value) { prefs.edit().putBoolean("backspace_flick_clear", value).apply() }

    /**
     * 快速打字追踪：打开 `FASTTYPE` 日志与触控顺序计数。
     * 之前是编译期常量，现场复现打字问题必须重装一次包，所以历次「打字快就乱序」
     * 的报告都没有时序证据。开关持久化在偏好里，进程重启后由输入法服务重新应用。
     * Debug 构建下默认自动打开，Release 构建下默认关闭。
     */
    var fastTypeTrace: Boolean
        get() = prefs.getBoolean("fast_type_trace", com.liyu.ime.BuildConfig.DEBUG)
        set(value) { prefs.edit().putBoolean("fast_type_trace", value).apply() }

    /** 全链路打字黑匣子（50 轮内存环形录制：前端触控→后端耗时→候选来源→上屏决策）。Debug 默认开启。 */
    var blackBoxEnabled: Boolean
        get() = prefs.getBoolean("diag_black_box", com.liyu.ime.BuildConfig.DEBUG)
        set(value) { prefs.edit().putBoolean("diag_black_box", value).apply() }

    /** 异常与退格重写自动抓拍落盘（顺序违例、丢字母、>35ms 慢响应、退格重写、深选候选）。Debug 默认开启。 */
    var autoSnapshotEnabled: Boolean
        get() = prefs.getBoolean("diag_auto_snapshot", com.liyu.ime.BuildConfig.DEBUG)
        set(value) { prefs.edit().putBoolean("diag_auto_snapshot", value).apply() }

    /** 候选栏显示候选来源角标（[精确]/[纠错]/[补字母]/[模糊]/[拼组]/[词库]）。Debug 默认开启。 */
    var candidateSourceBadge: Boolean
        get() = prefs.getBoolean("diag_candidate_badge", com.liyu.ime.BuildConfig.DEBUG)
        set(value) { prefs.edit().putBoolean("diag_candidate_badge", value).apply() }

    /**
     * 键盘栏显示「🐛 记一笔」按钮，点击立即将最近 3 轮打字数据落盘。
     *
     * 默认**关闭**（V1.0.10）：它是调试口，却以一个彩色 emoji 混在顶栏一排单色线条图标里，
     * 横屏顶栏看着最明显。需要时在开发者选项里打开即可。
     */
    var quickReportButton: Boolean
        get() = prefs.getBoolean("diag_quick_report_btn", false)
        set(value) { prefs.edit().putBoolean("diag_quick_report_btn", value).apply() }

    /** Rime 底层纠错证据日志（`correction_diagnostics`，输出 `CORRECTION_EVIDENCE` JSON 到 logcat）。Debug 默认开启。 */
    var correctionDiagnostics: Boolean
        get() = prefs.getBoolean("diag_correction_evidence", com.liyu.ime.BuildConfig.DEBUG)
        set(value) { prefs.edit().putBoolean("diag_correction_evidence", value).apply() }

    /**
     * Letter-height setting in dp, including a nominal 53 dp action row.
     * Calibrated against the phone capture, with the same 11 dp gaps. Legacy explicit
     * heights keep their adjustment relative to the former 212 dp standard.
     * The live keyboard preserves the existing action/footer dimensions separately.
     */
    var referenceKeyboardHeight: Int
        get() = ReferenceQwertyGeometry.bodyHeight(
            if (prefs.contains("reference_qwerty_calibrated_body_height")) prefs.getInt("reference_qwerty_calibrated_body_height", 0) else null,
            if (prefs.contains("reference_qwerty_body_height")) prefs.getInt("reference_qwerty_body_height", 0) else null,
            if (prefs.contains("reference_keyboard_height")) legacyReferenceKeyboardHeight else null,
        )
        // 存的是「calibrated + ROW_GAP_DELTA」：getter 的 bodyHeight 会对 calibrated 值减掉
        // 行距差，写 212 必须原样读回 212，否则每保存一次就掉 12 dp。上下限同样上移 DELTA，
        // 让 144–320 全区间都写得进、读得回（只夹到 320 的话，滑到 309 以上会被吞掉 12）。
        set(value) { prefs.edit().putInt("reference_qwerty_calibrated_body_height", (value + ReferenceQwertyGeometry.ROW_GAP_DELTA).coerceIn(MIN_REFERENCE_KEYBOARD_HEIGHT + ReferenceQwertyGeometry.ROW_GAP_DELTA, MAX_REFERENCE_KEYBOARD_HEIGHT + ReferenceQwertyGeometry.ROW_GAP_DELTA)).apply() }

    // Retain the old budget for action/footer dimensions and layouts that do not
    // use the calibrated rows. Reading it never rewrites user preferences.
    val legacyReferenceKeyboardHeight: Int
        get() = prefs.getInt("reference_keyboard_height", defaultReferenceKeyboardHeight()).coerceIn(144, 320)

    /**
     * Roughly a quarter of the usable height, clamped to the range the layout stays
     * legible in. Uses the smaller of the two screen axes so landscape and portrait
     * both resolve sensibly, and falls back to the old constant when metrics are
     * unavailable (as they are in some unit-test contexts).
     */
    private fun defaultReferenceKeyboardHeight(): Int {
        val metrics = context.resources.displayMetrics
        val shortestSideDp = (minOf(metrics.widthPixels, metrics.heightPixels) / metrics.density).toInt()
        val screenHeightDp = (metrics.heightPixels / metrics.density).toInt()
        if (shortestSideDp <= 0 || screenHeightDp <= 0) return LEGACY_REFERENCE_KEYBOARD_HEIGHT
        val byHeight = (screenHeightDp * KEYBOARD_SCREEN_FRACTION).toInt()
        val byWidth = (shortestSideDp * KEYBOARD_WIDTH_FRACTION).toInt()
        return minOf(byHeight, byWidth).coerceIn(MIN_REFERENCE_KEYBOARD_HEIGHT, MAX_REFERENCE_KEYBOARD_HEIGHT)
    }
    fun binding(key: String, up: Boolean): String? = prefs.getString("key_${key.lowercase()}_${if (up) "up" else "down"}", null)
    fun setBinding(key: String, up: Boolean, value: String?) {
        val name = "key_${key.lowercase()}_${if (up) "up" else "down"}"
        prefs.edit().apply { if (value == null) remove(name) else putString(name, value.take(256)) }.apply()
    }
    fun resetBindings(up: Boolean) {
        val suffix = if (up) "_up" else "_down"
        prefs.edit().apply {
            prefs.all.keys.filter { it.startsWith("key_") && it.endsWith(suffix) }.forEach { remove(it) }
        }.apply()
    }
    companion object {
        /** 智能输入偏好所在的 SharedPreferences 文件；服务用它监听「键盘布局」变更。 */
        const val STORE = "smart_input"

        /** 「键盘布局」键：`qwerty` / `t9`。 */
        const val KEY_LAYOUT = "layout"

        /** 全键盘 123 数字页形态的存储键。 */
        const val KEY_NUMBER_PAGE_STYLE = "number_page_style"

        /** Used only when display metrics are unavailable; matches the historical default. */
        const val LEGACY_REFERENCE_KEYBOARD_HEIGHT = 212
        const val MIN_REFERENCE_KEYBOARD_HEIGHT = 144
        const val MAX_REFERENCE_KEYBOARD_HEIGHT = 320
        /** Share of the screen height the keyboard body may take. */
        private const val KEYBOARD_SCREEN_FRACTION = 0.255f
        /** Share of the short screen side, which keeps rows tappable on narrow screens. */
        private const val KEYBOARD_WIDTH_FRACTION = 0.66f

        val ACTIONS = listOf("settings", "time", "traditional", "symbols", "calculator", "clipboard", "quotes")

        val LABELS = mapOf("settings" to "设置", "time" to "时间", "traditional" to "简繁", "symbols" to "符号", "calculator" to "计算", "clipboard" to "剪贴板", "quotes" to "引用经文")

        /** 退格距离加速的灵敏度百分比范围：100 表示滑满 96 dp 达到最快速。 */
        val BACKSPACE_SWIPE_SPEED_RANGE = 50..200

        /** 退格距离加速的默认灵敏度（与改造前的手感对齐）。 */
        const val DEFAULT_BACKSPACE_SWIPE_SPEED = 100

        /** 设置页给用户的三个灵敏度档位：保守 / 标准 / 灵敏。 */
        val BACKSPACE_SWIPE_SPEED_PRESETS = listOf(50, 100, 200)

        /** 横屏悬浮面板不透明度的可调区间（百分比）。低于 30 会看不清底下的应用内容。 */
        val FLOATING_ALPHA_RANGE = 30..100

        /** 悬浮面板默认不透明度：官方参考默认 80，既浮起来又不糊。 */
        const val DEFAULT_FLOATING_ALPHA = 80


        /**
         * Unified candidate text size tiers, shared by every writer and reader of
         * smart_input.candidate_size. Index 0/1/2 map to 小/标准/大.
         * 0 itself means "follow the theme" and is never in this array.
         */
        val CANDIDATE_SIZE_TIERS = intArrayOf(16, 20, 24)

        /**
         * Snap a stored size to the unified tier so legacy values written by the
         * removed 28/32 sp buttons (and any out-of-range entry) still resolve to a
         * real tier instead of drifting from the 小/标准/大 segments. 0 (follow the
         * theme) passes through unchanged.
         */
        fun snapCandidateSize(value: Int): Int =
            if (value <= 0) 0 else CANDIDATE_SIZE_TIERS.firstOrNull { value <= it } ?: CANDIDATE_SIZE_TIERS.last()
    }
}
