// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.keyboard.BackspaceRepeat
import com.liyu.ime.keyboard.InputFeedbackManager
import kotlin.math.abs

/**
 * 26 键 123 打开的九宫格数字面板。
 *
 * 布局照抄微信输入法的数字面板（唯一依据是用户给的 1080×1018 截图）：
 * ```
 * ┌─────┬─────┬─────┬─────┬─────┐
 * │  @  │  1  │  2  │  3  │  ⌫  │
 * │  %  ├─────┼─────┼─────┼─────┤
 * │  -  │  4  │  5  │  6  │空格 │
 * │  +  ├─────┼─────┼─────┼─────┤
 * │     │  7  │  8  │  9  │ 😊  │
 * ├─────┼─────┼─────┼─────┼─────┤
 * │  ←  │符号 │  0  │  .  │换行 │
 * └─────┴─────┴─────┴─────┴─────┘
 * ```
 * 左列是一整条可上下拖动的符号条（4 格压在前三行的高度上、内部四等分），松手吸附、索引
 * 回绕；按下即跟手，拖动不切页。第 4 行最左是回字母页的 `←`（功能键灰底 + 墨色箭头，
 * 不抄微信的绿底）；中间 3 列 × 4 行是 `1`–`9` 与末行 `符号 0 .`（0 恒在 8 正下方）；
 * 右列自上而下 `⌫ / 空格 / 😊 / 换行`。四行数字格压满整个正文高度（没有单独的动作行）。
 *
 * 键的内容来自主题页（[NumberPadSpec.from]），这里只负责几何、绘制与触控；**绘制本身**在
 * [NumberPadPainter] 里，设置页预览共用同一份，所以「设置里的图」与实机版式不会再分叉。
 *
 * 所有输入都复用既有通道：文字走 `text:` 智能提交，删除走 `KEYCODE_DEL`（与 26 键同一套
 * 长按连删节拍），空格/回车走 `KEYCODE_SPACE`/`KEYCODE_ENTER`，符号入口与表情入口走
 * 既有的 `symbols` / `emoji` 动作。
 */
class NumberPadView(context: Context) : View(context) {
    /** 键位内容；换主题后由窗口重新赋值。 */
    var spec: NumberPadSpec = NumberPadSpec.DEFAULT
        set(value) {
            field = value
            invalidate()
        }

    /** 回车键当前动作（跟随编辑器的「发送/搜索」等）；默认写「换行」。 */
    var enterLabel: String = NumberPadEnterLabel.DEFAULT
        set(value) {
            field = value
            invalidate()
        }

    /** 主题取色；找不到时用内置兜底色。 */
    var ink: (String) -> Int = { 0 }

    var onCommit: (String) -> Unit = {}
    var onDelete: () -> Unit = {}
    var onLetters: () -> Unit = {}
    var onSymbols: () -> Unit = {}
    var onEmoji: () -> Unit = {}
    var onSpace: () -> Unit = {}
    var onEnter: () -> Unit = {}
    var onLineBreak: () -> Unit = {}

    /** 长按回车是否换行（与 26 键共用同一个开关）。 */
    var holdReturnLineBreak: Boolean = true

    private val rail = OperatorRail()
    private val density = resources.displayMetrics.density
    private var geometry: NumberPadGeometry? = null
    private var pressed: NumberPadHit? = null
    private var railDragging = false
    private var railDownOffset = 0f
    private var downY = 0f
    private var longHandled = false
    private var repeatStart = 0L
    private var activePointer = -1

    private val deleteRepeat = object : Runnable {
        override fun run() {
            val hit = pressed as? NumberPadHit.Function ?: return
            if (hit.index != DELETE_FUNCTION_INDEX) return
            longHandled = true
            onDelete()
            val interval = AppPrefs.defaultInstance().keyboard.repeatInterval.getValue()
            postDelayed(this, BackspaceRepeat.intervalMillis(interval, SystemClock.uptimeMillis() - repeatStart))
        }
    }

    private val enterHold = Runnable {
        if (pressed != ENTER_HIT || longHandled) return@Runnable
        longHandled = true
        onLineBreak()
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "数字键盘。左列符号上下拖动可以切换；点按输入符号，" +
            "长按删除键连续删除，左下角箭头回到字母页。"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        geometry = NumberPadGeometry(w.toFloat(), h.toFloat(), density)
    }

