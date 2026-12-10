// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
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
 *  - DETAIL 三行符号 + 一条固定格距、可横向滚动的分类栏，选中多屏分类时该格就地展开成
 *    屏位胶囊并把右侧分类右推（微信 4.0.1 的形态）。
 *
 * 两档字重是硬约束（用户特别提过「不要同一面板有的粗有的细」），两档的**尺寸口径是墨迹**
 * 而不是字号（微信 4.0.1 的底栏图标是手绘图标，不是同一号字，所以 `中 32×38`、`ǎ 21×39`、
 * `Ω 25×37` 的墨迹高几乎一样）：
 *  - 内容键帽：一档字号 [DETAIL_SYMBOL_SP] + 一档统一描边 [DETAIL_STROKE_DP]，近黑
 *    [key_text_color]，整行全高墨迹 34 px（`123`、`⌫` 也是这一档，微信这一档就是「小而粗、
 *    近黑」）；
 *  - 底栏图标：一律按**墨迹高** [ICON_INK_DP] 归一（大而细），颜色是把主题墨色混进主题底色
 *    得到的浅灰 [SymbolPadSpec.BAR_INK_BLEND]；两行小图标整簇墨迹 [STACK_INK_DP]、行距
 *    [STACK_LINE_PITCH_DP]（每行 = 整簇 − 行距）；不加粗、不做 faux-bold。
 *
 * 归一按墨迹高、不按字宽：宽字形（`中` / `あ`）不会被压窄，窄字形（`ǎ`）也不会被拉高。
 *
 * 输入全部复用既有通道：字符走 `text:` 智能提交，删除走 `KEYCODE_DEL`，空格/回车走各自
 * 键码，长按回车换行走 `line_break`。
 */
