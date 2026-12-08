// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 全键盘 123 打开的数字页形态。
 *
 * 两页高度相同、只换形态：`row` 是主题里既有的横排十列数字页，`t9` 是九宫格样式
 * （3x4 数字格，功能键 ABC/#+=/空格/回车 排在右侧竖列）。九宫格样式页由主题里的两个
 * preset 键盘承载；主题里没有这两页时一律回退横排页。
 *
 * **默认形态是 [STYLE_T9]**（[DEFAULT_STYLE]）：26 键按 123 打开的是专用数字面板
 * （[NumberPadWindow]）。这个默认只由 [SmartInputPrefs.numberPageStyle] 的「键不存在」
 * 分支落地；[style] 本身仍是纯规范化函数，把 null/未知值读成横排页，供只做解析的调用方
 * 与单测使用。
 *
 * **「0 在下面」是面板唯一的版式**：数字格末行固定 `. 0 ⌫`，0 正好在 8 的正下方。
 * [zero] 只决定用哪一页九宫格主题页（`number_t9_bottom` / `number_t9_right`），两页解析
 * 出来的面板内容等价，所以设置里的「数字页的 0」不再是版式开关。
 *
 * 纯字符串与集合运算，不碰 Android，可以直接单测。
 */
object NumberPageLayout {
    const val STYLE_ROW = "row"
    const val STYLE_T9 = "t9"

    /**
     * 用户从没选过数字页形态时的默认：九宫格样式的专用数字面板。
     *
     * 放在这里而不是写死在 [SmartInputPrefs] 里，是为了让「默认值是哪个」只有一处定义，
     * 设置页文案与偏好读取都引用它。
     */
    const val DEFAULT_STYLE = STYLE_T9

    const val ZERO_RIGHT = "right"
    const val ZERO_BOTTOM = "bottom"

    /** 横排十列数字页，主题里一直存在。 */
    const val ROW_KEYBOARD = "number"

    /** 九宫格样式数字页（主题页名；面板版式两边一致）。 */
    const val T9_RIGHT_KEYBOARD = "number_t9_right"

    /** 九宫格样式数字页（主题页名；面板版式两边一致，0 都在 8 的正下方）。 */
    const val T9_BOTTOM_KEYBOARD = "number_t9_bottom"

    fun style(value: String?): String = if (value == STYLE_T9) STYLE_T9 else STYLE_ROW

    /**
     * 规范化「0 的位置」这个历史偏好。
     *
     * `bottom`（0 在下面）是现行默认；`right` 只是老版本留下的值，仍然认得，但它只影响
     * 选哪一页主题页，不改变面板版式。null/脏值一律读成 [ZERO_BOTTOM]。
     */
    fun zero(value: String?): String = if (value == ZERO_RIGHT) ZERO_RIGHT else ZERO_BOTTOM

    /** 九宫格样式数字页对应的键盘 id。 */
    fun t9Keyboard(zero: String?): String =
        if (zero(zero) == ZERO_RIGHT) T9_RIGHT_KEYBOARD else T9_BOTTOM_KEYBOARD

    /**
     * 123 键真正要打开的键盘。
     *
     * [available] 是当前主题的 preset 键盘 id 集合：九宫格样式优先用用户选的那页，缺页时
     * 先退到另一页九宫格页（两页内容等价，面板照样打得开），两页都缺才回退横排页，
     * 这样老主题、被改过的主题副本都不会打开空键盘。
     */
    fun keyboard(style: String?, zero: String?, available: Set<String>): String {
        if (style(style) != STYLE_T9) return ROW_KEYBOARD
        val preferred = t9Keyboard(zero)
        if (preferred in available) return preferred
        val other = if (preferred == T9_BOTTOM_KEYBOARD) T9_RIGHT_KEYBOARD else T9_BOTTOM_KEYBOARD
        return if (other in available) other else ROW_KEYBOARD
    }

    /** 这个键盘 id 是不是数字页（横排或九宫格样式）。 */
    fun isNumericKeyboardId(id: String): Boolean = id in numericKeyboardIds

    /**
     * 这个 id 是不是九宫格样式的数字页。
     *
     * 这两页由专用数字面板（`NumberPadWindow`）承载：主题页仍是键位内容的来源，
     * 但屏幕上的几何是自绘的（运算符列跨行、四格高，主题网格表达不了）。
     */
    fun isT9NumberKeyboardId(id: String): Boolean =
        id == T9_RIGHT_KEYBOARD || id == T9_BOTTOM_KEYBOARD

    /** 全部数字页键盘 id；切页时的语言保持与标点条判定共用。 */
    val numericKeyboardIds: Set<String> = setOf(ROW_KEYBOARD, T9_RIGHT_KEYBOARD, T9_BOTTOM_KEYBOARD)

    /**
     * 九宫格样式数字页的数字格键帽，按 3x4 从左到右、从上到下排列。
     *
     * 前三行固定是 `1`–`9`；末行固定 `.`、`0`、`⌫`，所以 0 永远在 8 的正下方。
     * [zero] 参数只为兼容既有调用方保留，不再改变排布——两页主题页解析出的面板一致。
     */
    @Suppress("UNUSED_PARAMETER")
    fun grid(zero: String?): List<String> =
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0", "⌫")

    /**
     * 九宫格样式数字页右侧功能列自上而下的键（面板固定 ABC/#+=/空格/回车）。
     *
     * 面板把功能键从横向动作行挪到了右侧竖列，所以这里叫「列」不叫「行」；顺序仍是自上而下。
     */
    val functionColumn: List<String> = listOf("letters", "#+=", "space", "enter")
}
