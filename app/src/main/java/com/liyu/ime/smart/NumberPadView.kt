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
 * 布局（与用户截图逐格对应）：
 * ```
 * ┌─────┬─────┬─────┬─────┬─────┐
 * │  +  │  1  │  2  │  3  │ ABC │
 * ├─────┼─────┼─────┼─────┼─────┤
 * │  −  │  4  │  5  │  6  │ #+= │
 * ├─────┼─────┼─────┼─────┼─────┤
 * │  ×  │  7  │  8  │  9  │空格 │
 * ├─────┼─────┼─────┼─────┼─────┤
 * │  ÷  │  .  │  0  │  ⌫  │  ↵  │
 * └─────┴─────┴─────┴─────┴─────┘
 * ```
 * 0 固定在 8 的正下方。左列是一整条可上下拖动的运算符条（4 格与四行数字格逐行对齐），
 * 松手吸附、索引回绕；按下即跟手，拖动不切页。右列是 ABC/#+=/空格/回车四格，四行数字格
 * 因此压满整个正文高度（没有单独的动作行）。键的内容来自主题页（[NumberPadSpec.from]），
 * 这里只负责几何、绘制与触控；**绘制本身**在 [NumberPadPainter] 里，设置页预览共用同一份，
 * 所以「设置里的图」与实机版式不会再分叉。
 *
 * 所有输入都复用既有通道：文字走 `text:` 智能提交，删除走 `KEYCODE_DEL`（与 26 键同一套
 * 长按连删节拍），空格/回车走 `KEYCODE_SPACE`/`KEYCODE_ENTER`。
 */
class NumberPadView(context: Context) : View(context) {
    /** 键位内容；换主题后由窗口重新赋值。 */
    var spec: NumberPadSpec = NumberPadSpec.DEFAULT
        set(value) {
            field = value
            invalidate()
        }

