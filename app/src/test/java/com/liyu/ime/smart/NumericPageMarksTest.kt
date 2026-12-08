// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.data.theme.model.KeyActionToken
import com.liyu.data.theme.model.PresetKey
import com.liyu.data.theme.model.TextKeyboard
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe

/**
 * 从主题的键盘定义里读「数字页键帽能打出什么」。
 *
 * 这条链是标点条去重（`ReferencePunctuationCatalog.marksExcept`）的唯一数据来源，
 * 所以键位形态（内联 commit、具名预设键、滑动）都要覆盖。
 */
class NumericPageMarksTest : FunSpec({
    fun digitKey(digit: String) = TextKeyboard.TextKey(
        click = KeyActionToken.Inline(label = digit, commit = digit),
    )

    fun inlineKey(label: String, commit: String) = TextKeyboard.TextKey(
        click = KeyActionToken.Inline(label = label, commit = commit),
    )

    val numeric = TextKeyboard(
        name = "数字与标点",
        columns = 10,
        keys = listOf(
            "1", "2", "3", "4", "5", "6", "7", "8", "9", "0",
        ).map { digitKey(it) } + listOf(
            inlineKey("-", "-"),
            inlineKey("?", "?"),
            inlineKey("…", "…"),
            // 具名预设键：commit 要到 preset_keys 里查。
            TextKeyboard.TextKey(click = KeyActionToken.Plain("comma")),
            // 滑动也能上屏，键帽上同样有那个符号。
            TextKeyboard.TextKey(swipeDown = KeyActionToken.Inline(label = "，", commit = "，")),
            TextKeyboard.TextKey(click = KeyActionToken.Plain("BackSpace")),
        ),
    )

    val letters = TextKeyboard(
        name = "字母",
        keys = listOf("q", "w", "e", "r").map { inlineKey(it, it) },
    )

    test("首行 1…0 的键盘被认成数字页") {
        NumericPageMarks.isNumericPage(numeric) shouldBe true
        NumericPageMarks.isNumericPage(letters) shouldBe false
        NumericPageMarks.numericKeyboard(listOf(letters, numeric)) shouldBe numeric
        NumericPageMarks.numericKeyboard(listOf(letters)) shouldBe null
    }

    test("只收藏键短、没有十个数字键的键盘不是数字页") {
        val short = TextKeyboard(keys = listOf(digitKey("1"), digitKey("2")))
        NumericPageMarks.isNumericPage(short) shouldBe false
    }

    test("键帽能打出的字符：内联提交、滑动与具名预设键都算") {
        val presetKeys = mapOf("comma" to PresetKey(commit = "，"), "BackSpace" to PresetKey())
        NumericPageMarks.committable(numeric, presetKeys) shouldContainExactlyInAnyOrder listOf(
            "1", "2", "3", "4", "5", "6", "7", "8", "9", "0",
            "-", "?", "…", "，",
        )
    }

    test("预设键没有 commit 时不产生字符") {
        NumericPageMarks.committable(
            TextKeyboard(keys = listOf(TextKeyboard.TextKey(click = KeyActionToken.Plain("BackSpace")))),
            mapOf("BackSpace" to PresetKey()),
        ).isEmpty() shouldBe true
    }
})