    /** 面板重新出现时把符号列放回默认位置（`@ % - +`）。 */
    fun resetRail() {
        rail.reset()
        invalidate()
    }

    private fun currentGeometry(): NumberPadGeometry? {
        if (width <= 0 || height <= 0) return null
        return geometry ?: NumberPadGeometry(width.toFloat(), height.toFloat(), density).also { geometry = it }
    }

    private fun themeColor(name: String, fallback: Int): Int = runCatching { ink(name) }.getOrElse { fallback }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val g = currentGeometry() ?: return
        NumberPadPainter.draw(
            canvas = canvas,
            geometry = g,
            spec = spec,
            rail = rail,
            pressed = pressed,
            keyColor = themeColor("key_back_color", FALLBACK_KEY),
            controlColor = themeColor("off_key_back_color", FALLBACK_OFF),
            pressedColor = themeColor("hilited_key_back_color", FALLBACK_PRESSED),
            ink = themeColor("key_text_color", FALLBACK_INK),
            controlInk = themeColor("off_key_text_color", FALLBACK_OFF_INK),
            density = density,
            scaledDensity = resources.displayMetrics.scaledDensity,
            enterLabel = enterLabel,
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val g = currentGeometry() ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointer = event.getPointerId(0)
                downY = event.y
                longHandled = false
                railDragging = false
                pressed = g.hit(event.x, event.y)
                railDownOffset = rail.offset
                when (pressed) {
                    DELETE_HIT -> {
                        repeatStart = SystemClock.uptimeMillis()
                        postDelayed(deleteRepeat, LONG_PRESS_MS)
                    }
                    ENTER_HIT -> if (holdReturnLineBreak) postDelayed(enterHold, LONG_PRESS_MS)
                    else -> Unit
                }
                feedback(pressed, press = true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.findPointerIndex(activePointer) < 0) return true
                if (pressed is NumberPadHit.Rail) {
                    // 按下即跟手：判定阈值只剩 1 dp 去抖（以前是 8 dp，手指先动一小段，
                    // 列面纹丝不动，看起来像「拖动有延迟」）。
                    val dy = downY - event.y
                    if (!railDragging && abs(dy) >= NumberPadGeometry.DRAG_SLOP_DP * density) railDragging = true
                    if (railDragging && g.railCellHeight > 0f) {
                        rail.dragTo(railDownOffset + dy / g.railCellHeight)
                        invalidate()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val hit = pressed
                if (hit is NumberPadHit.Rail) {
                    if (railDragging) rail.settle()
                    else onCommit(rail.symbolAt(g.railCellAt(downY)))
                } else if (hit != null && !longHandled) {
                    if (hit == DELETE_HIT) onDelete() else activate(hit)
                }
                finish()
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                // 多指以主指针为准：第二根手指按下直接收掉本次手势。
                finish()
                return true
            }
        }
        return true
    }

    private fun activate(hit: NumberPadHit) {
        when (hit) {
            is NumberPadHit.Rail -> Unit
            is NumberPadHit.Digit -> onCommit(spec.digits.getOrNull(hit.index)?.text.orEmpty())
            is NumberPadHit.Bottom -> when (spec.bottom.getOrNull(hit.index)?.kind) {
                NumberPadKind.SYMBOLS -> onSymbols()
                else -> onCommit(spec.bottom.getOrNull(hit.index)?.text.orEmpty())
            }
            NumberPadHit.Back -> onLetters()
            is NumberPadHit.Function -> when (spec.functions.getOrNull(hit.index)?.kind) {
                NumberPadKind.DELETE -> onDelete()
                NumberPadKind.SPACE -> onSpace()
                NumberPadKind.EMOJI -> onEmoji()
                NumberPadKind.ENTER -> onEnter()
                else -> Unit
            }
        }
    }

    private fun finish() {
        removeCallbacks(deleteRepeat)
        removeCallbacks(enterHold)
        feedback(pressed, press = false)
        pressed = null
        railDragging = false
        activePointer = -1
        invalidate()
    }

