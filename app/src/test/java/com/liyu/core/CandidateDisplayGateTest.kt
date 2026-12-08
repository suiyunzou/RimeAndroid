// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.core

import com.osfans.trime.core.CompositionProto
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The display gate for candidate pages.
 *
 * Publishing any response advances [CandidateDisplayStamp.responseId]; a page carries the id of
 * the response it was built from. That is what the keyboard renderer accepts pages against, so
 * the page of the response that was just published must survive the publisher replacing its
 * cached composition object, and a page from an older response must not.
 */
class CandidateDisplayGateTest : FunSpec({
    val stamp = CandidateDisplayStamp()

    fun publish(id: Long, composition: CompositionProto = CompositionProto(preedit = "wo'qing'chu")): CandidateContext {
        stamp.responseId = id
        return CandidateContext(composition, "wanxiang", stamp = stamp, responseId = id)
    }

    test("a page stays current while the same response keeps its id") {
        val page = publish(7)
        // Inline preedit modes hand out a fresh, empty composition for every response; the
        // publisher may therefore reprint its cache without a new response.
        val reprinted = CompositionProto()
        page.isCurrentPage() shouldBe true
        // The object-identity rule that used to gate the page now only validates taps.
        page.matches(reprinted, "wanxiang") shouldBe false
    }

    test("a page from an older response is rejected") {
        val page = publish(7)
        page.isCurrentPage() shouldBe true
        publish(8, CompositionProto(preedit = "我qing'chu"))
        page.isCurrentPage() shouldBe false
    }

    test("an unbound display rejects every page") {
        val page = publish(7)
        // ASCII mode tip, invalidated lineage: the screen no longer shows an engine response.
        stamp.responseId = CandidateDisplayStamp.UNBOUND
        page.isCurrentPage() shouldBe false
    }

    test("a page built without the publisher stamp is never current") {
        CandidateContext(CompositionProto(preedit = "wo"), "wanxiang").isCurrentPage() shouldBe false
    }
})
