// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.osfans.trime.core.CompositionProto
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class FlypyLayoutTest : FunSpec({
    test("two keys cover initials finals zero initials and umlaut") {
        mapOf("ni" to "ni", "hao" to "hc", "zhong" to "vs", "shuang" to "ul", "xue" to "xt",
            "chuan" to "ir", "ying" to "yk", "kuai" to "kk", "qiong" to "qs", "a" to "aa",
            "ai" to "ai", "an" to "an", "ang" to "ah", "eng" to "eg", "er" to "er",
            "nǚ" to "nv", "lüè" to "lt").forEach { (pinyin, code) -> FlypyLayout.encodeSyllable(pinyin) shouldBe code }
    }
    test("practice exercises have exactly two keys per syllable") {
        FlypyLayout.exercises.forEach { it.code.length shouldBe it.pinyin.split(' ').size * 2 }
        FlypyLayout.exercises.first().code shouldBe "nihc"
    }
    test("all letter keys have hints and non letters are ignored") {
        ('a'..'z').all { FlypyLayout.hintFor(it).isNotEmpty() } shouldBe true
        FlypyLayout.hintFor('1') shouldBe ""
        FlypyLayout.hintFor('V') shouldBe "zh/ui/ü"
    }
    test("encoded display preserves native commit preview without changing candidates") {
        val full = CompositionProto(6, 6, 0, 6, "ni hao", "你好")
        val code = FlypyPreedit.encoded(full, "nihc", 4)
        code.preedit shouldBe "nihc"
        code.cursorPos shouldBe 4
        code.commitTextPreview shouldBe "你好"
        full.preedit shouldBe "ni hao"
        FlypyPreedit.encoded(CompositionProto(), "", 0) shouldBe CompositionProto()
    }
    test("full pinyin taps map syllables and virtual spaces to two-key positions") {
        (0..6).map { FlypyPreedit.rawCaret("ni hao", "nihc", it) } shouldBe listOf(0, 1, 2, 2, 3, 3, 4)
        FlypyPreedit.rawCaret("zhong guo", "vsgo", 2) shouldBe 1
        FlypyPreedit.rawCaret("zhong guo", "vsgo", 5) shouldBe 2
        FlypyPreedit.rawCaret("ni hao", "ni'hc", 3) shouldBe 3
    }
    test("umlaut byte offsets and confirmed segments preserve their raw boundaries") {
        FlypyPreedit.rawCaret("nü er", "nver", "nü".toByteArray().size) shouldBe 2
        FlypyPreedit.rawCaret("nü er", "nver", "nü e".toByteArray().size) shouldBe 3
        FlypyPreedit.rawCaret("你好 ma", "nihcma", "你好".toByteArray().size) shouldBe 4
        FlypyPreedit.rawCaret("a ni", "aani", 1) shouldBe 2
    }
    test("encoded display maps directly and unrecognizable replacement text is not guessed") {
        (0..4).map { FlypyPreedit.rawCaret("nihc", "nihc", it) } shouldBe listOf(0, 1, 2, 3, 4)
        FlypyPreedit.rawCaret("ni'hao", "ni'hc", 3) shouldBe 3
        FlypyPreedit.rawCaret("🙋‍♂️ hao", "wovidhhc", 5) shouldBe null
        FlypyPreedit.rawCaret("ni hao", "nihcma", 2) shouldBe null
    }
})
