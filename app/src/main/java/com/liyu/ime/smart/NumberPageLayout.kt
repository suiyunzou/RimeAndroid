// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 全键盘 123 链路上的数字页。
 *
 * **入口顺序**：26 键 `123` 先打开混合数字/符号页（`SymbolPadWindow` 的首页），该页 `12/34`
 * 才进这里说的**九宫格数字面板**（[NumberPadWindow]，3×4 数字格 + 左右两列各占一格宽）。
 * 两页各自都有回字母页的入口，来回不必经过字母页。
 *
 * 九宫格版式已定死：设置里的「全键盘 123」切换项随之删除，旧偏好键 `number_page_style`
 * 读过即忽略（[SmartInputPrefs.numberPageStyle] 恒返回 [DEFAULT_STYLE]），老值不会再让用户
 * 看到横排页。
 *
 * [STYLE_ROW] 与 [ROW_KEYBOARD] 只留给两条回退路径，不再由用户选择：
 * - 主题里两页九宫格页都缺时（老主题、被改过的主题副本），切到横排页而不是空键盘；
 * - 横屏悬浮面板的 123：换 board 窗口会把悬浮面板整块 detach 掉，现有实现只能在同一窗口
 *   内切到横排页（见 `CommonKeyboardActionListener.openNumberPage`）。
 *
 * 纯字符串与集合运算，不碰 Android，可以直接单测。
 */
object NumberPageLayout {
    /** 旧横排页的偏好值：仅用于识别历史配置，读取后忽略。 */
    const val STYLE_ROW = "row"

    const val STYLE_T9 = "t9"

    /** 123 唯一采用的形态：九宫格数字面板。 */
    const val DEFAULT_STYLE = STYLE_T9

    const val ZERO_RIGHT = "right"
    const val ZERO_BOTTOM = "bottom"

    /** 横排十列数字页，主题里一直存在；只作回退，不再是可选形态。 */
    const val ROW_KEYBOARD = "number"

    /** 九宫格样式数字页（主题页名；面板版式两边一致）。 */
    const val T9_RIGHT_KEYBOARD = "number_t9_right"

    /** 九宫格样式数字页（主题页名；面板版式两边一致，0 都在 8 的正下方）。 */
    const val T9_BOTTOM_KEYBOARD = "number_t9_bottom"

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
    fun keyboard(zero: String?, available: Set<String>): String {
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