    private fun feedback(hit: NumberPadHit?, press: Boolean) {
        val code = when (hit) {
            is NumberPadHit.Digit -> {
                val digit = spec.digits.getOrNull(hit.index)?.text?.firstOrNull()?.digitToIntOrNull() ?: 0
                KeyEvent.KEYCODE_0 + digit
            }
            is NumberPadHit.Bottom -> bottomFeedbackCode(hit.index)
            is NumberPadHit.Function -> when (spec.functions.getOrNull(hit.index)?.kind) {
                NumberPadKind.DELETE -> KeyEvent.KEYCODE_DEL
                NumberPadKind.SPACE -> KeyEvent.KEYCODE_SPACE
                NumberPadKind.ENTER -> KeyEvent.KEYCODE_ENTER
                else -> 0
            }
            NumberPadHit.Back -> 0
            else -> 0
        }
        if (press) {
            InputFeedbackManager.keyPressVibrate(this, keyCode = code)
            InputFeedbackManager.keyPressSound(code)
        } else {
            InputFeedbackManager.keyReleaseFeedback(this, code)
        }
    }

    /** 末行三格的按键音：`符号`、`0`、`.` 各按各自的键码。 */
    private fun bottomFeedbackCode(index: Int): Int = when (index) {
        BOTTOM_ZERO_INDEX -> KeyEvent.KEYCODE_0
        BOTTOM_DOT_INDEX -> KeyEvent.KEYCODE_PERIOD
        else -> 0
    }

    companion object {
        /** 主标签（数字、末行 `.`/`0`）只有一档字号。 */
        const val LABEL_SP = 22f

        /** 右列删除键的字号：`⌫` 字形在 20 sp 时约 42 px，正好是参考图里删除图标的高度。 */
        const val FUNCTION_SP = 20f

        /**
         * 中文功能字（`符号` / `空格` / `换行`，以及编辑器动作 `发送` / `搜索`）的字号。
         *
         * 中文的字面高度约占一个 em 的 0.93，参考图里这几个键的墨迹只有 40 px（≈15 sp），
         * 比数字矮一档；沿用右列的 20 sp 会让它们看起来比数字还大。
         */
        const val CJK_SP = 15f

        /** 左列符号条的字号：参考图里 `@` 比数字略矮，20 sp 会顶到数字的字面高度。 */
        const val RAIL_SP = 18f

        private const val LONG_PRESS_MS = 450L

        /** 右列第 1 格是删除键（`⌫ / 空格 / 😊 / 换行` 里的 ⌫）。 */
        const val DELETE_FUNCTION_INDEX = 0

        /** 右列第 4 格是回车。 */
        const val ENTER_FUNCTION_INDEX = 3

        /** 末行第 2 格是 `0`（`符号 0 .`）。 */
        const val BOTTOM_ZERO_INDEX = 1

        /** 末行第 3 格是 `.`。 */
        const val BOTTOM_DOT_INDEX = 2

        private val DELETE_HIT = NumberPadHit.Function(DELETE_FUNCTION_INDEX)
        private val ENTER_HIT = NumberPadHit.Function(ENTER_FUNCTION_INDEX)

        private const val FALLBACK_KEY: Int = 0xF4F5F7
        private const val FALLBACK_PRESSED = 0xFFB9C4D2.toInt()
        private const val FALLBACK_OFF = 0xFFDCDEE3.toInt()
        private const val FALLBACK_INK = 0xFF222222.toInt()
        private const val FALLBACK_OFF_INK = 0xFF444444.toInt()
    }
}

/**
 * 数字面板的唯一画法：实机 [NumberPadView] 与设置页预览（`SmartKeyboardPreview`）共用。
 *
 * 预览此前自己按旧版式画了一遍，「设置里的图」和真键盘因此慢慢分叉（功能键还写着旧标签）。
 * 把绘制收在这里以后，两边用同一份 [NumberPadGeometry]、同一个圆角、同一处键帽内缩与字号，
 * 版式只可能一起变。
 */
