/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.data.db

import com.liyu.util.removeRegexSet
import com.liyu.util.matchesAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.nulls.shouldBeNull

class ClipboardTextRulesTest : FunSpec({
    test("removing multiple expressions actually accumulates the replacements") {
        " a12 b ".removeRegexSet(linkedSetOf(Regex("\\d+"), Regex("\\s+"))) shouldBe "ab"
    }
    test("dedup uses normalized text and preserves the row identity and pin with newest original text") {
        val original = DatabaseBean(id = 73, text = "a b", time = 10L, pinned = true)
        val rules = ClipboardTextRules.parse("\\s+")!!
        val duplicate = ClipboardTextRules.findDuplicate("ab", listOf(original), rules)
        duplicate?.id shouldBe 73
        val refreshed = ClipboardTextRules.refreshed(duplicate!!, DatabaseBean(text = "ab", time = 20L))
        refreshed.id shouldBe 73
        refreshed.pinned shouldBe true
        refreshed.text shouldBe "ab"
        refreshed.time shouldBe 20L
    }
    test("leading and trailing spaces inside an expression are meaningful") {
        val rules = ClipboardTextRules.parse("^ ")!!
        rules.single().pattern shouldBe "^ "
        ClipboardTextRules.findDuplicate(" abc", listOf(DatabaseBean(id = 2, text = "abc")), rules)?.id shouldBe 2
    }
    test("empty lines are ignored while malformed saved rules fail closed") {
        ClipboardTextRules.parse("\n\n")?.size shouldBe 0
        ClipboardTextRules.parse("(").shouldBeNull()
        "discard-42".matchesAny(ClipboardTextRules.parse("discard-\\d+")!!) shouldBe true
    }
    test("a space-only expression remains a real saved rule") {
        val rules = ClipboardTextRules.parse("\n \n")!!
        rules.single().pattern shouldBe " "
        ClipboardTextRules.findDuplicate("a b", listOf(DatabaseBean(id = 19, text = "ab")), rules)?.id shouldBe 19
        "a b".removeRegexSet(rules) shouldBe "ab"
    }
    test("image metadata never takes part in text deduplication") {
        val image = DatabaseBean(id = 8, type = DatabaseBean.BeanType.IMAGE, imageName = "abc.png")
        ClipboardTextRules.findDuplicate("abc", listOf(image), emptySet()).shouldBeNull()
    }
})
