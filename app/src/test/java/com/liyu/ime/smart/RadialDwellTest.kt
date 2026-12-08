// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class RadialDwellTest : FunSpec({
    test("the hint appears only after the 400 ms hold") {
        val dwell = RadialDwell()
        dwell.arm(1_000L)
        dwell.observe(1_000L, 0f, false)
        dwell.hintVisible(1_399L) shouldBe false
        dwell.millisUntilHint(1_200L) shouldBe 200L
        dwell.hintVisible(1_400L) shouldBe true
        dwell.millisUntilHint(1_400L) shouldBe null
    }

    test("pushing out or selecting a direction dismisses it for the rest of the gesture") {
        val pushed = RadialDwell()
        pushed.arm(0L)
        pushed.observe(120L, RadialDwell.CENTER_TOLERANCE_DP + 0.1f, false)
        pushed.hintVisible(10_000L) shouldBe false
        pushed.millisUntilHint(200L) shouldBe null

        val selected = RadialDwell()
        selected.arm(0L)
        selected.observe(120L, 0.5f, true)
        selected.hintVisible(10_000L) shouldBe false
    }

    test("a held finger inside the tolerance keeps the countdown") {
        val dwell = RadialDwell()
        dwell.arm(0L)
        dwell.observe(200L, RadialDwell.CENTER_TOLERANCE_DP, false)
        dwell.hintVisible(399L) shouldBe false
        dwell.hintVisible(400L) shouldBe true
    }

    test("reset and non-finite positions stop the hint") {
        val dwell = RadialDwell()
        dwell.arm(0L)
        dwell.reset()
        dwell.hintVisible(10_000L) shouldBe false

        dwell.arm(0L)
        dwell.observe(50L, Float.NaN, false)
        dwell.hintVisible(10_000L) shouldBe false
    }

    test("arming again restarts the countdown") {
        val dwell = RadialDwell()
        dwell.arm(0L)
        dwell.hintVisible(500L) shouldBe true
        dwell.arm(2_000L)
        dwell.hintVisible(2_100L) shouldBe false
        dwell.hintVisible(2_400L) shouldBe true
    }
})