internal object NumberPadPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(
        canvas: Canvas,
        geometry: NumberPadGeometry,
        spec: NumberPadSpec,
        rail: OperatorRail,
        pressed: NumberPadHit?,
        keyColor: Int,
        controlColor: Int,
        pressedColor: Int,
        ink: Int,
        controlInk: Int,
        density: Float,
        scaledDensity: Float,
        enterLabel: String,
    ) {
        val halfX = geometry.gapX / 2f
        val halfY = geometry.gapY / 2f
        val corner = NumberPadGeometry.CORNER_DP * density
        drawRail(canvas, geometry, rail, controlColor, controlInk, ink, density, scaledDensity, halfX, corner)
        // 左下角「←」：功能键灰底 + 墨色箭头（微信是签名绿底，这里不抄）。
        val back = visual(geometry.back, halfX, halfY)
        drawCap(canvas, back, pressed == NumberPadHit.Back, true, keyColor, controlColor, pressedColor, corner)
        if (back.width() > 0f && back.height() > 0f) {
            ReferenceBackIcon.draw(
                canvas,
                back.centerX(),
                back.centerY(),
                minOf(16f * density, back.width() * .3f, back.height() * .42f),
                controlInk,
            )
        }
        spec.digits.forEachIndexed { index, slot ->
            val box = geometry.digits.getOrNull(index) ?: return@forEachIndexed
            drawKey(canvas, box, slot.label, pressed == NumberPadHit.Digit(index), false, false,
                NumberPadView.LABEL_SP, false, keyColor, controlColor, pressedColor, ink, controlInk,
                density, scaledDensity, halfX, halfY, corner)
        }
        spec.bottom.forEachIndexed { index, slot ->
            val box = geometry.bottom.getOrNull(index) ?: return@forEachIndexed
            // 「符号」是白键帽上的功能字，字号与右列功能键看齐；`0` / `.` 与数字同档。
            val symbols = slot.kind == NumberPadKind.SYMBOLS
            drawKey(canvas, box, slot.label, pressed == NumberPadHit.Bottom(index), false, false,
                if (symbols) NumberPadView.CJK_SP else NumberPadView.LABEL_SP, false,
                keyColor, controlColor, pressedColor, ink, controlInk,
                density, scaledDensity, halfX, halfY, corner)
        }
        spec.functions.forEachIndexed { index, slot ->
            val box = geometry.functions.getOrNull(index) ?: return@forEachIndexed
            val visual = visual(box, halfX, halfY)
            val pressedNow = pressed == NumberPadHit.Function(index)
            if (slot.kind == NumberPadKind.EMOJI) {
                drawCap(canvas, visual, pressedNow, true, keyColor, controlColor, pressedColor, corner)
                if (visual.width() > 0f && visual.height() > 0f) {
                    // 表情键沿用 26 键的 ReferenceEmojiIcon：单色描边，不依赖系统的彩色 emoji 字体。
                    ReferenceEmojiIcon.draw(
                        canvas,
                        visual.centerX(),
                        visual.centerY(),
                        minOf(18f * density, visual.width() * .42f, visual.height() * .46f),
                        controlInk,
                    )
                }
                return@forEachIndexed
            }
            val enter = slot.kind == NumberPadKind.ENTER
            val label = when (slot.kind) {
                NumberPadKind.ENTER -> enterLabel
                NumberPadKind.DELETE -> "⌫"
                else -> slot.label
            }
            // `⌫` 是功能图标（20 sp），空格 / 换行 / 动作文字是中文（15 sp）。
            val size = if (slot.kind == NumberPadKind.DELETE) NumberPadView.FUNCTION_SP else NumberPadView.CJK_SP
            drawKey(canvas, box, label, pressedNow, true, enter,
                size, false, keyColor, controlColor, pressedColor, ink, controlInk,
                density, scaledDensity, halfX, halfY, corner)
        }
    }

    /**
     * 左侧符号条：一整块键帽，四格压在前三行数字格的高度上、内部四等分。
     *
     * 这里**不画**「按住那一格」的 hilited_key_back_color 高亮：用户把它看成白白的选中底，
     * 拖动时反而像误触。列面滚动本身已经是反馈。格与格之间画一条极浅的分隔线，与参考图
     * 左列「一整块灰底被三条细线分开」的样子一致。
     */
    private fun drawRail(
        canvas: Canvas,
        geometry: NumberPadGeometry,
        rail: OperatorRail,
        controlColor: Int,
        controlInk: Int,
        ink: Int,
        density: Float,
        scaledDensity: Float,
        halfX: Float,
        corner: Float,
    ) {
        val cells = OperatorRail.VISIBLE_CELLS
        val cellHeight = geometry.railCellHeight
        if (cellHeight <= 0f) return
        val left = geometry.rail.left + halfX
        val right = geometry.rail.right - halfX
        val top = geometry.railTop
        val bottom = top + cellHeight * cells
        if (right - left <= 0f || bottom - top <= 0f) return
        paint.style = Paint.Style.FILL
        paint.color = controlColor
        canvas.drawRoundRect(RectF(left, top, right, bottom), corner, corner, paint)
        paint.color = separatorColor(ink)
        paint.strokeWidth = SEPARATOR_DP * density
        for (cell in 1 until cells) {
            val y = top + cellHeight * cell
            canvas.drawLine(left, y, right, y, paint)
        }
        for (cell in 0 until cells) {
            val cellTop = top + cellHeight * cell
            val box = RectF(left, cellTop, right, cellTop + cellHeight)
            drawCentered(canvas, rail.symbolAt(cell), box, NumberPadView.RAIL_SP, controlInk,
                false, density, scaledDensity)
        }
    }

    /** 一格的可见键帽：格子四周各缩进半个行缝/列缝（与 26 键的键帽内缩同一套）。 */
    private fun visual(box: NumberPadBox, halfX: Float, halfY: Float): RectF =
        RectF(box.left + halfX, box.top + halfY, box.right - halfX, box.bottom - halfY)

    private fun drawCap(
        canvas: Canvas,
        visual: RectF,
        pressedNow: Boolean,
        function: Boolean,
        keyColor: Int,
        controlColor: Int,
        pressedColor: Int,
        corner: Float,
    ) {
        if (visual.width() <= 0f || visual.height() <= 0f) return
        paint.style = Paint.Style.FILL
        paint.color = when {
            pressedNow -> pressedColor
            function -> controlColor
            else -> keyColor
        }
        canvas.drawRoundRect(visual, corner, corner, paint)
    }

    /** 分隔线：墨色压到 ~12% 不透明度，浅色主题是一条比键帽略深的细线，深色主题同理。 */
    private fun separatorColor(ink: Int): Int = (ink and 0x00FFFFFF) or (0x1E shl 24)

    private fun drawKey(
        canvas: Canvas,
        box: NumberPadBox,
        label: String,
        pressedNow: Boolean,
        function: Boolean,
        enter: Boolean,
        sizeSp: Float,
        bold: Boolean,
        keyColor: Int,
        controlColor: Int,
        pressedColor: Int,
        ink: Int,
        controlInk: Int,
        density: Float,
        scaledDensity: Float,
        halfX: Float,
        halfY: Float,
        corner: Float,
    ) {
        if (label.isEmpty() && !enter) return
        val visual = visual(box, halfX, halfY)
        if (visual.width() <= 0f || visual.height() <= 0f) return
        drawCap(canvas, visual, pressedNow, function, keyColor, controlColor, pressedColor, corner)
        val textColor = if (function) controlInk else ink
        // 与 26 键同一条判据：标签是回车符号就画矢量箭头（大号、不被字号缩），
        // 编辑器要求「发送/搜索」这类文字时照常写字，字号与其它功能键一致。
        if (enter && (label.isEmpty() || label in NumberPadEnterLabel.RETURN_GLYPHS)) {
            ReferenceReturnIcon.draw(
                canvas,
                visual.centerX(),
                visual.centerY(),
                minOf(29f * density, visual.width() * .7f, visual.height() * .76f),
                textColor,
            )
            return
        }
        drawCentered(canvas, label, visual, sizeSp, textColor, bold, density, scaledDensity)
    }

    /** 居中画一个键帽文字：只有一档字号；放不下时等比缩到键宽以内，绝不溢出键外。 */
    internal fun drawCentered(
        canvas: Canvas,
        label: String,
        box: RectF,
        sizeSp: Float,
        textColor: Int,
        bold: Boolean,
        density: Float,
        scaledDensity: Float,
    ) {
        paint.style = Paint.Style.FILL
        paint.color = textColor
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.textAlign = Paint.Align.CENTER
        var size = sizeSp * scaledDensity
        paint.textSize = size
        val available = box.width() - LABEL_INSET_DP * density
        if (available > 0f) {
            val measured = paint.measureText(label)
            if (measured > available) {
                size = size * available / measured
                paint.textSize = size
            }
        }
        canvas.drawText(label, box.centerX(), box.centerY() - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    /** 键帽文字与键帽边缘之间至少留出的宽度（dp）。 */
    private const val LABEL_INSET_DP = 8f

    /** 符号条格与格之间那条细线的厚度（dp）：参考图里只有 1–2 px，比一条行缝细得多。 */
    private const val SEPARATOR_DP = 0.5f

    /** 这些标签画矢量回车（与 26 键 KeyView 的判据一致）；符号页也读这一份。 */
    internal val RETURN_GLYPHS: Set<String> = NumberPadEnterLabel.RETURN_GLYPHS
}
