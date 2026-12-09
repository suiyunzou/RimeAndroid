// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.data.theme.model.KeyActionToken
import com.liyu.data.theme.model.PresetKey
import com.liyu.data.theme.model.TextKeyboard
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 26 键 123 数字面板的键位定义。
 *
 * 形态固定为「左侧 4 格符号条 + 3x4 数字格 + 右侧 4 格功能列」：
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
 * 这份版式照抄微信输入法的数字面板（唯一依据是用户给的 1080×1018 截图）：
 * 左列 4 格符号压在**前三行**的高度上（每格 3/4 行高，仍可上下滑动换符号），
 * 第 4 行最左是回字母页的 `←`（我们把它画成功能键灰底 + 墨色箭头，**不抄微信的绿底**）；
 * 中间 3 列 × 4 行是 `1`–`9` 与末行 `符号 0 .`；右列自上而下 `⌫ / 空格 / 😊 / 换行`。
 * 微信的 `#+=`、`ABC`、`简` 三个键不再出现：符号入口在末行，字母页入口换成左下角的 `←`，
 * 语言切换仍走 26 键。
 *
 * 四行数字格压满整个正文高度（没有单独的动作行），所以每格比旧版式高得多；0 固定在
 * **8 的正下方**（末行「符号 0 .」）。这个几何主题的网格表达不了（符号列要跨三行、跨行等分），
 * 所以由 [NumberPadView] 自绘。键**内容**仍然来自主题：`preset_keyboards` 里的
 * `number_t9_right` / `number_t9_bottom` 页面给出「数字、`⌫`、`0`、`.`、空格、回车、
 * 符号入口」的键帽与提交字符，换主题、改主题副本都跟着变；主题缺页时用 [DEFAULT] 兜底，
 * 保证 123 永远打得开。
 *
 * 纯数据，不碰 Android，可以直接单测。
 */
enum class NumberPadKind {
    /** 数字格：提交 [NumberPadSlot.text] 里的那一个字符。 */
    DIGIT,

    /** 末行的 `0` / `.`：提交字符，位置由面板固定。 */
    COMMIT,

    /** 删除：走编辑器 ⌫ 通道（长按连删）。 */
    DELETE,

    /** 右列空格。 */
    SPACE,

    /** 右列表情：进表情页，键面画 [ReferenceEmojiIcon]（不用主题/系统彩色 emoji）。 */
    EMOJI,

    /** 右列回车：点按走编辑器动作，长按换行。 */
    ENTER,

    /** 末行「符号」：打开符号面板。 */
    SYMBOLS,

    /** 左下 `←`：回到 26 键字母页。 */
    LETTERS,
}

/** 面板上的一个键：分类、键帽文字、要提交的字符（仅 [NumberPadKind.DIGIT] / [NumberPadKind.COMMIT] 有）。 */
data class NumberPadSlot(
    val kind: NumberPadKind,
    val label: String,
    val text: String = "",
)

/**
 * 一页数字面板的键位内容。
 *
 * [digits] 恒为 9 个（1–9，行优先）；[bottom] 恒为 3 个，是数字格**末行**，从左到右
 * `符号`、`0`、`.`（0 因此正好在 8 的下方）；[functions] 恒为 4 个，自上而下排在右侧竖列
 * `⌫`、`空格`、`😊`、`换行`；[back] 是左下角回字母页的那一格。
 * 构造函数不做裁剪，[from] 负责规范化。
 */
