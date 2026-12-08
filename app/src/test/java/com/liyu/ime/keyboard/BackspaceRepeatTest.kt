// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.keyboard

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class BackspaceRepeatTest : FunSpec({
    test("holding backspace speeds up smoothly and stops at the configured rate") {
        listOf(10, 30, 100).forEach { interval ->
            val delays = (0L..1800L step 100L).map { BackspaceRepeat.intervalMillis(interval, it) }
            (delays.first() > delays[5] && delays[5] > delays[11]) shouldBe true
            delays.zipWithNext().all { (a, b) -> b <= a } shouldBe true
            delays.drop(12).toSet() shouldBe setOf(interval.toLong())
        }
    }

    test("no travel keeps the original beat exactly") {
        listOf(10, 30, 100).forEach { interval ->
            (0L..1800L step 100L).forEach { held ->
                BackspaceRepeat.distanceInterval(interval, held, 0f) shouldBe
                    BackspaceRepeat.intervalMillis(interval, held)
                BackspaceRepeat.distanceInterval(interval, held, -12f) shouldBe
                    BackspaceRepeat.intervalMillis(interval, held)
                BackspaceRepeat.distanceInterval(interval, held, Float.NaN) shouldBe
                    BackspaceRepeat.intervalMillis(interval, held)
            }
        }
    }

    test("sliding further away only ever shortens the beat") {
        listOf(10, 30, 100).forEach { interval ->
            (0L..1800L step 300L).forEach { held ->
                val delays = (0..160).map { BackspaceRepeat.distanceInterval(interval, held, it.toFloat()) }
                delays.zipWithNext().all { (a, b) -> b <= a } shouldBe true
                delays.all { it >= BackspaceRepeat.MIN_INTERVAL_MS } shouldBe true
            }
        }
        // Default 30 ms beat: full travel lands on the floor, half travel is already faster.
        BackspaceRepeat.distanceInterval(30, 0, 0f) shouldBe 100
        BackspaceRepeat.distanceInterval(30, 0, 48f) shouldBe 55
        BackspaceRepeat.distanceInterval(30, 0, BackspaceRepeat.FULL_TRAVEL_DP) shouldBe
            BackspaceRepeat.MIN_INTERVAL_MS
        BackspaceRepeat.distanceInterval(30, 0, 400f) shouldBe BackspaceRepeat.MIN_INTERVAL_MS
    }
})
