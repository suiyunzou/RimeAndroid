// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class PinyinEdgeTapTest : FunSpec({
    val held = PinyinEdgeTap(0, 0, 100, 80)
    val neighbor = PinyinEdgeTap(100, 0, 200, 80)

    test("both samples must stay inside the touched key and near the same shared edge") {
        held.sharesTapEdge(neighbor, 98f, 38f, 96f, 42f, 5f) shouldBe true
        held.sharesTapEdge(neighbor, 50f, 38f, 96f, 42f, 5f) shouldBe false
        held.sharesTapEdge(neighbor, 98f, 38f, 101f, 42f, 5f) shouldBe false
    }

    test("gaps and corners provide no evidence") {
        val separated = PinyinEdgeTap(101, 0, 200, 80)
        held.sharesTapEdge(separated, 98f, 38f, 98f, 42f, 5f) shouldBe false
        held.sharesTapEdge(neighbor, 98f, 2f, 98f, 3f, 5f) shouldBe false
    }

    test("a staggered row only qualifies within the actual overlapping edge") {
        val below = PinyinEdgeTap(35, 80, 135, 160)
        held.sharesTapEdge(below, 55f, 79f, 56f, 78f, 5f) shouldBe true
        held.sharesTapEdge(below, 24f, 79f, 22f, 78f, 5f) shouldBe false
        held.sharesTapEdge(below, 36f, 79f, 38f, 78f, 5f) shouldBe false
    }
})