data class NumberPadSpec(
    val digits: List<NumberPadSlot>,
    val bottom: List<NumberPadSlot>,
    val functions: List<NumberPadSlot>,
    val back: NumberPadSlot = NumberPadSlot(NumberPadKind.LETTERS, BACK_LABEL),
) {
    companion object {
        /** 末行符号入口的键帽文字：微信写「符号」，面板不再照抄主题里的 `#+=`。 */
        const val SYMBOLS_LABEL = "符号"

        /** 左下返回键的键帽文字；实机画矢量箭头，文字只用于读屏与预览兜底。 */
        const val BACK_LABEL = "←"

        /** 右列空格的键帽文字：固定写「空格」，不跟随简繁状态（那是 26 键空格的事）。 */
        const val SPACE_LABEL = "空格"

        /** 右列回车的默认键帽文字；编辑器有动作时由窗口换成「搜索 / 发送」等。 */
        const val ENTER_LABEL = NumberPadEnterLabel.DEFAULT

        /** 主题缺 T9 数字页时的兜底：与微信数字面板的键位一致。 */
        val DEFAULT = NumberPadSpec(
            digits = (1..9).map { NumberPadSlot(NumberPadKind.DIGIT, it.toString(), it.toString()) },
            bottom = listOf(
                NumberPadSlot(NumberPadKind.SYMBOLS, SYMBOLS_LABEL),
                NumberPadSlot(NumberPadKind.COMMIT, "0", "0"),
                NumberPadSlot(NumberPadKind.COMMIT, ".", "."),
            ),
            functions = listOf(
                NumberPadSlot(NumberPadKind.DELETE, "⌫"),
                NumberPadSlot(NumberPadKind.SPACE, SPACE_LABEL),
                NumberPadSlot(NumberPadKind.EMOJI, ""),
                NumberPadSlot(NumberPadKind.ENTER, ENTER_LABEL),
            ),
        )

        /**
         * 从主题页读一页面板。
         *
         * 只认「前 9 个是数字」这一种排法，`⌫` / `0` / `.` / 空格 / 回车 / 符号入口按语义在
         * 剩下的键里找；任何一项读不出来（老主题、被改过的主题副本、换了键序）都整体回退到
         * [DEFAULT]，不拼半页。功能键的顺序与键帽文字由面板固定（微信版式），主题只决定
         * 「这一键打什么字符」：符号入口恒写「符号」、空格恒写「空格」、回车默认「换行」、
         * 表情恒画 [ReferenceEmojiIcon]。主题多一个地球键也不会挤掉任何一格。
         */
        fun from(keyboard: TextKeyboard?, presetKeys: Map<String, PresetKey>): NumberPadSpec {
            if (keyboard == null) return DEFAULT
            val slots = keyboard.keys.mapNotNull { slotOf(it, presetKeys) }
            if (slots.size < 12) return DEFAULT
            val digits = slots.take(9)
            val digitsOk = digits.all {
                it.kind == NumberPadKind.DIGIT && it.text.length == 1 && it.text[0].isDigit()
            }
            if (!digitsOk) return DEFAULT
            val rest = slots.drop(9)
            val del = rest.firstOrNull { it.kind == NumberPadKind.DELETE } ?: return DEFAULT
            val zero = rest.firstOrNull { it.text == "0" } ?: return DEFAULT
            val dot = rest.firstOrNull { it.text == "." } ?: return DEFAULT
            val symbols = rest.firstOrNull { it.kind == NumberPadKind.SYMBOLS }
            val space = rest.firstOrNull { it.kind == NumberPadKind.SPACE }
            val enter = rest.firstOrNull { it.kind == NumberPadKind.ENTER }
            val emoji = rest.firstOrNull { it.kind == NumberPadKind.EMOJI }
            return NumberPadSpec(
                digits = digits,
                // 末行固定为「符号 0 .」：0 在 8 下方，与主题里的下标无关。
                bottom = listOf(
                    (symbols ?: DEFAULT.bottom[0]).copy(kind = NumberPadKind.SYMBOLS, label = SYMBOLS_LABEL),
                    zero.copy(kind = NumberPadKind.COMMIT),
                    dot.copy(kind = NumberPadKind.COMMIT),
                ),
                // 右列固定为「⌫ 空格 😊 换行」，自上而下与数字格逐行对齐。
                functions = listOf(
                    del.copy(label = del.label.ifEmpty { "⌫" }),
                    (space ?: DEFAULT.functions[1]).copy(kind = NumberPadKind.SPACE, label = SPACE_LABEL),
                    (emoji ?: DEFAULT.functions[2]).copy(kind = NumberPadKind.EMOJI, label = ""),
                    (enter ?: DEFAULT.functions[3]).copy(kind = NumberPadKind.ENTER, label = ENTER_LABEL),
                ),
                back = NumberPadSlot(NumberPadKind.LETTERS, BACK_LABEL),
            )
        }

        /**
         * 单个主题键 → 面板槽位。
         *
         * 具名预设键按 token 名判语义（`BackSpace`/`space`/`Return`/`Reference_symbols`/
         * `ReferenceEmoji`），地球键与读不出动作的键返回 `null`（面板自带返回路径，不复制
         * 地球键，免得数字页出现第二种切页入口）。内联动作取 `commit`/`text`。
         */
        private fun slotOf(key: TextKeyboard.TextKey, presetKeys: Map<String, PresetKey>): NumberPadSlot? {
            val token = key.click
            val inlineLabel = (token as? KeyActionToken.Inline)?.label.orEmpty()
            if (token is KeyActionToken.Inline) {
                val text = token.commit?.takeIf { it.isNotEmpty() }
                    ?: token.text?.takeIf { it.isNotEmpty() }
                    ?: return null
                val label = key.label.ifEmpty { inlineLabel.ifEmpty { text } }
                val kind = when {
                    text == "⌫" -> NumberPadKind.DELETE
                    // 单个数字是数字格；`.`/`0` 这类末行字符仍按字符提交。
                    text.length == 1 && text[0].isDigit() -> NumberPadKind.DIGIT
                    else -> NumberPadKind.COMMIT
                }
                return NumberPadSlot(kind, label, if (kind == NumberPadKind.DELETE) "" else text)
            }
            val plain = (token as? KeyActionToken.Plain)?.token ?: return null
            val preset = presetKeys[plain]
            val presetText = preset?.let { it.commit.ifEmpty { it.text } }.orEmpty()
            val label = key.label.ifEmpty { inlineLabel.ifEmpty { preset?.label.orEmpty() } }
            val name = plain.lowercase()
            return when {
                name.contains("backspace") -> NumberPadSlot(NumberPadKind.DELETE, label.ifEmpty { "⌫" })
                name == "space" || preset?.send.equals("space", ignoreCase = true) ->
                    NumberPadSlot(NumberPadKind.SPACE, label.ifEmpty { SPACE_LABEL })
                name == "return" || preset?.send.equals("Return", ignoreCase = true) ->
                    NumberPadSlot(NumberPadKind.ENTER, label.ifEmpty { ENTER_LABEL })
                name.contains("emoji") -> NumberPadSlot(NumberPadKind.EMOJI, label)
                name.contains("symbols") -> NumberPadSlot(NumberPadKind.SYMBOLS, label.ifEmpty { SYMBOLS_LABEL })
                name.contains("letters") -> NumberPadSlot(NumberPadKind.LETTERS, key.label.ifEmpty { BACK_LABEL })
                // 地球键、IME 选择、未知具名键：面板不复制，返回路径由左下的「←」承担。
                name.contains("ime") || name.contains("language") || name.contains("globe") -> null
                presetText.isNotEmpty() -> NumberPadSlot(NumberPadKind.COMMIT, label.ifEmpty { presetText }, presetText)
                else -> null
            }
        }
    }
}

