// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class PinyinTouchModelTest : FunSpec({
    val left = PinyinTouchKey('h'.code, 0f, 0f, 100f, 80f)
    val right = PinyinTouchKey('j'.code, 100f, 0f, 100f, 80f)
    val below = PinyinTouchKey('n'.code, 0f, 80f, 100f, 80f)
    val keys = listOf(left, right, below)
    val layout = PinyinTouchLayout(keys, 1, "qwerty")

    test("shared variance uses key width and height for separate axes") {
        PinyinTouchModel.allowsAlternate(layout, null, left.code, right.code, 95f, 40f) shouldBe true
        PinyinTouchModel.allowsAlternate(layout, null, left.code, right.code, 94f, 40f) shouldBe false
        PinyinTouchModel.allowsAlternate(layout, null, left.code, below.code, 50f, 77f) shouldBe true
        PinyinTouchModel.allowsAlternate(layout, null, left.code, below.code, 50f, 75f) shouldBe false
    }

    test("an approved row offset may admit or suppress the alternate near the boundary") {
        val leftBias = listOf(PinyinTouchOffset(-0.05f, 0f, 10))
        val rightBias = listOf(PinyinTouchOffset(0.15f, 0f, 10))
        PinyinTouchModel.allowsAlternate(layout, null, left.code, right.code, 92f, 40f) shouldBe false
        PinyinTouchModel.allowsAlternate(layout, leftBias, left.code, right.code, 92f, 40f) shouldBe true
        PinyinTouchModel.allowsAlternate(layout, rightBias, left.code, right.code, 98f, 40f) shouldBe false
    }

    test("unknown, identical or malformed key comparisons do not provide evidence") {
        PinyinTouchModel.allowsAlternate(layout, null, left.code, 'x'.code, 99f, 40f) shouldBe false
        PinyinTouchModel.allowsAlternate(layout, null, left.code, left.code, 99f, 40f) shouldBe false
        PinyinTouchModel.allowsAlternate(layout, null, left.code, right.code, Float.NaN, 40f) shouldBe false
    }

    test("touch evidence is emitted only once the finger crosses the key boundary") {
        // The two keys share the edge at x = 100, so the favour term is
        // (leftOffset² - rightOffset²) / 2σ² and flips sign exactly there.
        // 0.44 key widths short of the edge: the tap is still the primary key, so
        // no evidence at all - this is the band where 3 of the 5 recorded device
        // samples turned out to be the primary key.
        PinyinTouchModel.evidence(layout, null, left.code, right.code, 94f, 40f) shouldBe 0
        // 0.04 past the edge: emitted, priced low (1 + 99 * 0.390625 / 4 = 10).
        PinyinTouchModel.evidence(layout, null, left.code, right.code, 104f, 40f) shouldBe 10
        // 0.41 past the edge saturates the cap (favor ≈ 4 nats).
        PinyinTouchModel.evidence(layout, null, left.code, right.code, 141f, 40f) shouldBe 100
        // Same geometry read the other way is the same evidence.
        PinyinTouchModel.evidence(layout, null, right.code, left.code, 96f, 40f) shouldBe 10
        // No key, no comparison, no evidence.
        PinyinTouchModel.evidence(layout, null, left.code, 'x'.code, 141f, 40f) shouldBe 0
        PinyinTouchModel.evidence(layout, null, left.code, left.code, 141f, 40f) shouldBe 0
        (PinyinTouchModel.evidence(layout, null, left.code, right.code, 141f, Float.NaN) == 0) shouldBe true
    }

    test("a calibration offset shifts both hypotheses so the emission point shifts with it") {
        // Row bias −0.15 keys (the fingers land left of the drawn centres, so the
        // effective boundary is at x ≈ 85): a tap at 94 that carries no evidence
        // without calibration is now past the edge, and the same tap at 104 is
        // worth strictly more than the uncalibrated 10.
        val bias = listOf(PinyinTouchOffset(-0.15f, 0f, 10))
        (PinyinTouchModel.evidence(layout, bias, left.code, right.code, 94f, 40f) > 0) shouldBe true
        (PinyinTouchModel.evidence(layout, bias, left.code, right.code, 104f, 40f) >
            PinyinTouchModel.evidence(layout, null, left.code, right.code, 104f, 40f)) shouldBe true
    }

    test("profile identity follows orientation, mode and actual key placement") {
        PinyinTouchLayout(keys.reversed(), 1, "qwerty").id shouldBe layout.id
        (PinyinTouchLayout(keys, 2, "qwerty").id != layout.id) shouldBe true
        (PinyinTouchLayout(keys, 1, "one-handed").id != layout.id) shouldBe true
        (PinyinTouchLayout(listOf(left.copy(left = 1f), right, below), 1, "qwerty").id != layout.id) shouldBe true
    }

    test("calibration labels use the prompt and admit a click beyond the target's edge") {
        val sample = layout.sample(left.code, 112.5f, 30f)
        sample shouldBe PinyinTouchSample(0, 0.625f, -0.125f)
        layout.sample(left.code, 170f, 40f) shouldBe null
        layout.sample(left.code, 100f, Float.POSITIVE_INFINITY) shouldBe null
        layout.sample(below.code, 50f, 120f) shouldBe PinyinTouchSample(1, 0f, 0f)
    }

    test("calibrated row means shrink towards the default and are bounded") {
        val calibration = PinyinTouchAccumulator(2)
        calibration.add(PinyinTouchSample(1, -0.5f, 0.25f))
        calibration.offsets() shouldBe listOf(
            PinyinTouchOffset(0f, 0f, 0), PinyinTouchOffset(-0.5f / 9f, 0.25f / 9f, 1),
        )
        repeat(10) { calibration.add(PinyinTouchSample(0, 0.9f, -0.9f)) }
        calibration.offsets().first() shouldBe PinyinTouchOffset(0.2f, -0.2f, 10)
    }

    test("a prompt ticket is issued only for the displayed step of the active calibration") {
        val calibration = PinyinTouchCalibration
        val first = calibration.begin()
        var active = first
        try {
            calibration.displayedPrompt shouldBe null
            calibration.markPromptDisplayed(first, 1)
            calibration.displayedPrompt shouldBe null
            calibration.markPromptDisplayed(first, 0)
            val displayed = calibration.displayedPrompt
            displayed shouldBe PinyinTouchCalibration.Prompt(first, 0)
            calibration.markPromptDisplayed(first, 0)
            (calibration.displayedPrompt === displayed) shouldBe true

            active = calibration.begin()
            calibration.cancel(first)
            calibration.markPromptDisplayed(first, 0)
            calibration.displayedPrompt shouldBe null
            calibration.markPromptDisplayed(active, 0)
            calibration.displayedPrompt shouldBe PinyinTouchCalibration.Prompt(active, 0)
        } finally {
            calibration.cancel(active)
        }
        calibration.displayedPrompt shouldBe null
    }
})
