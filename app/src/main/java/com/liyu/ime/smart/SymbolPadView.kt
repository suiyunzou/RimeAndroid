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
import androidx.core.graphics.ColorUtils
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.keyboard.BackspaceRepeat
import com.liyu.ime.keyboard.InputFeedbackManager
import kotlin.math.abs

/**
 * 26 键的符号页：`123` 打开的混合页（HOME）与微信式详细符号页（DETAIL）。
 *
 * 顶部那条常用标点条不在这里：它占候选栏那一格（`InputBarDelegate`），所以这一页与 26 键
 * 等高。这里只画键帽与分类栏：
 *  - HOME 四行键帽：数字行、符号行、标点/功能行、底行（← / 😊 / 12/34 / 空格 / 换行）；
 *  - DETAIL 三行符号 + 一条 12 格的分类栏，`←` 之后是 11 个分类图标（最近使用、中、英、
 *    括号、货币、数学、数字序号、拼音、假名、希腊、特殊符号）。
 *
 * 键位与权重来自 [SymbolPadSpec]，几何来自 [SymbolPadGeometry]，绘制收在
 * [SymbolPadPainter] 里（实机只有这一份画法）。
 *
 * 输入全部复用既有通道：字符走 `text:` 智能提交（成对符号、语言保持都在那条路径上），
 * 删除走 `KEYCODE_DEL`（与 26 键同一套长按连删节拍），空格/回车走 `KEYCODE_SPACE` /
 * `KEYCODE_ENTER`，长按回车换行走 `line_break`。
 */
class SymbolPadView(context: Context) : View(context) {
    /** 当前页：HOME 或 DETAIL。 */
    var page: SymbolPadPage = SymbolPadSpec.HOME
        set(value) {
            field = value
            pressed = null
            invalidate()
        }

    /** 回车键当前动作（跟随编辑器的「发送/搜索」等）；`↵` 画矢量回车。 */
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
    var onEmoji: () -> Unit = {}
    var onNumbers: () -> Unit = {}
    var onSpace: () -> Unit = {}
    var onEnter: () -> Unit = {}
    var onLineBreak: () -> Unit = {}

    /** HOME 的「符号」键：打开详细符号页。 */
    var onDetail: () -> Unit = {}

    /** DETAIL 底栏分类：切到该分类的第一屏。 */
    var onCategory: (String) -> Unit = {}

    /** DETAIL 二级胶囊：切到该屏。 */
    var onScreen: (Int) -> Unit = {}

    /** 点已选中的分类图标：`true` 展开胶囊，`false` 收起。 */
    var onToggleScreens: (Boolean) -> Unit = {}

    /** 内容区左右滑动切相邻分类：`true` 是下一类（向左滑）。 */
    var onSwipeCategory: (Boolean) -> Unit = {}

    /** 点空白处收起二级胶囊。 */
    var onDismissScreens: () -> Unit = {}

    /** 长按回车是否换行（与 26 键共用同一个开关）。 */
    var holdReturnLineBreak: Boolean = true

    private val density = resources.displayMetrics.density
    private var cachedGeometry: SymbolPadGeometry? = null

    /**
     * 键盘内容视图被主题侧边距内缩的宽度（px，左右各一份）。
     *
     * 由窗口按 `theme.style.keyboardPadding` 传入；几何从 26 键边距里扣掉它，可见左右边距
     * 才能与字母页对齐（详见 [SymbolPadGeometry] 的构造参数说明）。
     */
    var edgeInsetPx: Int = 0
        set(value) {
            if (field == value) return
            field = value
            cachedGeometry = null
            invalidate()
        }

    private var pressed: SymbolPadHit? = null
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var longHandled = false
    private var repeatStart = 0L
    private var activePointer = -1

    private val deleteRepeat = object : Runnable {
        override fun run() {
            val hit = pressed ?: return
            if (keyAt(hit)?.kind != SymbolPadKind.DELETE) return
            longHandled = true
            onDelete()
            val interval = AppPrefs.defaultInstance().keyboard.repeatInterval.getValue()
            postDelayed(
                this,
                BackspaceRepeat.intervalMillis(interval, SystemClock.uptimeMillis() - repeatStart),
            )
        }
    }