/**
 * 右列回车键的文字：默认「换行」，编辑器有动作时显示「发送 / 搜索 / 前往 / 完成 / 下个 / 上个」。
 *
 * `EnterKeyDisplayDelegate` 给的是主题 `enter_labels` 的那一档：普通输入框拿到的是占位符
 * `↵`（或旧主题的 `Enter`），这类标签在微信版式里要写成「换行」；真的编辑器动作才照抄。
 * 纯函数，便于单测。
 */
object NumberPadEnterLabel {
    /** 编辑器没有动作时的键帽文字（微信面板写「换行」）。 */
    const val DEFAULT = "换行"

    /** 这些标签画矢量回车（与 26 键 KeyView 的判据一致）；其它标签（发送/搜索…）照常写字。 */
    val RETURN_GLYPHS = setOf("↵", "⏎", "⤶")

    /** 主题给的占位符也算「没有动作」：`Enter` 是 26 键默认标签，面板统一写「换行」。 */
    private const val PLACEHOLDER = "Enter"

    /** 把编辑器标签换成面板键帽文字。 */
    fun of(editorLabel: String): String = when {
        editorLabel.isEmpty() -> DEFAULT
        editorLabel in RETURN_GLYPHS -> DEFAULT
        editorLabel == PLACEHOLDER -> DEFAULT
        else -> editorLabel
    }
}

