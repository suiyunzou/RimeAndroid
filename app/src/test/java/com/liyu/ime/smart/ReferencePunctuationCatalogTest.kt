// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Pins the one-row punctuation strip: its inventory rules ([ReferencePunctuationCatalog.MARKS])
 * and the pure width helper the strip uses for its uniform cells.
 *
 * Every rule here is a property of the shipped list, so a careless reorder or a pasted glyph
 * fails the build instead of silently changing what the numeric page offers.
 */
class ReferencePunctuationCatalogTest : FunSpec({
    val marks = ReferencePunctuationCatalog.MARKS

    test("the inventory is non-empty and stays within the intended size band") {
        withClue("MARKS is empty, so the strip would open with no mark") {
            marks.isNotEmpty() shouldBe true
        }
        withClue("MARKS has ${marks.size} entries") {
            (marks.size in 24..40) shouldBe true
        }
    }

    test("no mark appears twice") {
        val firstSeen = mutableMapOf<String, Int>()
        for (index in marks.indices) {
            val mark = marks[index]
            val previous = firstSeen.put(mark, index)
            withClue("mark \"$mark\" repeats at $previous and $index") {
                (previous == null) shouldBe true
            }
        }
    }

    test("every mark is exactly one Unicode code point") {
        for (mark in marks) {
            withClue("mark \"$mark\" is not a single code point") {
                mark.codePointCount(0, mark.length) shouldBe 1
            }
        }
    }

    test("no mark is whitespace or a control character") {
        for (mark in marks) {
            withClue("offending mark \"$mark\" is empty") { mark.isNotEmpty() shouldBe true }
            val code = mark.codePointAt(0)
            val blank = Character.isWhitespace(code) || Character.isSpaceChar(code) ||
                Character.isISOControl(code)
            withClue("offending mark \"$mark\" U+${code.toString(16).uppercase()}") {
                blank shouldBe false
            }
        }
    }

    test("the ideographic space and the plain space are layout gaps, not marks") {
        withClue("U+3000 leaked into the strip") { ("\u3000" in marks) shouldBe false }
        withClue("a plain space leaked into the strip") { (" " in marks) shouldBe false }
    }

    test("the eight most used Chinese marks lead the row, before any ASCII mark") {
        val firstAscii = marks.indexOfFirst { it.codePointAt(0) < 0x80 }
        withClue("the row carries no ASCII mark, so the scroll second screen is missing") {
            (firstAscii >= 0) shouldBe true
        }
        val leading = listOf("，", "。", "、", "？", "！", "：", "；", "“")
        for (mark in leading) {
            val index = marks.indexOf(mark)
            withClue("$mark is missing from the strip") { (index >= 0) shouldBe true }
            withClue("$mark sits at $index, after the first ASCII mark at $firstAscii") {
                (index < firstAscii) shouldBe true
            }
        }
    }

    test("at least eight CJK marks and eight ASCII marks reachable by scrolling") {
        val ascii = marks.count { it.codePointAt(0) < 0x80 }
        val cjk = marks.count { it.codePointAt(0) > 0x2000 }
        withClue("$cjk CJK marks and $ascii ASCII marks") {
            (cjk >= 8) shouldBe true
            (ascii >= 8) shouldBe true
        }
    }

    test("a mark that fits the band gets the widest mark plus both paddings") {
        // 30 px glyph + 10 px on each side = 50 px, inside 36..56.
        ReferencePunctuationCatalog.cellWidthPx(
            widestMarkPx = 30,
            horizontalPaddingPx = 10,
            minPx = 36,
            maxPx = 56,
        ) shouldBe 50
    }

    test("a mark too wide for the band clamps to the maximum") {
        ReferencePunctuationCatalog.cellWidthPx(
            widestMarkPx = 80,
            horizontalPaddingPx = 10,
            minPx = 36,
            maxPx = 56,
        ) shouldBe 56
    }

    test("a narrow mark clamps to the minimum, keeping the cell tappable") {
        ReferencePunctuationCatalog.cellWidthPx(
            widestMarkPx = 6,
            horizontalPaddingPx = 10,
            minPx = 36,
            maxPx = 56,
        ) shouldBe 36
    }

    test("padding is counted once per side") {
        ReferencePunctuationCatalog.cellWidthPx(
            widestMarkPx = 20,
            horizontalPaddingPx = 0,
            minPx = 0,
            maxPx = 100,
        ) shouldBe 20
        ReferencePunctuationCatalog.cellWidthPx(
            widestMarkPx = 20,
            horizontalPaddingPx = 5,
            minPx = 0,
            maxPx = 100,
        ) shouldBe 30
    }

    test("a non-positive mark width returns the lower bound instead of throwing") {
        // An unmeasured glyph (0) or an empty paint (-1) must not produce a negative width.
        withClue("zero glyph width") {
            ReferencePunctuationCatalog.cellWidthPx(0, 10, 36, 56) shouldBe 36
        }
        withClue("negative glyph width") {
            ReferencePunctuationCatalog.cellWidthPx(-5, 10, 36, 56) shouldBe 36
        }
    }

    test("an inverted band collapses to the lower bound instead of throwing") {
        // maxPx < minPx is a caller bug; coerce the band and keep drawing.
        ReferencePunctuationCatalog.cellWidthPx(
            widestMarkPx = 30,
            horizontalPaddingPx = 10,
            minPx = 40,
            maxPx = 20,
        ) shouldBe 40
    }

    test("全角半角的同一个符号归一化后相等") {
        ReferencePunctuationCatalog.fold("？") shouldBe ReferencePunctuationCatalog.fold("?")
        ReferencePunctuationCatalog.fold("：") shouldBe ReferencePunctuationCatalog.fold(":")
        ReferencePunctuationCatalog.fold("～") shouldBe ReferencePunctuationCatalog.fold("~")
        ReferencePunctuationCatalog.fold("（") shouldBe ReferencePunctuationCatalog.fold("(")
        // 中日韩标点不是兼容字符，归一化后保持原样。
        ReferencePunctuationCatalog.fold("，") shouldBe "，"
        ReferencePunctuationCatalog.fold("。") shouldBe "。"
        ReferencePunctuationCatalog.fold("—") shouldBe "—"
    }

    test("没有键盘键帽时不过滤任何标点") {
        ReferencePunctuationCatalog.marksExcept(emptySet()) shouldBe marks
    }

    test("出厂数字页键帽上已有的符号不再出现在条上") {
        // 出厂主题 number 页的键帽（liyu-reference.trime.yaml）：数字、ASCII 标点与几个功能键。
        val caps = setOf(
            "1", "2", "3", "4", "5", "6", "7", "8", "9", "0",
            "-", "/", ":", "~", "(", ")", "…", "@", "\"", "'", ",", ".", "\\", "?", "!", ";", "[", "]",
        )
        ReferencePunctuationCatalog.marksExcept(caps) shouldBe listOf(
            "，", "。", "、", "“", "”", "《", "》", "—", "·",
            "#", "&", "*", "+", "=", "%",
        )
    }

    test("键盘占满了整份目录时退回完整目录，不留空条") {
        ReferencePunctuationCatalog.marksExcept(marks.toSet()) shouldBe marks
    }
})
