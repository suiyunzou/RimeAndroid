// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.data.theme.model.KeyActionToken
import com.liyu.data.theme.model.TextKeyboard
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 数字页形态：样式与 0 位置的映射、九宫格样式的键帽排布，以及「什么算数字页」这条判据。
 *
 * 判据同时供运行时键盘（`Keyboard`）、主题数据（[NumericPageMarks]）与标点条去重使用，
 * 所以这里也覆盖「普通三列键盘不能被误判」这一侧。
 */
class NumberPageLayoutTest : FunSpec({
    fun inline(label: String, commit: String = label) = TextKeyboard.TextKey(
        click = KeyActionToken.Inline(label = label, commit = commit),
    )

    val letters = TextKeyboard(
        name = "字母",
        columns = 3,
        keys = listOf("q", "w", "e", "a", "s", "d", "z", "x", "c").map { inline(it) },
    )

    fun t9Page(zero: String): TextKeyboard = TextKeyboard(
        name = "数字与标点·九宫格",
        columns = 3,
        keys = NumberPageLayout.grid(zero).map { label ->
            if (label == "⌫") TextKeyboard.TextKey(click = KeyActionToken.Plain("BackSpace")) else inline(label)
        } + listOf("简体", "#+=", "🌐", "空格", "回车").map { inline(it, "") },
    )

    val rowPage = TextKeyboard(
        name = "数字与标点",
        columns = 10,
        keys = "1234567890".map { inline(it.toString()) } +
            listOf("-", "?").map { inline(it) } +
            TextKeyboard.TextKey(click = KeyActionToken.Plain("BackSpace")),
    )

    /** 键帽文字，与运行时的 `Key.getLabel()` 同一取法：内联动作的 label，否则空。 */
    fun labels(keyboard: TextKeyboard): List<String> = keyboard.keys.map { key ->
        (key.click as? KeyActionToken.Inline)?.label.orEmpty()
    }

    test("0 的位置决定九宫格样式用哪一页主题页；「0 在下面」是现行默认") {
        NumberPageLayout.keyboard("t9", "right", NumberPageLayout.numericKeyboardIds) shouldBe "number_t9_right"
        NumberPageLayout.keyboard("t9", "bottom", NumberPageLayout.numericKeyboardIds) shouldBe "number_t9_bottom"
        // 脏值/缺值落到现行默认：0 在下面（面板版式两边其实一致，这里只选主题页）。
        NumberPageLayout.zero(null) shouldBe NumberPageLayout.ZERO_BOTTOM
        NumberPageLayout.zero("weird") shouldBe NumberPageLayout.ZERO_BOTTOM
        NumberPageLayout.t9Keyboard(null) shouldBe NumberPageLayout.T9_BOTTOM_KEYBOARD
        // 显式选了「0 在右边」的老用户仍然拿到右边那页。
        NumberPageLayout.zero(NumberPageLayout.ZERO_RIGHT) shouldBe NumberPageLayout.ZERO_RIGHT
        NumberPageLayout.t9Keyboard("right") shouldBe NumberPageLayout.T9_RIGHT_KEYBOARD
        // 样式脏值落到横排页。
        NumberPageLayout.keyboard(null, null, NumberPageLayout.numericKeyboardIds) shouldBe "number"
        NumberPageLayout.keyboard("weird", "weird", NumberPageLayout.numericKeyboardIds) shouldBe "number"
    }

    test("26 键 123 的默认形态是九宫格面板") {
        // SmartInputPrefs.numberPageStyle 在「键不存在」时取 DEFAULT_STYLE；默认值只在这里定义一次。
        NumberPageLayout.DEFAULT_STYLE shouldBe NumberPageLayout.STYLE_T9
        NumberPageLayout.keyboard(NumberPageLayout.DEFAULT_STYLE, "right", NumberPageLayout.numericKeyboardIds) shouldBe
            NumberPageLayout.T9_RIGHT_KEYBOARD
        // 显式选过横排的用户仍然拿到横排页。
        NumberPageLayout.keyboard(NumberPageLayout.STYLE_ROW, "right", NumberPageLayout.numericKeyboardIds) shouldBe
            NumberPageLayout.ROW_KEYBOARD
    }

    test("主题缺一页九宫格页时先退到另一页，两页都缺才回退横排页") {
        NumberPageLayout.keyboard("t9", "right", setOf("number", "number_t9_right")) shouldBe "number_t9_right"
        // 只有另一半时用另一页九宫格页：面板照样打得开，不掉回横排旧页。
        NumberPageLayout.keyboard("t9", "bottom", setOf("number", "number_t9_right")) shouldBe "number_t9_right"
        NumberPageLayout.keyboard("t9", "right", setOf("number", "number_t9_bottom")) shouldBe "number_t9_bottom"
        val available = setOf("default", "number")
        NumberPageLayout.keyboard("t9", "right", available) shouldBe "number"
        NumberPageLayout.keyboard("t9", "bottom", available) shouldBe "number"
    }

    test("九宫格样式的 3x4 数字格：末行固定 . 0 ⌫（0 在 8 正下方）") {
        // 面板版式已经固定，零位置偏好不再改变键帽排布。
        val expected = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0", "⌫")
        NumberPageLayout.grid("right") shouldBe expected
        NumberPageLayout.grid("bottom") shouldBe expected
        NumberPageLayout.grid(null) shouldBe expected
        NumberPageLayout.grid("bottom").size shouldBe 12
        NumberPageLayout.grid("right").take(9) shouldBe listOf("1", "2", "3", "4", "5", "6", "7", "8", "9")
        // 末行中间就是 0：索引 7 是 8，索引 10 是 0，同一列。
        NumberPageLayout.grid("bottom")[7] shouldBe "8"
        NumberPageLayout.grid("bottom")[10] shouldBe "0"
        NumberPageLayout.grid("bottom").last() shouldBe "⌫"
    }

    test("数字页判据：横排十列被认成数字页") {
        NumericPageMarks.isNumericPage(rowPage) shouldBe true
        NumericPageMarks.pageColumns(labels(rowPage), 10, true) shouldBe 10
    }

    test("数字页判据：九宫格三列被认成数字页") {
        NumericPageMarks.isNumericPage(t9Page("right")) shouldBe true
        NumericPageMarks.isNumericPage(t9Page("bottom")) shouldBe true
    }

    test("数字页判据：普通三列键盘不会被误判") {
        NumericPageMarks.isNumericPage(letters) shouldBe false
        NumericPageMarks.pageColumns(labels(letters), 3, false) shouldBe null
        // 三列且前九个是数字，但没有删除键，也不算数字页（防止把数字小键盘当数字页）。
        NumericPageMarks.pageColumns(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0", "x"), 3, false) shouldBe null
        // 十列但首行不是 1…0：不是数字页。
        NumericPageMarks.pageColumns(listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"), 10, false) shouldBe null
        // 键太少：不是数字页。
        NumericPageMarks.pageColumns(listOf("1", "2", "3"), 3, true) shouldBe null
        NumericPageMarks.pageColumns(emptyList(), 3, false) shouldBe null
    }

    test("主题里的九宫格数字页可提交字符覆盖数字与点") {
        val marks = NumericPageMarks.committable(t9Page("right"), emptyMap())
        marks.containsAll(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", ".")) shouldBe true
    }

    test("按当前形态挑数字页键盘，主题缺页时仍能找到真实存在的那页") {
        val pages = mapOf("default" to letters, "number" to rowPage, "number_t9_right" to t9Page("right"))
        NumericPageMarks.numericKeyboard(pages, "t9", "right") shouldBe pages["number_t9_right"]
        NumericPageMarks.numericKeyboard(pages, "row", "right") shouldBe rowPage
        // 九宫格页缺失：回退到任意真实存在的数字页，而不是 null。
        NumericPageMarks.numericKeyboard(mapOf("default" to letters, "number" to rowPage), "t9", "bottom") shouldBe rowPage
        NumericPageMarks.numericKeyboard(mapOf("default" to letters), "t9", "right") shouldBe null
    }

    test("右列功能键自上而下的顺序与官方一致") {
        NumberPageLayout.functionColumn shouldBe listOf("letters", "#+=", "space", "enter")
        NumberPageLayout.numericKeyboardIds shouldBe setOf("number", "number_t9_right", "number_t9_bottom")
        NumberPageLayout.isNumericKeyboardId("number_t9_bottom") shouldBe true
        NumberPageLayout.isNumericKeyboardId("default") shouldBe false
    }

    test("九宫格样式数字页由专用数字面板承载，横排页仍走主题键盘页") {
        NumberPageLayout.isT9NumberKeyboardId("number_t9_right") shouldBe true
        NumberPageLayout.isT9NumberKeyboardId("number_t9_bottom") shouldBe true
        NumberPageLayout.isT9NumberKeyboardId("number") shouldBe false
        NumberPageLayout.isT9NumberKeyboardId("default") shouldBe false
    }
})