/**
 * 左侧符号竖列的滚动状态。
 *
 * 列高固定显示 [visible] 格（默认 4 格，压在**前三行**数字格的高度上、逐格等分），
 * 拖动改 [offset]（单位：格，可连续、可越界），松手吸附到最近的整数格。索引按符号总数
 * 取模，因此**永远可以回绕**：拖过最后一个符号，下面接着就是第一个，不会拖到尽头卡住。
 *
 * 默认露出的四格是 `@ % - +`（与微信数字面板一致），继续上滑依次是 `× ÷ ( ) = / : * #`。
 * 纯数据，便于单测。
 */
class OperatorRail(
    val items: List<String> = DEFAULT_SYMBOLS,
    val visible: Int = VISIBLE_CELLS,
) {
    init {
        require(items.isNotEmpty()) { "符号列不能为空" }
        require(visible > 0) { "可见格数必须为正" }
    }

    /** 当前滚动位置，单位是格；允许负数与超过 [items] 长度的值，索引时取模。 */
    var offset: Float = 0f
        private set

    /** 拖动是否已经超过「算滑动」的距离；由触控层维护。 */
    var dragging: Boolean = false

    /** 第 [cell] 格对应的符号下标（按符号总数取模，越界即回绕）。 */
    private fun wrappedIndex(cell: Int): Int = mod(floor(offset).toInt() + cell, items.size)

    /** 自上而下第 [cell] 格当前显示的符号。 */
    fun symbolAt(cell: Int): String = items[wrappedIndex(cell)]

    /** 拖动 [deltaPx]：正值表示手指上移（内容上滚），换算成格。 */
    fun dragBy(deltaPx: Float, cellHeight: Float) {
        if (cellHeight <= 0f) return
        if (!dragging) dragging = true
        offset += deltaPx / cellHeight
    }

    /** 直接跟随手指落到绝对位置（单位：格）；拖动判定由触控层负责。 */
    fun dragTo(value: Float) {
        offset = value
    }

    /** 松手吸附到最近的整数格；返回吸附后相对起始位置的格数变化。 */
    fun settle(): Int {
        val before = offset
        offset = offset.roundToInt().toFloat()
        dragging = false
        return (offset - before).roundToInt()
    }

    fun reset() {
        offset = 0f
        dragging = false
    }

    private fun mod(value: Int, size: Int): Int = ((value % size) + size) % size

    companion object {
        /** 竖列可见格数：固定 4 格（微信左列就是四格符号）。 */
        const val VISIBLE_CELLS = 4

        /** 默认符号顺序：微信数字面板露出的 `@ % - +` 在前，其余接在后面供上滑取用。 */
        val DEFAULT_SYMBOLS = listOf("@", "%", "-", "+", "×", "÷", "(", ")", "=", "/", ":", "*", "#")
    }
}

/** 面板上的一块矩形，单位由调用方决定（px）。纯数据，便于单测命中。 */
data class NumberPadBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom

    fun inset(dx: Float, dy: Float): NumberPadBox = NumberPadBox(left + dx, top + dy, right - dx, bottom - dy)
}

/**
 * 数字面板的几何。
 *
 * 行高体系：正文 = 四行数字格，**没有单独的动作行**；右侧功能列的四格与四行数字格逐行
 * 等高对齐，所以每格高度从旧版式的「(正文 − 53 dp 动作行) / 4 ≈ 38 dp」涨到
 * 「正文 / 4 ≈ 51.5 dp」——键更高，而键盘没有变高。
 *
 * 列宽按「符号列 1 : 数字 1 : 数字 1 : 数字 1 : 功能列 1」平均分配：左右两列与一格
 * 数字等宽，整行铺满面板（1 : 3 : 1）。左列符号条只占**前三行**的高度、内部四等分
 * （微信左列就是这个比例：一格 ≈ 3/4 行高），第 4 行那一格留给回字母页的 `←`。
 *
 * 纯数据，可在 JVM 单测里直接验算，不必起 Android。
 */