    private val enterHold = Runnable {
        if (keyAt(pressed)?.kind != SymbolPadKind.ENTER || longHandled) return@Runnable
        longHandled = true
        onLineBreak()
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "符号键盘。点符号上屏；底栏切换分类，点已选中的分类展开分屏，左右滑动换分类；长按删除键连续删除。"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedGeometry = SymbolPadGeometry(w.toFloat(), h.toFloat(), density, edgeInsetPx.toFloat())
    }

    private fun currentGeometry(): SymbolPadGeometry? {
        if (width <= 0 || height <= 0) return null
        return cachedGeometry
            ?: SymbolPadGeometry(width.toFloat(), height.toFloat(), density, edgeInsetPx.toFloat())
                .also { cachedGeometry = it }
    }

    private fun keyAt(hit: SymbolPadHit?): SymbolPadKey? = when (hit?.zone) {
        SymbolPadZone.CONTENT -> page.rows.getOrNull(hit.index)?.keys?.getOrNull(hit.column)
        SymbolPadZone.BAR -> page.categoryBar.getOrNull(hit.index)
        SymbolPadZone.SUBMENU -> page.screens.getOrNull(hit.index)
        null -> null
    }

    private fun themeColor(name: String, fallback: Int): Int = runCatching { ink(name) }.getOrElse { fallback }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val g = currentGeometry() ?: return
        SymbolPadPainter.draw(
            canvas = canvas,
            geometry = g,
            page = page,
            pressed = pressed,
            keyColor = themeColor("key_back_color", FALLBACK_KEY),
            controlColor = themeColor("off_key_back_color", FALLBACK_OFF),
            pressedColor = themeColor("hilited_key_back_color", FALLBACK_PRESSED),
            ink = themeColor("key_text_color", FALLBACK_INK),
            controlInk = themeColor("off_key_text_color", FALLBACK_OFF_INK),
            backdropColor = themeColor("keyboard_back_color", FALLBACK_BACK),
            density = density,
            scaledDensity = resources.displayMetrics.scaledDensity,
            spaceLabel = "空格",
            enterLabel = enterLabel,
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val g = currentGeometry() ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointer = event.getPointerId(0)
                downX = event.x
                downY = event.y
                moved = false
                longHandled = false
                pressed = g.hit(page, event.x, event.y)
                when (keyAt(pressed)?.kind) {
                    SymbolPadKind.DELETE -> {
                        repeatStart = SystemClock.uptimeMillis()
                        postDelayed(deleteRepeat, LONG_PRESS_MS)
                    }
                    SymbolPadKind.ENTER -> if (holdReturnLineBreak) postDelayed(enterHold, LONG_PRESS_MS)
                    else -> Unit
                }
                feedback(pressed, press = true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.findPointerIndex(activePointer) < 0) return true
                val slop = DRAG_SLOP_DP * density
                if (!moved && (abs(event.x - downX) > slop || abs(event.y - downY) > slop)) moved = true
                return true
            }
            MotionEvent.ACTION_UP -> {
                val hit = pressed
                val dx = event.x - downX
                val dy = event.y - downY
                val swipeSlop = SWIPE_DP * density
                val swiped = abs(dx) >= swipeSlop && abs(dy) < abs(dx) * .6f
                if (swiped && page.mode == SymbolPadMode.DETAIL) {
                    // 详细符号页左右滑动换分类；HOME 没有相邻页，滑动等于取消。
                    onSwipeCategory(dx < 0f)
                } else if (hit != null && !moved && !longHandled) {
                    activate(hit)
                } else if (hit == null && page.screens.isNotEmpty()) {
                    onDismissScreens()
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

    private fun activate(hit: SymbolPadHit) {
        // 先取出键：激活可能重建页面（切分类/收起胶囊），之后再取就是新页的键了。
        val key = keyAt(hit) ?: return
        when (hit.zone) {
            SymbolPadZone.SUBMENU -> key.text.toIntOrNull()?.let(onScreen)
            SymbolPadZone.BAR -> activateBar(key)
            SymbolPadZone.CONTENT -> {
                if (page.screens.isNotEmpty()) onDismissScreens()
                activateContent(key)
            }
        }
    }

    private fun activateBar(key: SymbolPadKey) {
        when (key.kind) {
            SymbolPadKind.LETTERS -> onLetters()
            SymbolPadKind.CATEGORY, SymbolPadKind.RECENT -> {
                if (key.text == page.selectedCategoryId) {
                    // 已经在这一类：再点一次展开/收起分屏胶囊；只有一屏的分类没有可展开的内容。
                    if (page.screenCount > 1) onToggleScreens(page.screens.isEmpty())
                } else {
                    onCategory(key.text)
                }
            }
            else -> Unit
        }
    }

    private fun activateContent(key: SymbolPadKey) {
        when (key.kind) {
            SymbolPadKind.COMMIT -> if (key.text.isNotEmpty()) onCommit(key.text)
            SymbolPadKind.DELETE -> onDelete()
            SymbolPadKind.LETTERS -> onLetters()
            SymbolPadKind.EMOJI -> onEmoji()
            SymbolPadKind.NUMBERS -> onNumbers()
            SymbolPadKind.SPACE -> onSpace()
            SymbolPadKind.ENTER -> onEnter()
            SymbolPadKind.DETAIL -> onDetail()
            // 分类/胶囊键只在底栏出现，符号区不会命中。
            SymbolPadKind.CATEGORY, SymbolPadKind.RECENT, SymbolPadKind.SCREEN -> Unit
        }
    }

    private fun finish() {
        removeCallbacks(deleteRepeat)
        removeCallbacks(enterHold)
        feedback(pressed, press = false)
        pressed = null
        moved = false
        activePointer = -1
        invalidate()
    }

    private fun feedback(hit: SymbolPadHit?, press: Boolean) {
        val code = feedbackCode(keyAt(hit))
        if (press) {
            InputFeedbackManager.keyPressVibrate(this, keyCode = code)
            InputFeedbackManager.keyPressSound(code)
        } else {
            InputFeedbackManager.keyReleaseFeedback(this, code)
        }
    }

    /** 按键音/触感的键码：数字、空格、回车、删除各按自己的键码，符号按字符推断。 */
    private fun feedbackCode(key: SymbolPadKey?): Int = when (key?.kind) {
        SymbolPadKind.COMMIT -> when {
            key.text.length == 1 && key.text[0].isDigit() -> KeyEvent.KEYCODE_0 + key.text[0].digitToInt()
            key.text == "." -> KeyEvent.KEYCODE_PERIOD
            key.text == "-" -> KeyEvent.KEYCODE_MINUS
            key.text == "/" -> KeyEvent.KEYCODE_SLASH
            else -> 0
        }
        SymbolPadKind.DELETE -> KeyEvent.KEYCODE_DEL
        SymbolPadKind.SPACE -> KeyEvent.KEYCODE_SPACE
        SymbolPadKind.ENTER -> KeyEvent.KEYCODE_ENTER
        else -> 0
    }

    companion object {
        /**
         * 数字键的主字号。
         *
         * 参考图（微信符号页 / 数字面板）量到数字字高 43.5 px ≈ 14.5 dp，换算成 20 sp；
         * 本页此前 22 sp，比参考图大约 12%。
         */
        const val LABEL_SP = 20f

        /** 半角符号（`- / : ~ ( ) … @ “ ”`）的字号：参考图比数字再小一档。 */
        const val SYMBOL_SP = 19f

        /**
         * 中文功能字（`符号` / 空格 / 换行 / 搜索）的字号。
         *
         * 参考图里这几个字明显比数字小：`符号` 两字宽 85 px，实机 16 sp 量到 91 px、15 sp
         * 量到 85 px，所以取 15；键内留白因此比原来大一圈。
         */
        const val FUNCTION_SP = 15f

        /** 分类键的字号。 */
        const val COMPACT_SP = 15f

        /** 「12/34」上下两行各自：参考图每行墨高约 22 px、两行合起来 49 px。 */
        const val STACKED_SP = 11f

        /** 表情键里空心圆脸的直径：参考图实测 52 px ≈ 17.5 dp。 */
        const val EMOJI_DP = 18f

        /**
         * 回字母页箭头的标称宽度。
         *
         * 参考图箭头的墨迹 40 × 24 px（含 5 px 笔画），14 dp 在实机上量到 47 × 31 px，
         * 12 dp 后是 41 × 26 px，与参考图只差 1–2 px。
         */
        const val BACK_ARROW_DP = 12f

        /**
         * 底栏分类图标的字号。
         *
         * 参考图量到「中 / 英 / あ」的墨高 36–38 px（1080 px 宽，密度约 2.75），换算约 15 dp，
         * 取 16 sp；图标格宽 28.9 dp，字形缩放在 [SymbolPadPainter] 里按格宽兜底。
         */
        const val ICON_SP = 16f

        /** 两行小图标（`+×/÷`、`$¥/€`、`一二/三`）每行的字号：参考图两行合起来约 40 px。 */
        const val ICON_STACK_SP = 8.5f

        /** 二级胶囊里的字形字号：比底栏小一号。 */
        const val CHIP_SP = 14f

        /** 底栏「最近使用」的线稿时钟直径：参考图量到 42 px ≈ 15 dp。 */
        const val CLOCK_DP = 15f

        /** 底栏格里的返回箭头宽度：参考图 40 px ≈ 13 dp。 */
        const val BAR_BACK_DP = 13f

        /** 空态提示的字号。 */
        const val HINT_SP = 15f

        private const val LONG_PRESS_MS = 450L

        /** 拖过这么多像素就算滑动（取消本次点按）。 */
        private const val DRAG_SLOP_DP = 6f

        /** 横向滑过这么多像素、且明显比纵向长，才算换分类手势。 */
        private const val SWIPE_DP = 36f

        private const val FALLBACK_KEY: Int = 0xF4F5F7
        private const val FALLBACK_PRESSED = 0xFFB9C4D2.toInt()
        private const val FALLBACK_OFF = 0xFFDCDEE3.toInt()
        private const val FALLBACK_INK = 0xFF222222.toInt()
        private const val FALLBACK_OFF_INK = 0xFF444444.toInt()
        private const val FALLBACK_BACK = 0xFFEDEEF1.toInt()

        /** 分类栏选中圆底的混色比例：参考图底 216 → 圆底 204，约 5% 墨色。 */
        internal const val PLATE_BLEND = 0.07f

        /** 二级胶囊条底色的混色比例。 */
        internal const val PILL_BLEND = 0.05f
    }
}

/**
 * 符号页的唯一画法。
 *
 * 键帽圆角、行缝与左右边距全部来自 [SymbolPadGeometry]（26 键同一套），文字绘制复用数字
 * 面板的 [NumberPadPainter.drawCentered]，所以两页的键帽观感不会各写一套后慢慢分叉。
 */
internal object SymbolPadPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(
        canvas: Canvas,
        geometry: SymbolPadGeometry,
        page: SymbolPadPage,
        pressed: SymbolPadHit?,
        keyColor: Int,
        controlColor: Int,
        pressedColor: Int,
        ink: Int,
        controlInk: Int,
        backdropColor: Int,
        density: Float,
        scaledDensity: Float,
        spaceLabel: String,
        enterLabel: String,
    ) {
        page.rows.forEachIndexed { rowIndex, row ->
            val boxes = geometry.row(page, rowIndex)
            row.keys.forEachIndexed { column, key ->
                val box = boxes.getOrNull(column) ?: return@forEachIndexed
                if (key.kind == SymbolPadKind.COMMIT && key.text.isEmpty()) return@forEachIndexed
                drawKey(
                    canvas = canvas,
                    box = box,
                    key = key,
                    pressed = pressed == SymbolPadHit(SymbolPadZone.CONTENT, rowIndex, column),
                    keyColor = keyColor,
                    controlColor = controlColor,
                    pressedColor = pressedColor,
                    ink = ink,
                    controlInk = controlInk,
                    density = density,
                    scaledDensity = scaledDensity,
                    spaceLabel = spaceLabel,
                    enterLabel = enterLabel,
                )
            }
        }
        if (!page.isDetail) return
        drawCategoryBar(
            canvas = canvas,
            geometry = geometry,
            page = page,
            pressed = pressed,
            ink = ink,
            controlInk = controlInk,
            pressedColor = pressedColor,
            plateColor = ColorUtils.blendARGB(backdropColor, ink, SymbolPadView.PLATE_BLEND),
            density = density,
            scaledDensity = scaledDensity,
        )
        drawScreens(
            canvas = canvas,
            geometry = geometry,
            page = page,
            pressed = pressed,
            keyColor = keyColor,
            pressedColor = pressedColor,
            ink = ink,
            controlInk = controlInk,
            pillColor = ColorUtils.blendARGB(backdropColor, ink, SymbolPadView.PILL_BLEND),
            scaledDensity = scaledDensity,
        )
        if (page.emptyHint.isNotEmpty()) {
            paint.style = Paint.Style.FILL
            paint.color = controlInk
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = SymbolPadView.HINT_SP * scaledDensity
            canvas.drawText(
                page.emptyHint,
                geometry.width / 2f,
                geometry.contentHeight(page) / 2f - (paint.ascent() + paint.descent()) / 2f,
                paint,
            )
        }
    }

    private fun drawKey(
        canvas: Canvas,
        box: NumberPadBox,
        key: SymbolPadKey,
        pressed: Boolean,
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
        val space = key.kind == SymbolPadKind.SPACE
        val function = key.kind != SymbolPadKind.COMMIT && !space
        // 几何给出的矩形就是键帽可见范围：列间缝已经算在 [SymbolPadGeometry.row] 里，
        // 这里再内缩一次会把缝翻倍（实测 12 px → 24 px、键宽 93 → 80 px）。
        val visual = RectF(box.left, box.top, box.right, box.bottom)
        if (visual.width() <= 0f || visual.height() <= 0f) return
        val corner = SymbolPadGeometry.CORNER_DP * density
        paint.style = Paint.Style.FILL
        paint.color = when {
            pressed -> pressedColor
            function -> controlColor
            // 空格与数字/符号一样是白键帽（26 键空格也是白键），不跟着功能键变灰。
            else -> keyColor
        }
        canvas.drawRoundRect(visual, corner, corner, paint)
        val textColor = if (function) controlInk else ink
        when (key.kind) {
            // 「回字母页」与其它功能键同一副灰底墨色，只是把原来那三个字母换成线稿返回箭头。
            SymbolPadKind.LETTERS -> {
                ReferenceBackIcon.draw(
                    canvas = canvas,
                    cx = visual.centerX(),
                    cy = visual.centerY(),
                    width = minOf(
                        SymbolPadView.BACK_ARROW_DP * density,
                        visual.width() * .5f,
                        visual.height() * .6f,
                    ),
                    color = textColor,
                )
                return
            }
            // 表情固定画本工程自己的深色空心圆脸（[ReferenceEmojiIcon]），不依赖系统彩色
            // emoji 字体——有的机型会把它渲染成微信那种实心黄脸。
            SymbolPadKind.EMOJI -> {
                ReferenceEmojiIcon.draw(
                    canvas = canvas,
                    cx = visual.centerX(),
                    cy = visual.centerY(),
                    size = minOf(
                        SymbolPadView.EMOJI_DP * density,
                        visual.width() * .56f,
                        visual.height() * .56f,
                    ),
                    color = textColor,
                )
                return
            }
            else -> Unit
        }
        val label = when (key.kind) {
            SymbolPadKind.SPACE -> spaceLabel
            SymbolPadKind.ENTER -> enterLabel
            else -> key.label
        }
        if (key.kind == SymbolPadKind.ENTER && (label.isEmpty() || label in NumberPadPainter.RETURN_GLYPHS)) {
            ReferenceReturnIcon.draw(
                canvas,
                visual.centerX(),
                visual.centerY(),
                minOf(29f * density, visual.width() * .7f, visual.height() * .76f),
                textColor,
            )
            return
        }
        // HOME 的「12/34」按参考图画成上下两行（单行五个字符在 1.1 格宽的键里会缩到看不清）；
        // DETAIL 的「123」是单行数字键，不套这个叠画。
        if (key.kind == SymbolPadKind.NUMBERS && key.label == "12/34") {
            drawStacked(
                canvas = canvas,
                top = "12",
                bottom = "34",
                box = visual,
                sizeSp = SymbolPadView.STACKED_SP,
                textColor = textColor,
                bold = false,
                scaledDensity = scaledDensity,
            )
            return
        }
        val sizeSp = when {
            key.kind == SymbolPadKind.SPACE -> SymbolPadView.COMPACT_SP + 2f
            // ⌫ 是与半角符号同一档的字形（参考图量到 42 px 高，与 19 sp 相符）。
            key.kind == SymbolPadKind.DELETE -> SymbolPadView.SYMBOL_SP
            // 中文功能字（符号 / 换行 / 搜索）比数字小一档，与参考图一致。
            key.kind != SymbolPadKind.COMMIT -> SymbolPadView.FUNCTION_SP
            key.text.length == 1 && key.text[0].isDigit() -> SymbolPadView.LABEL_SP
            else -> SymbolPadView.SYMBOL_SP
        }
        NumberPadPainter.drawCentered(
            canvas = canvas,
            label = label,
            box = visual,
            sizeSp = sizeSp,
            textColor = textColor,
            bold = false,
            density = density,
            scaledDensity = scaledDensity,
        )
    }

    /**
     * 底部分类栏：字形 + 选中圆底。
     *
     * 未选中的图标用 `off_key_text_color`（略淡的墨色），选中的用主墨色并加一层淡圆底，
     * 与参考图「未选中只有字形、选中项有淡灰圆」一致；圆底是键盘底色与墨色的 7% 混合，
     * 深浅主题都跟着底走。
     */
    private fun drawCategoryBar(
        canvas: Canvas,
        geometry: SymbolPadGeometry,
        page: SymbolPadPage,
        pressed: SymbolPadHit?,
        ink: Int,
        controlInk: Int,
        pressedColor: Int,
        plateColor: Int,
        density: Float,
        scaledDensity: Float,
    ) {
        val cells = geometry.barCells(page.categoryBar.size)
        page.categoryBar.forEachIndexed { index, key ->
            val box = cells.getOrNull(index) ?: return@forEachIndexed
            val selected = key.kind != SymbolPadKind.LETTERS && key.text == page.selectedCategoryId
            val isPressed = pressed == SymbolPadHit(SymbolPadZone.BAR, index)
            val radius = minOf(box.width * .44f, box.height * .36f)
            if (selected || isPressed) {
                paint.style = Paint.Style.FILL
                paint.color = if (isPressed) pressedColor else plateColor
                canvas.drawCircle(box.centerX, box.centerY, radius, paint)
            }
            // 选中项用主墨色、其余淡一档；箭头与时钟本来就是线稿，颜色跟着同一档走。
            val color = if (selected) ink else controlInk
            when (key.kind) {
                SymbolPadKind.LETTERS -> ReferenceBackIcon.draw(
                    canvas = canvas,
                    cx = box.centerX,
                    cy = box.centerY,
                    width = minOf(
                        SymbolPadView.BAR_BACK_DP * density,
                        box.width * .45f,
                        box.height * .5f,
                    ),
                    color = color,
                )
                SymbolPadKind.RECENT -> drawClock(
                    canvas = canvas,
                    cx = box.centerX,
                    cy = box.centerY,
                    diameter = minOf(
                        SymbolPadView.CLOCK_DP * density,
                        box.width * .52f,
                        box.height * .46f,
                    ),
                    color = color,
                    density = density,
                )
                else -> drawGlyph(
                    canvas = canvas,
                    label = key.label,
                    box = box,
                    color = color,
                    scaledDensity = scaledDensity,
                )
            }
        }
    }

    /** 二级胶囊条：一条淡色圆角条 + 每屏一个字形，当前屏与按下态各有一层圆角底。 */
    private fun drawScreens(
        canvas: Canvas,
        geometry: SymbolPadGeometry,
        page: SymbolPadPage,
        pressed: SymbolPadHit?,
        keyColor: Int,
        pressedColor: Int,
        ink: Int,
        controlInk: Int,
        pillColor: Int,
        scaledDensity: Float,
    ) {
        val chips = geometry.screenChips(page)
        val pill = geometry.screenChipPill(page) ?: return
        val first = chips.first()
        val corner = first.height / 2f
        paint.style = Paint.Style.FILL
        paint.color = pillColor
        canvas.drawRoundRect(
            RectF(pill.left, pill.top, pill.right, pill.bottom),
            corner,
            corner,
            paint,
        )
        page.screens.forEachIndexed { index, key ->
            val box = chips.getOrNull(index) ?: return@forEachIndexed
            val selected = key.text.toIntOrNull() == page.screenIndex
            val isPressed = pressed == SymbolPadHit(SymbolPadZone.SUBMENU, index)
            if (selected || isPressed) {
                paint.color = if (isPressed) pressedColor else keyColor
                canvas.drawRoundRect(
                    RectF(box.left, box.top, box.right, box.bottom),
                    corner,
                    corner,
                    paint,
                )
            }
            drawGlyph(
                canvas = canvas,
                label = key.label,
                box = box,
                color = if (selected) ink else controlInk,
                scaledDensity = scaledDensity,
                sizeSp = SymbolPadView.CHIP_SP,
            )
        }
    }

    /**
     * 画一个分类字形：单行直接居中，`\n` 分成两行的小图标（`+×/÷`、`$¥/€`、`一二/三`）。
     *
     * 两行图标每行小一号，两行合起来的高度与单行字形的墨高相当——参考图里 `$¥€` 那枚正是
     * 这样叠的。
     */
    private fun drawGlyph(
        canvas: Canvas,
        label: String,
        box: NumberPadBox,
        color: Int,
        scaledDensity: Float,
        sizeSp: Float = SymbolPadView.ICON_SP,
    ) {
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.typeface = Typeface.DEFAULT
        paint.textAlign = Paint.Align.CENTER
        val lines = label.split('\n')
        // 两行小图标每行用更小的字号，单行图标用整格字号；两者都按格宽兜底缩放。
        var size = (if (lines.size > 1) SymbolPadView.ICON_STACK_SP else sizeSp) * scaledDensity
        paint.textSize = size
        val widest = lines.maxOf { paint.measureText(it) }
        val available = box.width * .86f
        if (widest > available && widest > 0f) {
            size *= available / widest
            paint.textSize = size
        }
        val baseline = (paint.ascent() + paint.descent()) / 2f
        if (lines.size <= 1) {
            canvas.drawText(label, box.centerX, box.centerY - baseline, paint)
            return
        }
        val linePitch = size * 1.05f
        val firstBaseline = box.centerY - linePitch * (lines.size - 1) / 2f
        lines.forEachIndexed { index, line ->
            canvas.drawText(line, box.centerX, firstBaseline + index * linePitch - baseline, paint)
        }
    }

    /** 线稿时钟：外圈 + 时针（12 点）与分针（9 点），不依赖系统 emoji 字体。 */
    private fun drawClock(canvas: Canvas, cx: Float, cy: Float, diameter: Float, color: Int, density: Float) {
        if (diameter <= 0f) return
        val radius = diameter / 2f
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = color
        paint.strokeWidth = (1.2f * density).coerceAtLeast(1f)
        canvas.drawCircle(cx, cy, (radius - paint.strokeWidth / 2f).coerceAtLeast(0f), paint)
        paint.strokeWidth = (1.4f * density).coerceAtLeast(1f)
        canvas.drawLine(cx, cy, cx, cy - radius * .52f, paint)
        canvas.drawLine(cx, cy, cx - radius * .46f, cy, paint)
    }

    /** 上下两行的键帽文字（`12/34`）：每行在自己的半格里居中，参考图就是这样画的。 */
    private fun drawStacked(
        canvas: Canvas,
        top: String,
        bottom: String,
        box: RectF,
        sizeSp: Float,
        textColor: Int,
        bold: Boolean,
        scaledDensity: Float,
    ) {
        paint.style = Paint.Style.FILL
        paint.color = textColor
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.textAlign = Paint.Align.CENTER
        val size = sizeSp * scaledDensity
        paint.textSize = size
        // 两行靠得比单倍行距紧：参考图的两行合起来约 49 px，行距约 0.8 倍字高。
        val lineHeight = (box.height() / 2f).coerceAtMost(size * .8f)
        val offset = (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(top, box.centerX(), box.centerY() - lineHeight / 2f - offset, paint)
        canvas.drawText(bottom, box.centerX(), box.centerY() + lineHeight / 2f - offset, paint)
    }
}
