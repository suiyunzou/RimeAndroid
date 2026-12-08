// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.osfans.trime.core.CompositionProto
import com.osfans.trime.core.StatusProto
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.broadcast.EnterKeyDisplayDelegate
import com.liyu.ime.broadcast.InputBroadcastReceiver
import com.liyu.ime.composition.PreeditDelegate
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.ime.keyboard.CommonKeyboardActionListener
import com.liyu.ime.keyboard.InputFeedbackManager
import com.liyu.ime.keyboard.BackspaceRepeat
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ime.keyboard.LandscapeShapeState
import com.liyu.ime.window.BoardWindow
import com.liyu.util.isLandscape
import com.liyu.ime.window.BoardWindowManager
import org.kodein.di.DI
import org.kodein.di.instance
import splitties.dimensions.dp

/** Nine-key spelling uses the full keyboard's Rime session, editor queue and candidate strip. */
class T9Window(di: DI) : BoardWindow.NoBarBoardWindow(di), InputBroadcastReceiver {
    override val keepsKeyboardFooter = true
    private val service: TrimeInputMethodService by instance()
    private val manager: BoardWindowManager by instance()
    private val scope: ThemeScope by instance()
    private val common: CommonKeyboardActionListener by instance()
    private val enterDisplay: EnterKeyDisplayDelegate by instance()
    private val keyboardWindow: KeyboardWindow by instance()
    /** 拼音行：拖动改拼靠它的文字布局把手指位置换算成音节序号。 */
    private val preedit: PreeditDelegate by instance()
    private val prefs by lazy { SmartInputPrefs(context) }
    private val layoutPrefs by lazy { T9LayoutPrefs(context) }
    private val displayPrefs by lazy { ReferenceDisplayPrefs(context) }
    private var config = T9LayoutConfig()
    private val state = T9InputState()
    private var numeric = false
    private var attached = false
    private var lastLetterAt = Long.MIN_VALUE / 2
    private var activePress: KeyView? = null
    private val keys = mutableListOf<KeyView>()
    private var visibleChoices = emptyList<T9PinyinEngine.Choice>()
    private var lockedLabel = ""
    private var renderRevision = 0
    private var refreshQueued = false
    private var renderedPreedit = ""
    /** 已确定音节的快照（编辑器队列产出的，界面只读）。 */
    private var syllables: List<T9Syllable> = emptyList()
    /** 改拼模式：>=0 表示左栏正在给这个音节列同码拼法。 */
    private var retargetIndex = -1
    /** 按下空格那一瞬的音节快照：拖动过程中不改目标集合，避免边拖边变。 */
    private var dragSyllables: List<T9Syllable> = emptyList()
    /** 拼音行整行的字母数，用来把手指位置换算成音节序号。 */
    private var dragLineLetters = 0
    /** 按住空格的落点（屏幕 x）：左右拖时按它判断是否已经拖开。 */
    private var dragAnchorX = 0f
    private var enterLabel = "↵"
    private fun dp(value: Int) = context.dp(value)
    /** 本次布局的整体缩放（1 = 按配置高度铺满）；左侧符号列与底排跟着一起缩。 */
    private var contentScale = 1f
    private fun scaledDp(value: Int) = (dp(value) * contentScale).toInt().coerceAtLeast(1)
    private val body by lazy { LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(3), 0, dp(3), dp(1)) } }
    private val wheel by lazy { RadialMenuView(context) }
    private val root by lazy { FrameLayout(context).apply {
        addView(body, FrameLayout.LayoutParams(-1, -1))
        addView(wheel, FrameLayout.LayoutParams(-1, -1))
    } }
    private lateinit var side: LinearLayout
    private fun color(name: String): Int = runCatching { scope.color(name) }.getOrElse { scope.colors.keyTextColor }

    /** 把一段文字缩到给定宽度内：只缩小不放大，长标签（返回拼音/重输）不再溢出键外。 */
    private fun fitText(paint: Paint, text: String, maxWidth: Float) {
        if (text.isEmpty() || maxWidth <= 0f) return
        val size = paint.textSize
        val measured = paint.measureText(text)
        if (measured > maxWidth) paint.textSize = size * maxWidth / measured
    }

    private inner class KeyView(
        var label: String,
        val actionId: String,
        val hint: String = "",
        val function: Boolean = false,
        val digit: Char? = null,
        val tap: () -> Unit,
        val hold: (() -> Unit)? = null,
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var gesture = KeyFlickGesture(resources.displayMetrics.density)
        private var settled = false
        private var held = false
        private var movingWheel = false
        /** 按住空格拖动、正在挑改拼音节。 */
        private var dragging = false
        private var lastX = 0f
        private var lastY = 0f
        private var rootX = 0f
        private var rootY = 0f
        private var repeatStart = 0L
        private val repeatDelete = object : Runnable {
            override fun run() {
                if (!isPressed || !attached || actionId != "backspace") return
                held = true
                backspace()
                val interval = com.liyu.data.prefs.AppPrefs.defaultInstance().keyboard.repeatInterval.getValue()
                postDelayed(this, BackspaceRepeat.intervalMillis(interval, android.os.SystemClock.uptimeMillis() - repeatStart))
            }
        }
        private val longPress = Runnable {
            if (!isPressed || settled || !gesture.longPressPending || !attached) return@Runnable
            if (actionId == "space" && !numeric && service.isRimeComposing) {
                // 组合态按住空格不弹轮盘：进改拼，左栏只列选中音节的同码拼法。
                held = true; dragging = true; isPressed = false
                beginRetargetDrag(rootX)
            } else if (actionId == "space" && !numeric) {
                held = true; movingWheel = true; isPressed = false
                wheel.configureAppearance(prefs.wheelIconVisibility, prefs.wheelFocusStyle, prefs.wheelCursorPlacement, prefs.wheelMotionStyle)
                wheel.dimmedBottom = root.height.toFloat()
                wheel.traditionalLabel = SpaceKeyLabel.script()
                val keyLocation = IntArray(2); val rootLocation = IntArray(2)
                getLocationOnScreen(keyLocation); root.getLocationOnScreen(rootLocation)
                val centered = prefs.wheelOriginPlacement == "space_center"
                val visualX = if (centered) keyLocation[0] - rootLocation[0] + width / 2f else rootX
                val visualY = if (centered) keyLocation[1] - rootLocation[1] + height / 2f else rootY
                wheel.begin(visualX, visualY, prefs.wheelSlots, prefs.wheelStyle, prefs.originGlow, prefs.followFinger,
                    gestureOriginX = rootX, gestureOriginY = rootY)
            } else if (actionId == "backspace") {
                repeatStart = android.os.SystemClock.uptimeMillis()
                repeatDelete.run()
            }
            else if (hold != null) { held = true; hold.invoke() }
        }
        init {
            isClickable = true; isFocusable = true
            contentDescription = when (actionId) {
                "space" -> "空格"
                "syllable" -> "锁定拼音 " + label
                else -> T9LayoutConfig.title(actionId).takeIf { it != actionId } ?: label
            }
            setOnClickListener { tap() }
        }
        private fun feedbackCode() = if (actionId == "backspace") KeyEvent.KEYCODE_DEL else if (actionId == "space") KeyEvent.KEYCODE_SPACE else 0
        fun settleBeforeNextKey() {
            if (!settled && !held && digit != null && gesture.finishOverlappingTap(lastX, lastY) == KeyFlickGesture.Action.TAP) {
                settled = true; performClick(); removeCallbacks(longPress)
            }
        }
        fun cancelPress() {
            gesture.cancel(); removeCallbacks(longPress); removeCallbacks(repeatDelete)
            isPressed = false; settled = true; movingWheel = false; dragging = false; invalidate()
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val location = IntArray(2); root.getLocationOnScreen(location)
            val xInRoot = event.rawX - location[0]; val yInRoot = event.rawY - location[1]
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePress?.takeIf { it !== this }?.settleBeforeNextKey(); activePress = this
                    settled = false; held = false; movingWheel = false; dragging = false
                    lastX = event.x; lastY = event.y; rootX = xInRoot; rootY = yInRoot
                    // Reaching the next row during rapid typing must not accidentally output a digit.
                    val threshold = if (digit != null && !numeric && event.eventTime - lastLetterAt < 350) 40f else 20f
                    gesture = KeyFlickGesture(resources.displayMetrics.density * threshold / KeyFlickGesture.FLICK_DISTANCE_DP)
                    gesture.down(event.x, event.y, event.eventTime, allowLongPress = true)
                    isPressed = true; invalidate()
                    InputFeedbackManager.keyPressVibrate(this, keyCode = feedbackCode())
                    InputFeedbackManager.keyPressSound(feedbackCode())
                    postDelayed(longPress, 450)
                }
                MotionEvent.ACTION_MOVE -> {
                    lastX = event.x; lastY = event.y
                    if (movingWheel) wheel.update(xInRoot, yInRoot)
                    else if (dragging) updateRetargetDrag(event.rawX, event.rawY)
                    else if (!settled && !held) {
                        gesture.move(event.x, event.y, event.eventTime)
                        if (!gesture.longPressPending) removeCallbacks(longPress)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPress); removeCallbacks(repeatDelete)
                    isPressed = false; invalidate()
                    if (dragging) {
                        dragging = false
                        finishRetargetDrag()
                    } else if (movingWheel) {
                        val action = wheel.release(xInRoot, yInRoot)
                        if (action != null) common.listener.onSmartAction(action) else toggleLanguage()
                    } else if (!settled && !held) {
                        when (val action = gesture.up(event.x, event.y, event.eventTime)) {
                            KeyFlickGesture.Action.TAP -> performClick()
                            KeyFlickGesture.Action.FLICK_UP, KeyFlickGesture.Action.FLICK_DOWN,
                            KeyFlickGesture.Action.LOCK_FLICK_UP, KeyFlickGesture.Action.LOCK_FLICK_DOWN -> {
                                val up = action == KeyFlickGesture.Action.FLICK_UP || action == KeyFlickGesture.Action.LOCK_FLICK_UP
                                if (prefs.allowsFlick(up)) flickAction(actionId, digit, up, label) else performClick()
                            }
                            else -> Unit
                        }
                    }
                    if (activePress === this) activePress = null
                    InputFeedbackManager.keyReleaseFeedback(this, feedbackCode())
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> { cancelPress(); wheel.cancel() }
            }
            return true
        }
        override fun onDraw(canvas: Canvas) {
            val inset = dp(3).toFloat()
            val accent = actionId == "enter"
            paint.color = when {
                isPressed -> color("hilited_key_back_color")
                function -> color("off_key_back_color")
                else -> color("key_back_color")
            }
            canvas.drawRoundRect(RectF(inset, inset, width - inset, height - inset), dp(7).toFloat(), dp(7).toFloat(), paint)
            paint.color = if (function) color("off_key_text_color") else color("key_text_color")
            paint.typeface = if (displayPrefs.keyBold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            paint.textAlign = Paint.Align.CENTER
            // 横屏九宫格键面字号：消费 LandscapeShapeState.t9TextScale（横屏 + 九宫格在屏 = 0.75，
            // 竖屏恒 1）。根因：InputView 早为「横屏九宫格」算好了这个收敛系数，但只有 26 键
            // KeyView 读了它；本窗自绘键面一直固定 22sp，悬浮面板收窄到 ~55dp 键帽后
            // 「ABC/DEF」与右上角标、「0」与「123」在同一格内相叠（复算交叠 14–20px，
            // 竖屏 70dp 键帽与普通横屏 170dp 键帽都不交叠，故只有悬浮可见）。
            val textScale = LandscapeShapeState.t9TextScale
            paint.textSize = KEY_LABEL_SP * textScale * resources.displayMetrics.scaledDensity * displayPrefs.keyTextSize / BASE_TEXT_SP
            // 角标固定右上角（7dp 内缩）：先按角标字号量出它的墨宽，主标签的 fitText 上限把
            // 这段让出来，两者永不交叉。竖屏/普通横屏键帽宽，让位上限不触发（字号不变）；
            // 只有悬浮这类窄键帽才真正生效。
            val badgeInk = if (hint.isNotEmpty()) {
                val labelSize = paint.textSize
                paint.textSize = KEY_HINT_SP * textScale * resources.displayMetrics.scaledDensity
                paint.measureText(hint).also { paint.textSize = labelSize }
            } else 0f
            val text = if (actionId == "space" && !numeric) "" else if (accent && paint.measureText(label) > width - dp(10)) "↵" else label
            fitText(paint, text, width - dp(8f) - if (badgeInk > 0f) badgeInk + dp(4f) else 0f)
            when {
                actionId == "emoji" -> ReferenceEmojiIcon.draw(canvas, width / 2f, height / 2f, minOf(dp(23f), width * .6f, height * .66f), paint.color)
                actionId == "enter" && text in setOf("↵", "⏎", "⤶") -> ReferenceReturnIcon.draw(canvas, width / 2f, height / 2f, minOf(dp(29f), width * .7f, height * .76f), paint.color)
                else -> canvas.drawText(text, width / 2f, height / 2f - (paint.ascent() + paint.descent()) / 2, paint)
            }
            if (actionId == "space" && !numeric) {
                // 空格右侧的「简/繁/EN」：与功能字同一档，不再是第四种字号。
                paint.textSize = KEY_FUNCTION_SP * resources.displayMetrics.scaledDensity
                paint.textAlign = Paint.Align.RIGHT
                canvas.drawText(SpaceKeyLabel.of(false), width - dp(12f), height - dp(8f), paint)
            }
            if (hint.isNotEmpty()) {
                // 角标固定右上角内边距，不压键面中心；字号与主标签同一系数（横屏 0.75）。
                paint.color = color("key_symbol_color")
                paint.textSize = KEY_HINT_SP * textScale * resources.displayMetrics.scaledDensity
                paint.textAlign = Paint.Align.RIGHT
                paint.typeface = Typeface.DEFAULT
                canvas.drawText(hint, width - HINT_INSET_DP * resources.displayMetrics.density,
                    HINT_TOP_DP * resources.displayMetrics.density, paint)
            }
        }
    }

    private fun key(label: String, id: String, hint: String = "", function: Boolean = false, digit: Char? = null,
        hold: (() -> Unit)? = null, action: () -> Unit): KeyView =
        KeyView(label, id, hint, function, digit, action, hold).also { keys.add(it) }

    private fun functionKey(action: String): KeyView = key(
        if (action == "enter") enterLabel else T9LayoutConfig.label(action), action,
        // 「123」只是拼音页上「长按 0 进数字页」的提示，数字页里没有意义；
        // 「符」键以前还叠画一个 ☺ 角标，和键面文字挤在一起，已去掉。
        hint = if (action == "zero" && !numeric) "123" else "", function = true,
        hold = when (action) {
            "zero" -> { { showNumbers() } }
            "symbols" -> { { common.listener.onSmartAction("emoji") } }
            // 长按回车换行：点按仍然走编辑器动作。
            "enter" -> if (prefs.holdReturnLineBreak) {
                ({ common.listener.onSmartAction(CommonSmartActions.LINE_BREAK) })
            } else null
            else -> null
        },
    ) {
        when (action) {
            "backspace" -> backspace()
            "punctuation" -> commit(if (numeric) "." else "，")
            "zero" -> commit("0")
            "symbols", "emoji" -> common.listener.onSmartAction(action)
            "language" -> if (numeric) showPinyin() else toggleLanguage()
            "enter" -> common.listener.onKey(KeyEvent.KEYCODE_ENTER, 0)
            // 键库里新拖出来的三个功能。
            "retrans" -> retrans()
            "numbers" -> showNumbers()
            "kaomoji" -> common.listener.onSmartAction("emoji_variants")
        }
    }

    /** 重输：丢弃正在组合的拼音，已经上屏的文本不动。 */
    private fun retrans() {
        service.postEditorJob {
            clearComposition()
            state.clear()
        }
        visibleChoices = emptyList()
        lockedLabel = ""
        renderSide()
    }

    /**
     * 数字页里 0 的位置。
     *
     * 拼音页按布局配置原样显示；数字页选「0 在下面」时，把右栏的 0 与底排第一格对调，
     * 于是 0 落到下面、原底排键补到右栏。两处显示共用同一份功能顺序，点按行为不变。
     */
    private fun displayedFunctions(): List<String> {
        if (!numeric || prefs.numberPageZero != NumberPageLayout.ZERO_BOTTOM) return config.functions
        val zeroSlot = config.functions.indexOf("zero")
        if (zeroSlot !in 0..2) return config.functions
        val bottomSlot = T9LayoutConfig.BOTTOM_CELLS.first()
        val moved = config.functions.toMutableList()
        moved[zeroSlot] = config.functions.getOrElse(bottomSlot) { "" }
        moved[bottomSlot] = "zero"
        return moved
    }

    /**
     * 内容区的整体缩放比例（1 = 按配置高度铺满）。
     *
     * 面板高度取「自然高度」与「横屏 55% / 矮屏预算」的较小者。预算更小时，三行字母、
     * 底排和左侧符号列必须按**同一个比例**一起缩：底排若保持原高，字母行会被挤成一条缝
     * （用户看到的「布局折叠」）。缩放设下限，避免压到不可点。
     */
    private fun layoutScale(): Float {
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val widthDp = (manager.view.width.takeIf { it > 0 } ?: metrics.widthPixels) / density
        val natural = (config.keyHeight(widthDp) * 3 + config.actionHeight) * density
        if (natural <= 0f) return 1f
        val content = manager.view.layoutParams?.height?.minus(manager.footerHeight)?.toFloat()
        val available = if (content != null && content > 0f) {
            content
        } else {
            val budget = LandscapeShapeState.bodyBudgetPx
            if (budget <= 0) return 1f
            budget.toFloat()
        }
        return (available / natural).coerceIn(MIN_CONTENT_SCALE, 1f)
    }

    private fun build() {
        keys.forEach { it.cancelPress() }; keys.clear(); body.removeAllViews()
        retargetIndex = -1; dragSyllables = emptyList()
        val functions = displayedFunctions()
        val grid = LinearLayout(context)
        side = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val sideScroll = ScrollView(context).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; addView(side) }
        val letters = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val rail = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val labels = listOf("@/.", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")
        repeat(3) { row ->
            val line = LinearLayout(context)
            repeat(3) { col ->
                val number = row * 3 + col + 1
                line.addView(key(if (numeric) number.toString() else labels[number - 1], "digit:" + number,
                    if (numeric) "" else number.toString(), digit = ('0'.code + number).toChar(),
                    hold = if (number == 1 && !numeric) { { common.listener.onSmartAction("symbols") } } else null,
                ) {
                    if (numeric) commit(number.toString())
                    else if (number == 1) {
                        if (visibleChoices.isNotEmpty()) choose(visibleChoices.first()) else commit("@")
                    } else input(('0'.code + number).toChar())
                }, LinearLayout.LayoutParams(0, -1, 1f))
            }
            letters.addView(line, LinearLayout.LayoutParams(-1, 0, 1f))
            rail.addView(functionKey(functions[row]), LinearLayout.LayoutParams(-1, 0, 1f))
        }
        if (config.sideOnRight) {
            grid.addView(rail, LinearLayout.LayoutParams(0, -1, 1f)); grid.addView(letters, LinearLayout.LayoutParams(0, -1, 3f))
            grid.addView(sideScroll, LinearLayout.LayoutParams(0, -1, config.sideWeight))
        } else {
            grid.addView(sideScroll, LinearLayout.LayoutParams(0, -1, config.sideWeight)); grid.addView(letters, LinearLayout.LayoutParams(0, -1, 3f))
            grid.addView(rail, LinearLayout.LayoutParams(0, -1, 1f))
        }
        body.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        // 底排：每一格按**自己**的高度（`t9_bottom_heights` 逐格存储），底边对齐、向上长。
        // 行高只按最高那一格预留，否则拉高的键会被裁掉或盖住字母行；空格也因此不再跟着别的
        // 格子一起变高（以前它直接共用行高）。
        // 面板被预算压低时，底排与左侧符号列按同一比例缩小，不抢字母行的高度。
        contentScale = layoutScale()
        val scale = contentScale
        val actionHeight = (dp(config.actionHeight) * scale).toInt().coerceAtLeast(dp(MIN_ACTION_DP))
        val bottom = LinearLayout(context).apply { gravity = Gravity.BOTTOM }
        T9LayoutConfig.BOTTOM_CELLS.forEachIndexed { cell, index ->
            val view = if (index == -1) key(if (numeric) "返回拼音" else "", "space") {
                if (numeric) showPinyin() else common.listener.onKey(KeyEvent.KEYCODE_SPACE, 0)
            } else functionKey(functions[index])
            val height = (dp(config.bottomHeight(cell)) * scale).toInt().coerceIn(1, actionHeight)
            bottom.addView(view, LinearLayout.LayoutParams(0, height, if (index == -1) 3f else 1f))
        }
        body.addView(bottom, LinearLayout.LayoutParams(-1, actionHeight))
        renderSide(); refreshColors()
    }

    private fun renderSide() {
        if (!::side.isInitialized) return
        for (index in 0 until side.childCount) (side.getChildAt(index) as? KeyView)?.let { it.cancelPress(); keys.remove(it) }
        side.removeAllViews()
        val composing = !numeric && (visibleChoices.isNotEmpty() || lockedLabel.isNotEmpty() || syllables.isNotEmpty())
        val retarget = syllables.getOrNull(retargetIndex)
        if (composing && retarget != null) {
            // 改拼：只列这一个音节在同一数字码下的其它拼法（长度必然相同）。
            side.addView(key("改拼 ${retarget.spelling}", "retarget", function = true) { cancelRetarget() },
                LinearLayout.LayoutParams(-1, scaledDp(40)))
            T9PinyinEngine.candidates(retarget.digits)
                .filter { it != retarget.spelling }
                .take(6)
                .forEach { spelling ->
                    side.addView(
                        key(spelling, "retarget:${retarget.digits}", function = true) {
                            chooseRetarget(spelling)
                        },
                        LinearLayout.LayoutParams(-1, 0, 1f),
                    )
                }
            side.addView(key("取消", "retarget-cancel", function = true) { cancelRetarget() },
                LinearLayout.LayoutParams(-1, scaledDp(40)))
        } else if (composing) {
            if (lockedLabel.isNotEmpty()) side.addView(key("↶", "unlock", function = true) { edit(T9InputEdit.Unlock) }, LinearLayout.LayoutParams(-1, scaledDp(44)))
            visibleChoices.forEach { choice ->
                side.addView(key(choice.spelling, "syllable", function = true) { choose(choice) }, LinearLayout.LayoutParams(-1, scaledDp(44)))
            }
        } else {
            val symbols = if (numeric) listOf("+", "−", "×", "÷", "=", "%", "/", ":", "#", "*") else config.symbols
            symbols.forEach { symbol ->
                side.addView(key(symbol, "side:" + symbol, function = true) { commit(symbol) },
                    if (symbols.size <= 4) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(-1, scaledDp(44)))
            }
        }
        keys.firstOrNull { it.actionId == "digit:1" }?.let {
            it.label = if (numeric) "1" else if (composing) "分词" else "@/."; it.invalidate()
        }
    }

    private fun input(digit: Char) { lastLetterAt = SystemClock.uptimeMillis(); cancelRetarget(); edit(T9InputEdit.Append(digit)) }

    /**
     * 按住空格进改拼：先落在最后一节，左栏列它的同码拼法；接着左右拖动可以换音节。
     *
     * 组合态不弹轮盘（轮盘只在没有正在打的拼音时可用），所以这条手势与空格轮盘不冲突。
     */
    private fun beginRetargetDrag(anchorX: Float) {
        if (numeric) return
        dragSyllables = syllables
        if (dragSyllables.isEmpty()) return
        dragAnchorX = anchorX
        dragLineLetters = preedit.preeditLineLetterCount()
        selectRetarget(dragSyllables.lastIndex)
    }

    /**
     * 手指移动时换音节。
     *
     * 两条路径：手指到了拼音行上就按文字布局精确命中（光标就在手指下面）；手指还停在空格
     * 那一行左右拖时退回按拼音行横向比例换算，左端第一节、右端最后一节。位移不超过
     * [RETARGET_DRAG_SLOP_DP] 时不动——按住不动仍然是最后一节，不会被手指抖动带跑。
     */
    private fun updateRetargetDrag(screenX: Float, screenY: Float) {
        if (dragSyllables.isEmpty()) return
        val hit = preedit.preeditHitAt(screenX, screenY)
        val index = if (hit != null) {
            if (hit.lineLetters != dragLineLetters) dragLineLetters = hit.lineLetters
            T9SyllableLocator.syllableAtLineLetter(dragSyllables, hit.letterIndex, dragLineLetters)
        } else {
            val line = preedit.preeditLine() ?: return
            if (kotlin.math.abs(screenX - dragAnchorX) < dp(RETARGET_DRAG_SLOP_DP).toFloat()) return
            if (line.letterCount != dragLineLetters) dragLineLetters = line.letterCount
            T9SyllableLocator.syllableAtFraction(dragSyllables, (screenX - line.left) / line.width)
        }
        if (index < 0 || index == retargetIndex) return
        selectRetarget(index)
    }

    private fun finishRetargetDrag() {
        if (retargetIndex < 0) return
        // 拖动留下的预编辑光标放回末尾：之后点候选仍然按整串上屏。
        // 拼音行没显示时（有的主题不画预编辑）不动光标，免得把它挪到串首。
        if (dragLineLetters > 0) {
            val end = preedit.preeditByteCaretAtLetter(dragLineLetters)
            if (end >= 0) service.postEditorJob { movePreeditCursorPos(end) }
        }
        renderSide()
    }

    private fun selectRetarget(index: Int) {
        retargetIndex = index
        renderSide()
        if (dragLineLetters <= 0) return
        val byte = preedit.preeditByteCaretAtLetter(letterStartOf(index))
        if (byte >= 0) service.postEditorJob { movePreeditCursorPos(byte) }
    }

    /** 这一节第一个字母在整行里是第几个字母（前面可能有已上屏的长拼音前缀）。 */
    private fun letterStartOf(index: Int): Int {
        val covers = dragSyllables.sumOf { T9PinyinEngine.letterCount(it.spelling) }
        val base = (dragLineLetters - covers).coerceAtLeast(0)
        return base + dragSyllables.take(index).sumOf { T9PinyinEngine.letterCount(it.spelling) }
    }

    private fun cancelRetarget() {
        if (retargetIndex < 0) return
        retargetIndex = -1
        dragSyllables = emptyList()
        // 取消也要把光标放回末尾：否则之后点候选只上屏光标前面那一段。
        if (dragLineLetters > 0) {
            val end = preedit.preeditByteCaretAtLetter(dragLineLetters)
            if (end >= 0) service.postEditorJob { movePreeditCursorPos(end) }
        }
        renderSide()
    }

    /** 选一个同码拼法：只改这一节，输入长度与其它音节都不动。 */
    private fun chooseRetarget(spelling: String) {
        val index = retargetIndex
        retargetIndex = -1
        dragSyllables = emptyList()
        if (index < 0) return
        edit(T9InputEdit.Retarget(index, spelling))
    }
    private fun choose(choice: T9PinyinEngine.Choice) { cancelRetarget(); edit(T9InputEdit.Lock(choice)) }

    /** Reads, state transitions and native writes run in the existing editor-session queue. */
    private fun edit(action: T9InputEdit) {
        val revision = renderRevision
        service.postEditorJob {
            val result = editT9Input(state, action)
            root.post {
                if (attached && revision == renderRevision) { visibleChoices = result.choices; lockedLabel = result.lockedLabel; renderedPreedit = result.preedit; syllables = result.syllables; renderSide() }
            }
        }
    }

    /**
     * 退格。
     *
     * 数字页的数字是直接提交进编辑器的，`T9InputState` 里没有可撤的东西——以前这里一律
     * 走 [T9InputEdit.UndoRetarget]，数字页上「点了没反应」（长短按都一样）。现在：
     * 数字页走编辑器的 ⌫ 通道，拼音页先撤回改拼/编码，撤不动才会落到同一个通道。
     * 长按连删仍由 [KeyView.repeatDelete] 的节拍驱动，只是每次执行同一个退格。
     */
    private fun backspace() {
        if (numeric) {
            common.listener.onKey(KeyEvent.KEYCODE_DEL, 0)
            return
        }
        edit(T9InputEdit.UndoRetarget)
    }
    private fun commit(value: String) = common.listener.onSmartAction("text:" + value)
    private fun showNumbers() {
        service.postEditorJob { commitComposition(); state.clear() }
        numeric = true; visibleChoices = emptyList(); lockedLabel = ""; build()
    }
    private fun showPinyin() {
        numeric = false; visibleChoices = emptyList(); lockedLabel = ""; build()
    }
    private fun toggleLanguage() = common.listener.onSmartAction("toggle_language")

    private fun flickAction(id: String, digit: Char?, up: Boolean, label: String) {
        val custom = prefs.binding(T9LayoutConfig.bindingId(id), up)
        if (custom != null) { common.listener.onSmartAction(custom); return }
        when {
            digit != null -> commit(digit.toString())
            id == "zero" -> showNumbers()
            id == "symbols" -> common.listener.onSmartAction("emoji")
            // 「，。?!」键：上拨默认出 1（官方 iOS 九宫格的习惯），下拨仍是句号；
            // 数字页里这个键打标点，两个方向都保持远点。
            id == "punctuation" -> commit(
                when {
                    numeric -> ","
                    up -> "1"
                    else -> "。"
                },
            )
            id.startsWith("side:") -> commit(label)
            id == "backspace" && !service.isRimeComposing -> common.listener.onSmartAction("action:clear_all")
        }
    }

    override fun onCreateView(): View = root
    override fun onAttached() {
        attached = true; renderRevision++; config = layoutPrefs.config; enterLabel = enterDisplay.keyLabel
        val revision = renderRevision
        // 先定面板高度再铺行：build() 要按同一份高度算缩放，否则读到的是上一个面板的高度，
        // 三行字母会被固定高度的底排挤扁（用户看到的「布局折叠」）。
        manager.view.layoutParams = manager.view.layoutParams?.apply {
            height = layoutPrefs.boardHeight(
                manager.view.width,
                manager.footerHeight,
                LandscapeShapeState.bodyBudgetPx,
            )
        }
        build()
        service.postEditorJob {
            if (statusCached.schemaId == "wanxiang_flypy" && !selectSchema("wanxiang")) {
                root.post {
                    if (!attached || revision != renderRevision) return@post
                    Toast.makeText(context, "全拼方案尚未就绪，暂用全键盘", Toast.LENGTH_SHORT).show()
                    prefs.layout = "qwerty"; manager.attachWindow(KeyboardWindow)
                }
                return@postEditorJob
            }
            val snapshot = editT9Input(state, T9InputEdit.Refresh)
            root.post { if (attached && revision == renderRevision) { visibleChoices = snapshot.choices; lockedLabel = snapshot.lockedLabel; renderedPreedit = snapshot.preedit; syllables = snapshot.syllables; renderSide() } }
        }
    }
    override fun onDetached() {
        attached = false; renderRevision++; keys.forEach { it.cancelPress() }; wheel.cancel(); activePress = null
        // 主键盘已经不是九宫格了：标记归零，横屏形态按钮与「设置改布局立即生效」据此判断在屏板面。
        keyboardWindow.onT9BoardDetached()
    }
    override fun refreshColors() { root.background = scope.drawable("keyboard_back_color"); keys.forEach { it.invalidate() } }
    override fun onEnterKeyLabelUpdate(label: String) {
        enterLabel = label
        keys.filter { it.actionId == "enter" }.forEach { it.label = label; it.contentDescription = label; it.invalidate() }
    }

    /**
     * 设置里把布局改回 26 键后，九宫格不能继续赖在屏上。
     *
     * 输入框重启（restarting）同样会走到这里，所以不必等换编辑器；偏好改过之后，下一次
     * 唤起键盘/下一个输入事件就会回到主键盘。地球键不再改布局（见 `KeyView`），这里是兜底。
     */
    override fun onStartInput(info: android.view.inputmethod.EditorInfo) {
        if (SmartInputPrefs(context).layout == "t9") return
        root.post {
            if (attached && manager.isAttached(this)) manager.attachWindow(KeyboardWindow)
        }
    }
    override fun onInputStatusUpdate(value: StatusProto) {
        if (value.isAsciiMode) root.post { if (attached && manager.isAttached(this)) manager.attachWindow(KeyboardWindow) }
    }
    override fun onCompositionUpdate(data: CompositionProto) {
        if (!attached || numeric || refreshQueued || data.preedit.orEmpty() == renderedPreedit) return
        refreshQueued = true
        root.post {
            refreshQueued = false
            // Candidate selection also changes the side list. Refresh emits no Rime messages,
            // so this can follow any native composition update without a feedback loop.
            if (attached && !numeric) edit(T9InputEdit.Refresh)
        }
    }

    private companion object {
        /** 改拼拖动的最小横向位移（dp）：小于它算「按住不动」，仍然是最后一节。 */
        const val RETARGET_DRAG_SLOP_DP = 24

        /** 主标签字号（sp）：数字、字母、左侧符号列共用这一档。 */
        const val KEY_LABEL_SP = 22f

        /** 功能字（空格右侧的「简/繁/EN」）字号（sp）：只有这一档。 */
        const val KEY_FUNCTION_SP = 14f

        /** 角标（数字 1–9、长按提示「123」）字号（sp）：只有这一档。 */
        const val KEY_HINT_SP = 12f

        /** 主题 `key_text_size` 的 100% 基准（sp）。 */
        const val BASE_TEXT_SP = 24f

        /** 角标固定贴在右上角：右边距与基线（dp）。 */
        const val HINT_INSET_DP = 7f
        const val HINT_TOP_DP = 13f

        /** 内容整体缩放的下限，以及被预算压低时底排的最小高度（dp）。 */
        const val MIN_CONTENT_SCALE = 0.55f
        const val MIN_ACTION_DP = 32
    }
}