class SymbolPadView(context: Context) : View(context) {
    /** 当前页：HOME 或 DETAIL。 */
    var page: SymbolPadPage = SymbolPadSpec.HOME
        set(value) {
            field = value
            pressed = null
            clampScroll()
            ensureBarVisible()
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

    /** DETAIL 屏位胶囊：切到该屏。 */
    var onScreen: (Int) -> Unit = {}

    /** 屏位胶囊展开/收起：`true` 展开，`false` 收起。 */
    var onToggleScreens: (Boolean) -> Unit = {}

    /** 内容区左右滑动切相邻分类：`true` 是下一类（向左滑）。 */
    var onSwipeCategory: (Boolean) -> Unit = {}

    /** 长按回车是否换行（与 26 键共用同一个开关）。 */
    var holdReturnLineBreak: Boolean = true

    private val density = resources.displayMetrics.density
    private var cachedGeometry: SymbolPadGeometry? = null

    /**
     * 键盘内容视图被主题侧边距内缩的宽度（px，左右各一份）。
     *
     * 由窗口按 `theme.style.keyboardPadding` 传入；几何从 26 键边距里扣掉它，可见左右边距
     * 才能与字母页对齐。
     */
    var edgeInsetPx: Int = 0
        set(value) {
            if (field == value) return
            field = value
            cachedGeometry = null
            clampScroll()
            invalidate()
        }

    /** 分类栏的横向滚动量（px）。固定格距排不下整行时才有值。 */
    private var barScroll = 0f

    private var pressed: SymbolPadHit? = null
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var longHandled = false
    private var repeatStart = 0L
    private var activePointer = -1
    private var barScrolling = false
    private var barLastX = 0f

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
        contentDescription = "符号键盘。点符号上屏；底栏左右滑动查看全部分类，选中有多屏的分类自动展开屏位条。"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedGeometry = SymbolPadGeometry(w.toFloat(), h.toFloat(), density, edgeInsetPx.toFloat())
        clampScroll()
        ensureBarVisible()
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

    private fun clampScroll() {
        val g = currentGeometry() ?: return
        barScroll = barScroll.coerceIn(0f, g.barMaxScroll(page))
    }

    /** 切分类/展开胶囊后，把当前分类（或胶囊）滚进可视区：右侧分类被右推时跟着走。 */
    private fun ensureBarVisible() {
        val g = currentGeometry() ?: return
        val layout = g.barLayout(page, 0f)
        val box = layout.pill
            ?: layout.items.firstOrNull {
                it.screenIndex < 0 && it.key.text == page.selectedCategoryId
            }?.box
            ?: return
        if (box.right - barScroll > width - g.edge) barScroll = box.right - (width - g.edge)
        if (box.left - barScroll < g.edge) barScroll = box.left - g.edge
        clampScroll()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val g = currentGeometry() ?: return
        SymbolPadPainter.draw(
            canvas = canvas,
            geometry = g,
            page = page,
            pressed = pressed,
            barScroll = barScroll,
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
                barScrolling = false
                barLastX = event.x
                pressed = g.hit(page, event.x, event.y, barScroll)
                if (pressed?.zone == SymbolPadZone.CONTENT) {
                    when (keyAt(pressed)?.kind) {
                        SymbolPadKind.DELETE -> {
                            repeatStart = SystemClock.uptimeMillis()
                            postDelayed(deleteRepeat, LONG_PRESS_MS)
                        }
                        SymbolPadKind.ENTER -> if (holdReturnLineBreak) postDelayed(enterHold, LONG_PRESS_MS)
                        else -> Unit
                    }
                }
                feedback(pressed, press = true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.findPointerIndex(activePointer) < 0) return true
                val slop = DRAG_SLOP_DP * density
                val inBar = pressed?.zone != SymbolPadZone.CONTENT && downY >= g.contentHeight(page)
                if (inBar) {
                    if (!barScrolling && abs(event.x - downX) > slop) {
                        barScrolling = true
                        pressed = null
                        removeCallbacks(deleteRepeat)
                        removeCallbacks(enterHold)
                        invalidate()
                    }
                    if (barScrolling) {
                        val max = g.barMaxScroll(page)
                        barScroll = (barScroll - (event.x - barLastX)).coerceIn(0f, max)
                        barLastX = event.x
                        invalidate()
                    }
                } else if (!moved && (abs(event.x - downX) > slop || abs(event.y - downY) > slop)) {
                    moved = true
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (barScrolling) {
                    barScrolling = false
                    finish()
                    return true
                }
                val hit = pressed
                val dx = event.x - downX
                val dy = event.y - downY
                val swipeSlop = SWIPE_DP * density
                val swiped = abs(dx) >= swipeSlop && abs(dy) < abs(dx) * .6f
                if (swiped && page.isDetail) {
                    // 内容区左右滑动换分类；HOME 没有相邻页，滑动等于取消。
                    onSwipeCategory(dx < 0f)
                } else if (hit != null && !moved && !longHandled) {
                    activate(hit)
                }
                finish()
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                barScrolling = false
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
            SymbolPadZone.SUBMENU -> activateScreen(hit.index)
            SymbolPadZone.BAR -> activateBar(key)
            SymbolPadZone.CONTENT -> activateContent(key)
        }
    }

    /**
     * 屏位胶囊：点别的屏切过去；点**当前屏**那一枚收起胶囊（微信里该格被胶囊取代，
     * 这就是「再次点当前分类收起」的手动收起入口）。
     */
    private fun activateScreen(index: Int) {
        if (index == page.screenIndex) {
            onToggleScreens(false)
        } else if (index in page.screens.indices) {
            onScreen(index)
        }
    }

    private fun activateBar(key: SymbolPadKey) {
        when (key.kind) {
            SymbolPadKind.LETTERS -> onLetters()
            SymbolPadKind.CATEGORY, SymbolPadKind.RECENT -> {
                if (key.text == page.selectedCategoryId) {
                    // 已选中但胶囊是收起的：再点一次重新展开；单屏分类没有可展开的内容。
                    if (page.screenCount > 1 && page.screens.isEmpty()) onToggleScreens(true)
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
         * HOME 混合页内容键帽的字号（DETAIL 不用这一档，见 [DETAIL_SYMBOL_SP]）。
         *
         * 数字、符号、`123`、`⌫` 全部用这一档，颜色也统一 `key_text_color`。微信 4.0.1 详细
         * 符号页那一档实测墨迹 34 px（约 11.3 dp），比这一档小得多——所以两页的字号不同：
         * HOME 保持原样，DETAIL 另起一档。
         */
        const val SYMBOL_SP = 19f

        /**
         * DETAIL 详细符号页内容键帽的唯一一档字号。
         *
         * 微信 4.0.1 内容区一行的**全高墨迹**（`【` `】` `|` 这类顶满字身的标点）实测 34 px、
         * 笔画 5–6 px：这一档是「小而粗、近黑」。19 sp 时 `【` 的几何墨迹 53 px，偏大 19 px；
         * 目标几何墨迹 = 34 − [DETAIL_STROKE_DP] 的描边（上下各 1 px），按 53 / 32 折回取
         * 11.5 sp（11.5 × 3 = 34.5 px 字身）。
         *
         * 这一档**不按墨迹归一**：内容区的标点本来就有高有矮（`，` 天生比 `【` 小），
         * 微信也是同一号字，归一反而会把逗号吹成方块。
         */
        const val DETAIL_SYMBOL_SP = 11.5f

        /**
         * DETAIL 内容字形的描边宽度（dp，2 px）。
         *
         * 本机的 CJK 回退字体在 34 px 字身下笔画只有约 3 px，而微信那一档是 5–6 px；
         * `Typeface.DEFAULT_BOLD` 对回退字体不生效（量过仍是 3 px），所以用统一描边把笔画
         * 加粗到 5 px。整面板一个值，不会有的粗有的细。
         */
        const val DETAIL_STROKE_DP = 2f / 3f

        /** HOME 数字键的主字号；DETAIL 不用这一档。 */
        const val LABEL_SP = 20f

        /** HOME 中文功能字（`符号` / 空格 / `换行`）的字号；DETAIL 不用这一档。 */
        const val FUNCTION_SP = 15f

        /** HOME 分类/功能键的辅字号。 */
        const val COMPACT_SP = 15f

        /** HOME 「12/34」上下两行各自的字号。 */
        const val STACKED_SP = 11f

        /** HOME 表情键里空心圆脸的直径。 */
        const val EMOJI_DP = 18f

        /** HOME 回字母页箭头的标称宽度。 */
        const val BACK_ARROW_DP = 12f

        /**
         * 底栏单行分类图标的**墨迹高度**（dp）：微信实测 `中` 38、`英` 37、`ǎ` 39、`あ` 36、
         * `Ω` 37 px，取 38 px（12.67 dp）。
         *
         * 底栏是第二档「大而细、浅灰」：按墨迹高归一，不是按字号——同一个字号下 `中` 的墨迹
         * 是 `Ω` 的 1.3 倍，照字号给就会有的高有的矮。
         */
        const val ICON_INK_DP = 38f / 3f

        /**
         * 底栏两行小图标（`{ }`/`《 》`、`$ ¥`/`£ €`、`+ =`/`× ÷`、`一 二`/`三 四`）的
         * **两行之间**的基线行距（dp）：微信实测整簇 38–42 px、每行墨迹约 17 px，
         * 39 − 17 = 22 px（7.33 dp）。
         */
        const val STACK_LINE_PITCH_DP = 22f / 3f

        /**
         * 底栏两行小图标的**整簇墨迹高度**（dp）：微信实测 38–42 px。
         *
         * 取的是**几何**墨迹（41 px）：底栏是浅灰细笔画，抗锯齿把最外一圈冲淡，截图上按
         * 阈值量到的是 38–40 px（与微信同档）；行距 22 px 时每行墨迹 = 41 − 22 = 19 px，
         * 截图上量到 16–17 px。
         */
        const val STACK_INK_DP = 41f / 3f

        /** 底栏「最近使用」的线稿时钟直径（dp）：微信实测 44 × 44 px。 */
        const val CLOCK_DP = 44f / 3f

        /**
         * 底栏返回箭头的**标称**宽度（dp）。
         *
         * [ReferenceBackIcon] 以 40 unit 为标称宽、笔画 0.125 宽度，实际墨迹 = 标称 + 笔画，
         * 所以 36 px 折出 40.5 × 26 px 的线稿，与 44 px 的时钟同档（原来 45 px 折出 51 × 32）。
         */
        const val BAR_BACK_DP = 12f

        /** 底栏选中态圆底直径（dp）：微信实测 76–80 px，取 78 px。 */
        const val PLATE_DP = 26f

        /** 空态提示的字号。 */
        const val HINT_SP = 15f

        private const val LONG_PRESS_MS = 450L

        /** 拖过这么多像素就算滑动/滚动（取消本次点按）。 */
        private const val DRAG_SLOP_DP = 6f

        /** 横向滑过这么多像素、且明显比纵向长，才算换分类手势。 */
        private const val SWIPE_DP = 36f

        private const val FALLBACK_KEY: Int = 0xF4F5F7
        private const val FALLBACK_PRESSED = 0xFFB9C4D2.toInt()
        private const val FALLBACK_OFF = 0xFFDCDEE3.toInt()
        private const val FALLBACK_INK = 0xFF222222.toInt()
        private const val FALLBACK_OFF_INK = 0xFF666770.toInt()
        private const val FALLBACK_BACK = 0xFFEDEEF1.toInt()

        /** 分类栏选中圆底的混色比例：参考图底 225 → 圆底 203，约 10% 墨色。 */
        internal const val PLATE_BLEND = 0.10f

        /** 屏位胶囊条底色的混色比例。 */
        internal const val PILL_BLEND = 0.08f
    }
}

/**
 * 符号页的唯一画法。
 *
 * 键帽圆角、行缝与左右边距全部来自 [SymbolPadGeometry]（26 键同一套）；DETAIL 的内容键帽
 * 只用一档字号/颜色，底栏图标用另一档（更大 + 更浅），面板里不再出现第三种粗细。
 */
internal object SymbolPadPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** [inkOf] 复用的墨迹盒：每次量完立刻读，不要跨调用持有。 */
    private val inkRect = Rect()

    /** 探针字号：墨迹随字号线性变化，量一次探针就能解出目标墨迹高对应的字号。 */
    private const val PROBE_SIZE = 100f

    /** 内容字形与键帽边缘之间至少留出的宽度（dp），与九宫格 `drawCentered` 同一口径。 */
    private const val LABEL_INSET_DP = 8f

    fun draw(
        canvas: Canvas,
        geometry: SymbolPadGeometry,
        page: SymbolPadPage,
        pressed: SymbolPadHit?,
        barScroll: Float,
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
                drawKey(
                    canvas = canvas,
                    box = box,
                    key = key,
                    detail = page.isDetail,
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
            barScroll = barScroll,
            ink = ink,
            // 底栏是第二档「浅灰」：主题墨色混进主题底色，不是写死 #606166，也不读
            // off_key_text_color（主题给的那支在本机近乎黑，和微信差着一档）。
            controlInk = SymbolPadSpec.barInk(ink, backdropColor),
            pressedColor = pressedColor,
            plateColor = ColorUtils.blendARGB(backdropColor, ink, SymbolPadView.PLATE_BLEND),
            pillColor = ColorUtils.blendARGB(backdropColor, ink, SymbolPadView.PILL_BLEND),
            density = density,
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
        detail: Boolean,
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
        // 几何给出的矩形就是键帽可见范围：列间缝已经算在 [SymbolPadGeometry.row] 里。
        val visual = RectF(box.left, box.top, box.right, box.bottom)
        if (visual.width() <= 0f || visual.height() <= 0f) return
        val corner = SymbolPadGeometry.CORNER_DP * density
        paint.style = Paint.Style.FILL
        paint.color = when {
            pressed -> pressedColor
            function -> controlColor
            // 空格与数字/符号一样是白键帽（26 键空格也是白键）。
            else -> keyColor
        }
        canvas.drawRoundRect(visual, corner, corner, paint)
        // DETAIL 的内容键帽只有一档：背景是否灰不看，字形一律主墨色（`123`、`⌫` 也是）。
        val textColor = if (detail) ink else if (function) controlInk else ink
        when (key.kind) {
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
        // HOME 的「12/34」按参考图画成上下两行；DETAIL 的「123」是单行数字键。
        if (key.kind == SymbolPadKind.NUMBERS && key.label == "12/34") {
            drawStacked(
                canvas = canvas,
                top = "12",
                bottom = "34",
                box = visual,
                sizeSp = SymbolPadView.STACKED_SP,
                textColor = textColor,
                scaledDensity = scaledDensity,
            )
            return
        }
        if (detail) {
            drawDetailLabel(
                canvas = canvas,
                label = label,
                box = visual,
                sizeSp = SymbolPadView.DETAIL_SYMBOL_SP,
                color = textColor,
                density = density,
                scaledDensity = scaledDensity,
            )
            return
        }
        val sizeSp = when {
            key.kind == SymbolPadKind.SPACE -> SymbolPadView.COMPACT_SP + 2f
            key.kind == SymbolPadKind.DELETE -> SymbolPadView.SYMBOL_SP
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
     * DETAIL 内容键上的字形：一档字号 + 一档笔画。
     *
     * 微信这一档是**小而粗、近黑**：墨迹 34 px 配 5–6 px 笔画，而本机的 CJK 回退字体在
     * 34.5 px 字身下的笔画只有 3 px（`Typeface.DEFAULT_BOLD` 对回退字体不生效，`【` 仍是 3 px）。
     * 所以这里用 [SymbolPadView.DETAIL_STROKE_DP] 的描边把笔画**统一**加粗 2 px：整面板所有
     * 内容字形一起变粗，不会出现「这个粗那个细」；底栏那一档不加，两档因此分明。
     *
     * 放不下时按宽度等比回缩（`LABEL_INSET_DP` 与九宫格同一口径），绝不溢出键外、不拉宽。
     */
    private fun drawDetailLabel(
        canvas: Canvas,
        label: String,
        box: RectF,
        sizeSp: Float,
        color: Int,
        density: Float,
        scaledDensity: Float,
    ) {
        paint.color = color
        paint.typeface = Typeface.DEFAULT
        paint.textAlign = Paint.Align.CENTER
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = SymbolPadView.DETAIL_STROKE_DP * density
        paint.style = Paint.Style.FILL_AND_STROKE
        var size = sizeSp * scaledDensity
        paint.textSize = size
        val available = box.width() - LABEL_INSET_DP * density
        if (available > 0f) {
            val measured = paint.measureText(label)
            if (measured > available) {
                size *= available / measured
                paint.textSize = size
            }
        }
        canvas.drawText(
            label,
            box.centerX(),
            box.centerY() - (paint.ascent() + paint.descent()) / 2f,
            paint,
        )
        paint.style = Paint.Style.FILL
    }

    /**
     * 底部分类栏：字形 + 选中圆底，选中的多屏分类就地展开成胶囊。
     *
     * 未选中的图标一律用「二档浅灰」（[SymbolPadSpec.barInk]：主题墨色混进主题底色），尺寸
     * 按墨迹高归一；选中的用主墨色并加一层淡圆底（直径 [SymbolPadView.PLATE_DP]）；
     * 胶囊里的当前屏近黑、其余屏浅灰。
     */
    private fun drawCategoryBar(
        canvas: Canvas,
        geometry: SymbolPadGeometry,
        page: SymbolPadPage,
        pressed: SymbolPadHit?,
        barScroll: Float,
        ink: Int,
        controlInk: Int,
        pressedColor: Int,
        plateColor: Int,
        pillColor: Int,
        density: Float,
    ) {
        val layout = geometry.barLayout(page, barScroll)
        val pill = layout.pill
        if (pill != null) {
            paint.style = Paint.Style.FILL
            paint.color = pillColor
            val radius = pill.height / 2f
            canvas.drawRoundRect(
                RectF(pill.left, pill.top, pill.right, pill.bottom),
                radius,
                radius,
                paint,
            )
        }
        layout.items.forEach { item ->
            val box = item.box
            val screen = item.screenIndex >= 0
            val selected = if (screen) {
                item.screenIndex == page.screenIndex
            } else {
                item.key.kind != SymbolPadKind.LETTERS && item.key.text == page.selectedCategoryId
            }
            val isPressed = if (screen) {
                pressed == SymbolPadHit(SymbolPadZone.SUBMENU, item.screenIndex)
            } else {
                pressed == SymbolPadHit(SymbolPadZone.BAR, item.barIndex)
            }
            if ((selected && !screen) || isPressed) {
                paint.style = Paint.Style.FILL
                paint.color = if (isPressed) pressedColor else plateColor
                canvas.drawCircle(
                    box.centerX,
                    box.centerY,
                    // 微信实测 76–80 px；给一个固定直径，别跟着格的宽高比漂。
                    minOf(
                        SymbolPadView.PLATE_DP * density / 2f,
                        box.width * .45f,
                        box.height * .45f,
                    ),
                    paint,
                )
            }
            val color = if (selected) ink else controlInk
            when (item.key.kind) {
                SymbolPadKind.LETTERS -> ReferenceBackIcon.draw(
                    canvas = canvas,
                    cx = box.centerX,
                    cy = box.centerY,
                    width = minOf(
                        SymbolPadView.BAR_BACK_DP * density,
                        box.width * .5f,
                        box.height * .42f,
                    ),
                    color = color,
                )
                SymbolPadKind.RECENT -> drawClock(
                    canvas = canvas,
                    cx = box.centerX,
                    cy = box.centerY,
                    diameter = minOf(
                        SymbolPadView.CLOCK_DP * density,
                        box.width * .5f,
                        box.height * .4f,
                    ),
                    color = color,
                    density = density,
                )
                else -> drawGlyph(
                    canvas = canvas,
                    label = item.key.label,
                    box = box,
                    color = color,
                    density = density,
                )
            }
        }
    }

    /**
     * 画一个分类字形：单行直接居中，`\n` 分成两行（微信那套 2×2 小图标）。
     *
     * 尺寸口径是**墨迹**不是字号：单行归一到一个字形的墨迹高 [SymbolPadView.ICON_INK_DP]
     * （所以 `中`、`ǎ`、`Ω` 的墨迹高一样，不会有的高有的矮）；两行图标整簇归一到
     * [SymbolPadView.STACK_INK_DP]、行距 [SymbolPadView.STACK_LINE_PITCH_DP]，两行共用
     * 一个字号——**同一簇里不会一行粗一行细**。宽度只做等比回缩（放不下才缩），绝不拉宽。
     */
    private fun drawGlyph(
        canvas: Canvas,
        label: String,
        box: NumberPadBox,
        color: Int,
        density: Float,
    ) {
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.typeface = Typeface.DEFAULT
        paint.textAlign = Paint.Align.CENTER
        val lines = label.split('\n')
        val available = box.width * .86f
        if (lines.size <= 1) {
            var size = singleLineSize(label, SymbolPadView.ICON_INK_DP * density)
            paint.textSize = size
            val widest = paint.measureText(label)
            if (widest > available && widest > 0f) size *= available / widest
            val ink = inkOf(label, size)
            canvas.drawText(label, box.centerX, box.centerY - (ink.top + ink.bottom) / 2f, paint)
            return
        }
        val pitch = SymbolPadView.STACK_LINE_PITCH_DP * density
        var size = stackSize(lines, pitch, SymbolPadView.STACK_INK_DP * density)
        paint.textSize = size
        val widest = lines.maxOf { paint.measureText(it) }
        if (widest > available && widest > 0f) size *= available / widest
        var ascent = 0f
        var descent = 0f
        lines.forEach { line ->
            val ink = inkOf(line, size)
            ascent = maxOf(ascent, -ink.top.toFloat())
            descent = maxOf(descent, ink.bottom.toFloat())
        }
        // 把两行墨迹的上下界居中：上行顶到 `first − ascent`，下行底到 `first + 行距 + descent`。
        val first = box.centerY - (pitch + descent - ascent) / 2f
        lines.forEachIndexed { index, line ->
            canvas.drawText(line, box.centerX, first + index * pitch, paint)
        }
    }

    /** 量一行字形在 [size] 字号下的墨迹盒（int px）；返回值是共享的，读完马上用。 */
    private fun inkOf(label: String, size: Float): Rect {
        paint.textSize = size
        paint.getTextBounds(label, 0, label.length, inkRect)
        return inkRect
    }

    /** 单行字号：把这一行字形的墨迹高缩到 [targetInk]（px）。 */
    private fun singleLineSize(label: String, targetInk: Float): Float {
        val ink = inkOf(label, PROBE_SIZE)
        val height = ink.height()
        return if (height <= 0) PROBE_SIZE else PROBE_SIZE * targetInk / height
    }

    /** 两行图标共用的字号：整簇墨迹（上行 ascent + [pitch] + 下行 descent）缩到 [targetInk]。 */
    private fun stackSize(lines: List<String>, pitch: Float, targetInk: Float): Float {
        var ascent = 0f
        var descent = 0f
        lines.forEach { line ->
            val ink = inkOf(line, PROBE_SIZE)
            ascent = maxOf(ascent, -ink.top.toFloat())
            descent = maxOf(descent, ink.bottom.toFloat())
        }
        val unit = (ascent + descent) / PROBE_SIZE
        val room = targetInk - pitch
        return if (unit <= 0f || room <= 0f) PROBE_SIZE else room / unit
    }

    /** 线稿时钟：外圈 + 时针（12 点）与分针（3 点），不依赖系统 emoji 字体。 */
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
        canvas.drawLine(cx, cy, cx + radius * .42f, cy, paint)
    }

    /** 上下两行的键帽文字（HOME 的 `12/34`）。 */
    private fun drawStacked(
        canvas: Canvas,
        top: String,
        bottom: String,
        box: RectF,
        sizeSp: Float,
        textColor: Int,
        scaledDensity: Float,
    ) {
        paint.style = Paint.Style.FILL
        paint.color = textColor
        paint.typeface = Typeface.DEFAULT
        paint.textAlign = Paint.Align.CENTER
        val size = sizeSp * scaledDensity
        paint.textSize = size
        val lineHeight = (box.height() / 2f).coerceAtMost(size * .8f)
        val offset = (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(top, box.centerX(), box.centerY() - lineHeight / 2f - offset, paint)
        canvas.drawText(bottom, box.centerX(), box.centerY() + lineHeight / 2f - offset, paint)
    }
}