class NumberPadGeometry(
    val width: Float,
    val height: Float,
    private val density: Float,
) {
    val gapX: Float = GAP_X_DP * density
    val gapY: Float = GAP_Y_DP * density

    private val pad = PAD_DP * density

    /** 四行数字格的总高：正文去掉上下内边距（没有动作行要扣）。 */
    val gridHeight: Float = (height - pad * 2).coerceAtLeast(0f)

    /** 单行数字格的高度；功能列按同一行高逐行对齐。 */
    val rowHeight: Float = gridHeight / DIGIT_ROWS

    private val innerWidth = (width - pad * 2).coerceAtLeast(0f)
    private val unit = innerWidth / (RAIL_WEIGHT + DIGIT_COLUMNS + FUNCTION_WEIGHT)

    /** 左侧符号条：第 1–3 行，四格等分。 */
    val rail: NumberPadBox = NumberPadBox(pad, pad, pad + unit * RAIL_WEIGHT, pad + rowHeight * RAIL_ROWS)

    /** 符号条第 1 行可见上沿：与同一行数字格的可见上沿对齐（键帽各缩进半个行缝）。 */
    val railTop: Float = rail.top + gapY / 2f

    /** 符号条一格的高度：4 格压在 3 行的高度上（扣掉上下两个半缝后四等分）。 */
    val railCellHeight: Float = ((rail.height - gapY) / OperatorRail.VISIBLE_CELLS).coerceAtLeast(1f)

    /** 手指在列内 [y]（px）处压着第几格；列外按最近的整格算。 */
    fun railCellAt(y: Float): Int =
        ((y - railTop) / railCellHeight).toInt().coerceIn(0, OperatorRail.VISIBLE_CELLS - 1)

    /** 第 1–3 行的数字格（行优先）。 */
    val digits: List<NumberPadBox> = (0 until 9).map { index ->
        val row = index / DIGIT_COLUMNS
        val column = index % DIGIT_COLUMNS
        val left = pad + unit * (RAIL_WEIGHT + column)
        NumberPadBox(left, pad + rowHeight * row, left + unit, pad + rowHeight * (row + 1))
    }

    /** 数字格末行：从左到右 `符号` / `0` / `.`，0 因此在 8 的正下方。 */
    val bottom: List<NumberPadBox> = (0 until DIGIT_COLUMNS).map { column ->
        val left = pad + unit * (RAIL_WEIGHT + column)
        val top = pad + rowHeight * (DIGIT_ROWS - 1)
        NumberPadBox(left, top, left + unit, top + rowHeight)
    }

    /** 左下角回字母页的 `←`：与末行数字格同行同高。 */
    val back: NumberPadBox = NumberPadBox(
        pad,
        pad + rowHeight * (DIGIT_ROWS - 1),
        pad + unit * RAIL_WEIGHT,
        pad + gridHeight,
    )

    private val functionsLeft = pad + unit * (RAIL_WEIGHT + DIGIT_COLUMNS)

    /** 右侧功能列：`⌫` / 空格 / 😊 / 换行，自上而下，每格与一行数字格同高。 */
    val functions: List<NumberPadBox> = (0 until DIGIT_ROWS).map { row ->
        val top = pad + rowHeight * row
        NumberPadBox(functionsLeft, top, functionsLeft + unit, top + rowHeight)
    }

    /** 命中哪一格；落空返回 `null`。 */
    fun hit(x: Float, y: Float): NumberPadHit? {
        if (x < 0f || y < 0f || x >= width || y >= height) return null
        if (rail.contains(x, y)) {
            return NumberPadHit.Rail(railCellAt(y))
        }
        if (back.contains(x, y)) return NumberPadHit.Back
        digits.forEachIndexed { index, box -> if (box.contains(x, y)) return NumberPadHit.Digit(index) }
        bottom.forEachIndexed { index, box -> if (box.contains(x, y)) return NumberPadHit.Bottom(index) }
        functions.forEachIndexed { index, box -> if (box.contains(x, y)) return NumberPadHit.Function(index) }
        return null
    }

    companion object {
        /** 符号列相对一个数字格的宽度：与数字格等宽（1 : 3 : 1）。 */
        const val RAIL_WEIGHT = 1f

        /** 符号条只压在数字格的前三行上（微信左列的高度），第 4 行留给 `←`。 */
        const val RAIL_ROWS = 3

        /** 数字格的列数：1–9 三列，末行用同一套列。 */
        const val DIGIT_COLUMNS = 3

        /** 数字格的行数：1–9 三行 + `符号 0 .` 一行；功能列也正好四格。 */
        const val DIGIT_ROWS = 4

        /** 右侧功能列相对一个数字格的宽度：与数字格等宽，四格各占一行高。 */
        const val FUNCTION_WEIGHT = 1f

        /** 面板内边距与键间隙（dp），与主键盘参考几何同一套。 */
        const val PAD_DP = 3f
        const val GAP_X_DP = com.liyu.ime.smart.ReferenceQwertyGeometry.GAP_X
        const val GAP_Y_DP = com.liyu.ime.smart.ReferenceQwertyGeometry.GAP_Y

        /** 键帽圆角（dp）：整块面板只有一个圆角来源，实机与设置预览同值。 */
        const val CORNER_DP = 7f

        /** 拖过这么多像素才算「滑动」，否则松手按点击处理；只留去抖，按下即跟手。 */
        const val DRAG_SLOP_DP = 1f
    }
}

