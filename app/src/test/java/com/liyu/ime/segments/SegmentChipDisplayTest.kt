/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.ime.segments

import com.liyu.ime.smart.SmartClipboardTokenizer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class SegmentChipDisplayTest : FunSpec({
    test("divider spacing is display-only and never contributes OBJ or commit text") {
        val source = "demo@example.com"
        val token = SmartClipboardTokenizer.tokenize(source).reduce(SmartClipboardTokenizer::merge)
        val display = SegmentChipDisplay.from(token.text, token.splitPoints)
        val decoration = display.boundaries.map { it.displayOffset }.toSet()
        display.displayText.filterIndexed { index, _ -> index !in decoration } shouldBe source
        display.displayText.contains('\uFFFC') shouldBe false
        token.text shouldBe source
        display.boundaries.map { it.sourceOffset } shouldBe token.splitPoints
    }
    test("spacing does not replace emoji glyphs or erase real zero-width source text") {
        val source = "OBJ\u200Bobj👩🏽‍💻🙋‍♂️"
        val token = SmartClipboardTokenizer.tokenize(source).reduce(SmartClipboardTokenizer::merge)
        val display = SegmentChipDisplay.from(token.text, token.splitPoints)
        val decoration = display.boundaries.map { it.displayOffset }.toSet()
        display.displayText.filterIndexed { index, _ -> index !in decoration } shouldBe source
        display.displayText.contains("👩🏽‍💻") shouldBe true
        display.displayText.contains("🙋‍♂️") shouldBe true
        token.text shouldBe source
    }
})
