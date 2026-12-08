// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.core

import com.liyu.ime.candidates.CandidateDeduplicator
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.Candidates
import com.osfans.trime.core.CompositionProto

class CandidateSelectionTest : FunSpec({
    val composition = CompositionProto(preedit = "wo'zhi'dao")
    val context = CandidateContext(composition, "wanxiang")
    fun candidate(text: String) = CandidateProto(text, "", "")

    test("deduplicated emoji keeps its engine index and complete gender sequence") {
        val rows = CandidateDeduplicator.collect(
            arrayOf(candidate("我知道"), candidate("我知道"), candidate("🙋‍♂️"), candidate("🙋‍♀️")),
            context = context,
        )
        val shown = rows[1]
        val tap = CandidateSelection(shown.index, shown.candidate.text, shown.context!!)
        tap.index shouldBe 2
        tap.matches(composition, "wanxiang", candidate("🙋‍♂️")) shouldBe true
        tap.matches(composition, "wanxiang", candidate("🙋‍♀️")) shouldBe false
    }

    test("same-position replacement never changes a tap to a different candidate") {
        val tap = CandidateSelection(1, "🙋‍♂️", context)
        tap.matches(composition, "wanxiang", candidate("🙋‍♀️")) shouldBe false
        tap.matches(composition, "wanxiang", candidate("我直到")) shouldBe false
        tap.matches(composition, "wanxiang", null) shouldBe false
    }

    test("same text with a different correction comment is a different bound candidate") {
        val tap = CandidateSelection(1, "你好", context, comment = "nihao")
        tap.matches(composition, "wanxiang", candidate(tap.text).copy(comment = "nihao")) shouldBe true
        tap.matches(composition, "wanxiang", candidate(tap.text).copy(comment = "nihua")) shouldBe false
    }

    test("emoji validation does not strip joiners variation selectors or skin tone") {
        val exact = "🙋🏽‍♂️"
        val tap = CandidateSelection(1, exact, context)
        tap.matches(composition, "wanxiang", candidate(exact)) shouldBe true
        listOf("🙋‍♂️", "🙋🏽‍♀️", "🙋🏽♂️", "🙋🏽‍♂", "🙋🏽").forEach {
            tap.matches(composition, "wanxiang", candidate(it)) shouldBe false
        }
    }

    test("equal text in a newer composition or scheme cannot authorize an old tap") {
        val tap = CandidateSelection(1, "🙋‍♂️", context)
        tap.matches(composition.copy(), "wanxiang", candidate(tap.text)) shouldBe false
        tap.matches(composition, "other", candidate(tap.text)) shouldBe false
        tap.copy(index = -1).matches(composition, "wanxiang", candidate(tap.text)) shouldBe false
    }

    test("page-local index requires the same entire native page and response identity") {
        val page = Candidates.Paged(hasPrevPage = true, hasNextPage = true,
            candidates = arrayOf(candidate("知"), candidate("🙋‍♂️")))
        val tap = CandidateSelection(1, "🙋‍♂️", context, page)
        tap.matchesPage(composition, "wanxiang", page.copy()) shouldBe true
        tap.matchesPage(composition, "wanxiang", page.copy(
            candidates = arrayOf(candidate("到"), candidate("🙋‍♂️")),
        )) shouldBe false
        tap.matchesPage(composition, "wanxiang", page.copy(
            candidates = arrayOf(candidate("知"), candidate("🙋‍♀️")),
        )) shouldBe false
        tap.matchesPage(composition.copy(), "wanxiang", page) shouldBe false
        tap.matchesPage(composition, "wanxiang", null) shouldBe false
        tap.copy(index = 2).matchesPage(composition, "wanxiang", page) shouldBe false
    }
})