/** 面板命中结果。 */
sealed interface NumberPadHit {
    /** 左侧符号条：第 [cell] 格（0 是最上面一格）。 */
    data class Rail(val cell: Int) : NumberPadHit

    /** 中间 `1`–`9`：行优先下标。 */
    data class Digit(val index: Int) : NumberPadHit

    /** 末行 `符号` / `0` / `.`：从左到右 0–2。 */
    data class Bottom(val index: Int) : NumberPadHit

    /** 右侧功能列：0 `⌫` / 1 空格 / 2 😊 / 3 换行。 */
    data class Function(val index: Int) : NumberPadHit

    /** 左下角 `←`：回 26 键字母页。 */
    data object Back : NumberPadHit
}

/**
 * 数字面板的高度预算。
 *
 * 目标：**总高与 26 键数字页一致或更矮**。26 键数字页 = 正文高度（[referenceBodyPx]）
 * + 共享底栏（`footerPx`），而正文高度本身就是「三行字母 + 一行动作」。面板正文
 * 取同一个 [referenceBodyPx]，因此四行合计与 26 键数字页逐像素相同；横屏或矮屏
 * 再按面板预算往下压，绝不会把键盘顶高。
 */
object NumberPadHeight {
    /** 面板正文的最小高度（dp）；再矮就没有可点性了。 */
    const val MIN_BODY_DP = 120

    /**
     * @param referenceBodyPx 26 键正文高度（px），即 `SmartInputPrefs.referenceKeyboardHeight`
     * @param footerPx 共享底栏高度（px），0 表示没有底栏
     * @param maxPanelPx 横屏面板预算（px），0 表示不限制
     * @param minBodyPx 最小正文字号高度（px）
     */
    fun panelHeight(
        referenceBodyPx: Int,
        footerPx: Int,
        maxPanelPx: Int,
        minBodyPx: Int,
    ): Int {
        val cap = if (maxPanelPx > 0) maxPanelPx - footerPx else Int.MAX_VALUE
        // 预算连最小可点高度都不够时以预算为先，否则面板会顶出预算。
        val floor = minOf(minBodyPx, cap).coerceAtLeast(1)
        val body = referenceBodyPx.coerceAtMost(cap).coerceAtLeast(floor)
        return body + footerPx
    }

    /** 这个面板高度下读出来的正文高度。 */
    fun bodyHeight(panelPx: Int, footerPx: Int): Int = (panelPx - footerPx).coerceAtLeast(0)
}
