// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.osfans.trime.core.CandidateProto
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

class CandidateOrderingTest : FunSpec({
    /** A strip row; [index] is the engine index, -1 for a local synthetic row. */
    fun row(value: String, index: Int = 0) = IndexedCandidate(index, CandidateProto(value, "", ""))

    fun texts(items: List<IndexedCandidate>) = items.map { it.candidate.text }

    fun emojiPositions(items: List<IndexedCandidate>) =
        items.indices.filter { CandidatePresentation.isEmojiOnly(items[it].candidate.text) }

    test("an emoji on top is pushed behind three text candidates") {
        val items = listOf(row("😀", 0), row("一", 1), row("二", 2), row("三", 3))
        val ordered = CandidateOrdering.applyEmojiFloor(items)
        texts(ordered).take(3).forEach { CandidatePresentation.isEmojiOnly(it) shouldBe false }
        emojiPositions(ordered).all { it >= 3 } shouldBe true
        ordered.size shouldBe items.size
    }

    test("only two text candidates keep the engine order untouched") {
        val items = listOf(row("😀"), row("一"), row("二"), row("🙂"), row("😎"))
        CandidateOrdering.applyEmojiFloor(items) shouldBe items
    }

    test("an all-emoji strip is left alone") {
        val items = listOf(row("😀"), row("🙂"), row("😎"), row("🥰"))
        CandidateOrdering.applyEmojiFloor(items) shouldBe items
    }

    test("local synthetic rows count as text candidates") {
        val items = listOf(
            row("😀", 0),
            IndexedCandidate.synthetic("+"),
            row("一", 1),
            row("二", 2),
        )
        val ordered = CandidateOrdering.applyEmojiFloor(items)
        texts(ordered).take(3).forEach { CandidatePresentation.isEmojiOnly(it) shouldBe false }
        // The synthetic row keeps its index and commit text while it moves.
        val synthetic = ordered.first { it.isSynthetic }
        synthetic.index shouldBe IndexedCandidate.SYNTHETIC_INDEX
        synthetic.directCommit shouldBe "+"
        emojiPositions(ordered).all { it >= 3 } shouldBe true
    }

    test("the reorder is one minimal swap, not a full sort") {
        val items = listOf(row("一", 0), row("😀", 1), row("二", 2), row("三", 3), row("四", 4))
        texts(CandidateOrdering.applyEmojiFloor(items)) shouldContainExactly listOf("一", "三", "二", "😀", "四")
    }

    test("indexes survive the reorder so paging stays addressable") {
        val items = listOf(row("😀", 0), row("一", 1), row("二", 2), row("三", 3), row("四", 4))
        val ordered = CandidateOrdering.applyEmojiFloor(items)
        ordered.map { it.index }.sorted() shouldBe items.map { it.index }.sorted()
    }

    test("short strips and a disabled floor are no-ops") {
        CandidateOrdering.applyEmojiFloor(emptyList()) shouldBe emptyList<IndexedCandidate>()
        val pair = listOf(row("😀"), row("一"))
        CandidateOrdering.applyEmojiFloor(pair, minTextBeforeEmoji = 2) shouldBe pair
        CandidateOrdering.applyEmojiFloor(pair, minTextBeforeEmoji = 0) shouldBe pair
    }
})
