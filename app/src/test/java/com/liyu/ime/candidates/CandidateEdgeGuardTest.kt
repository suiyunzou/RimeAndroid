// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import android.view.MotionEvent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class CandidateEdgeGuardTest : FunSpec({
    val barBottom = 2050
    val band = 14f

    fun guard() = CandidateEdgeGuard(band)

    fun CandidateEdgeGuard.down(y: Float, shown: Boolean = true) =
        onTouch(MotionEvent.ACTION_DOWN, y, barBottom, shown)

    fun CandidateEdgeGuard.up() = onTouch(MotionEvent.ACTION_UP, 0f, barBottom, true)

    test("a down inside the strip is untouched") {
        val guard = guard()
        guard.down(2049f) shouldBe false
        guard.down(2000f) shouldBe false
        guard.up() shouldBe false
    }

    test("a down in the band under the strip is swallowed with its whole gesture") {
        val guard = guard()
        guard.down(2050f) shouldBe true
        guard.isSwallowing shouldBe true
        guard.onTouch(MotionEvent.ACTION_MOVE, 2060f, barBottom, true) shouldBe true
        guard.up() shouldBe true
        guard.isSwallowing shouldBe false
    }

    test("the band ends where the first key row has real hit area") {
        val guard = guard()
        guard.down(barBottom + band) shouldBe false
        guard.down(barBottom + band + 1f) shouldBe false
        guard.isSwallowing shouldBe false
    }

    test("an empty strip keeps every key") {
        val guard = guard()
        guard.down(2050f, shown = false) shouldBe false
        guard.isSwallowing shouldBe false
        guard.up() shouldBe false
    }

    test("an unlaid strip keeps every key") {
        val guard = guard()
        guard.onTouch(MotionEvent.ACTION_DOWN, 5f, 0, true) shouldBe false
        guard.isSwallowing shouldBe false
    }

    test("a cancelled gesture stops swallowing") {
        val guard = guard()
        guard.down(2055f) shouldBe true
        guard.onTouch(MotionEvent.ACTION_CANCEL, 2055f, barBottom, true) shouldBe true
        guard.isSwallowing shouldBe false
        guard.up() shouldBe false
    }
})