    /** 回车键当前动作（跟随编辑器的「发送/搜索」等）；`↵` 画矢量回车，其它动作照常写字。 */
    var enterLabel: String = "↵"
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
            val hit = pressed as? NumberPadHit.Side ?: return
            if (hit.index != DELETE_SIDE_INDEX) return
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
        contentDescription = "数字键盘。左列运算符上下拖动可以切换符号；" +
            "点按输入该符号，长按删除键连续删除。"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        geometry = NumberPadGeometry(w.toFloat(), h.toFloat(), density)
    }

    /** 面板重新出现时把运算符列放回默认位置。 */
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
            spaceLabel = SpaceKeyLabel.script(),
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
                    else onCommit(rail.symbolAtY(downY - g.rail.top, g.railCellHeight))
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
            is NumberPadHit.Side -> onCommit(spec.side.getOrNull(hit.index)?.text.orEmpty())
            is NumberPadHit.Function -> when (spec.functions.getOrNull(hit.index)?.kind) {
                NumberPadKind.LETTERS -> onLetters()
                NumberPadKind.SYMBOLS -> onSymbols()
                NumberPadKind.SPACE -> onSpace()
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
            is NumberPadHit.Side -> sideFeedbackCode(hit.index)
            is NumberPadHit.Function -> when (spec.functions.getOrNull(hit.index)?.kind) {
                NumberPadKind.SPACE -> KeyEvent.KEYCODE_SPACE
                NumberPadKind.ENTER -> KeyEvent.KEYCODE_ENTER
                else -> 0
            }
            else -> 0
        }
        if (press) {
            InputFeedbackManager.keyPressVibrate(this, keyCode = code)
            InputFeedbackManager.keyPressSound(code)
        } else {
            InputFeedbackManager.keyReleaseFeedback(this, code)
        }
    }

    /** 末行三格的按键音：`.`、`0`、`⌫` 各按各自的键码。 */
    private fun sideFeedbackCode(index: Int): Int = when (index) {
        DELETE_SIDE_INDEX -> KeyEvent.KEYCODE_DEL
        SIDE_ZERO_INDEX -> KeyEvent.KEYCODE_0
        else -> KeyEvent.KEYCODE_PERIOD
    }

    companion object {
        /** 主标签（数字、末行、运算符）只有一档字号。 */
        const val LABEL_SP = 22f

        /** 右列功能字（ABC / #+= / 空格 / 回车）只有一档字号。 */
        const val FUNCTION_SP = 20f

        private const val LONG_PRESS_MS = 450L

        /** 末行第 2 格是删除键（`. 0 ⌫` 里的 ⌫）。 */
        const val DELETE_SIDE_INDEX = 2

        /** 末行第 1 格是 `0`。 */
        const val SIDE_ZERO_INDEX = 1

        private val DELETE_HIT = NumberPadHit.Side(DELETE_SIDE_INDEX)
        private val ENTER_HIT = NumberPadHit.Function(3)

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
        spaceLabel: String,
        enterLabel: String,
    ) {
        val halfX = geometry.gapX / 2f
        val halfY = geometry.gapY / 2f
        val corner = NumberPadGeometry.CORNER_DP * density
        drawRail(canvas, geometry, rail, controlColor, controlInk, density, scaledDensity, halfX, halfY, corner)
        spec.digits.forEachIndexed { index, slot ->
            val box = geometry.digits.getOrNull(index) ?: return@forEachIndexed
            drawKey(canvas, box, slot.label, pressed == NumberPadHit.Digit(index), false, false,
                NumberPadView.LABEL_SP, false, keyColor, controlColor, pressedColor, ink, controlInk,
                density, scaledDensity, halfX, halfY, corner)
        }
        spec.side.forEachIndexed { index, slot ->
            val box = geometry.side.getOrNull(index) ?: return@forEachIndexed
            val label = if (slot.kind == NumberPadKind.DELETE) "⌫" else slot.label
            drawKey(canvas, box, label, pressed == NumberPadHit.Side(index),
                slot.kind == NumberPadKind.DELETE, false, NumberPadView.LABEL_SP, false,
                keyColor, controlColor, pressedColor, ink, controlInk,
                density, scaledDensity, halfX, halfY, corner)
        }
        spec.functions.forEachIndexed { index, slot ->
            val box = geometry.functions.getOrNull(index) ?: return@forEachIndexed
            val enter = slot.kind == NumberPadKind.ENTER
            val label = when (slot.kind) {
                NumberPadKind.SPACE -> spaceLabel
                NumberPadKind.ENTER -> enterLabel
                else -> slot.label
            }
            drawKey(canvas, box, label, pressed == NumberPadHit.Function(index), true, enter,
                NumberPadView.FUNCTION_SP, enter, keyColor, controlColor, pressedColor, ink, controlInk,
                density, scaledDensity, halfX, halfY, corner)
        }
    }

    /**
     * 运算符竖列：一整块键帽，四格与四行数字格逐行对齐。
     *
     * 这里**不画**「按住那一格」的 hilited_key_back_color 高亮：用户把它看成白白的选中底，
     * 拖动时反而像误触。列面滚动本身已经是反馈。
     */
    private fun drawRail(
        canvas: Canvas,
        geometry: NumberPadGeometry,
        rail: OperatorRail,
        controlColor: Int,
        controlInk: Int,
        density: Float,
        scaledDensity: Float,
        halfX: Float,
        halfY: Float,
        corner: Float,
    ) {
        val cells = OperatorRail.VISIBLE_CELLS
        val cellHeight = geometry.railCellHeight
        if (cellHeight <= 0f) return
        paint.style = Paint.Style.FILL
        paint.color = controlColor
        canvas.drawRoundRect(
            RectF(
                geometry.rail.left + halfX,
                geometry.rail.top + halfY,
                geometry.rail.right - halfX,
                geometry.rail.top + cellHeight * cells - halfY,
            ),
            corner,
            corner,
            paint,
        )
        for (cell in 0 until cells) {
            val top = geometry.rail.top + cell * cellHeight
            val box = RectF(
                geometry.rail.left + halfX,
                top + halfY,
                geometry.rail.right - halfX,
                top + cellHeight - halfY,
            )
            if (box.height() <= 0f) continue
            drawCentered(canvas, rail.symbolAt(cell), box, NumberPadView.LABEL_SP, controlInk,
                false, density, scaledDensity)
        }
    }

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
        val visual = RectF(box.left + halfX, box.top + halfY, box.right - halfX, box.bottom - halfY)
        if (visual.width() <= 0f || visual.height() <= 0f) return
        paint.style = Paint.Style.FILL
        paint.color = when {
            pressedNow -> pressedColor
            function -> controlColor
            else -> keyColor
        }
        canvas.drawRoundRect(visual, corner, corner, paint)
        val textColor = if (function) controlInk else ink
        // 与 26 键同一条判据：标签是回车符号就画矢量箭头（大号、不被字号缩），
        // 编辑器要求「发送/搜索」这类文字时照常写字，字号与其它功能键一致。
        if (enter && (label.isEmpty() || label in RETURN_GLYPHS)) {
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

    /** 这些标签画矢量回车（与 26 键 KeyView 的判据一致）；其它标签（发送/搜索…）照常写字。 */
    internal val RETURN_GLYPHS = setOf("↵", "⏎", "⤶")
}
