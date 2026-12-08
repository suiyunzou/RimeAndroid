// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * T7：滑出键面即取消字母，只允许「快速小位移」这一条救援通道。
 *
 * Kotest, not `org.junit.Test`: this project runs `useJUnitPlatform()` without the
 * junit-vintage engine, so JUnit 4 classes are compiled but never executed.
 */
class QuickTapRetentionTest : FunSpec({
    fun retains(x: Float, y: Float = 50f, duration: Long = 100L) =
        KeyTapSettle.canRetainQuickTap(duration, x, y, 0f, 50f, 0f, 100f, 8f)

    test("quick small rollover retains the original key") {
        assertTrue(retains(54f))
        assertTrue(retains(-7f))
        assertFalse(retains(58f))
        assertFalse(retains(-9f))
    }

    test("a fast cross keyboard swipe does not produce a rescue letter") {
        assertFalse(retains(200f, duration = 50))
        assertFalse(retains(25f, y = 160f, duration = 50))
    }

    test("slow negative and invalid samples are not rescued") {
        assertFalse(retains(54f, duration = 220))
        assertFalse(retains(54f, duration = -1))
        assertFalse(retains(Float.NaN))
        assertFalse(retains(Float.POSITIVE_INFINITY))
    }

    test("final up motion is classified before retaining the key") {
        val gesture = KeyFlickGesture(1f)
        gesture.down(25f, 60f, 0)
        gesture.move(25f, 40f, 100)
        assertFalse(KeyTapSettle.canSettle(gesture.state, gesture.pendingFlick, true))
        assertEquals(KeyFlickGesture.Action.FLICK_UP, gesture.up(25f, 40f, 100))
        assertEquals(KeyFlickGesture.Action.NONE, gesture.up(25f, 40f, 101))
    }

    test("overlap and release share retention without overriding flicks") {
        val gesture = KeyFlickGesture(1f)
        gesture.down(40f, 50f, 0)
        gesture.move(54f, 50f, 100)
        assertTrue(KeyTapSettle.canSettle(gesture.state, gesture.pendingFlick, retains(54f)))
        gesture.move(54f, 75f, 120)
        assertFalse(KeyTapSettle.canSettle(gesture.state, gesture.pendingFlick, retains(54f, 75f)))
    }

    test("a small displacement outside the original key does not bypass bounds") {
        val gesture = KeyFlickGesture(1f)
        gesture.down(49f, 50f, 0)
        gesture.move(63f, 50f, 100)
        val eligible = KeyTapSettle.retainEligibility(true, 100, 63f, 50f, 0f, 50f, 0f, 100f, 8f)
        assertFalse(eligible)
        assertFalse(KeyTapSettle.canSettle(gesture.state, gesture.pendingFlick, eligible))
        // The generic classifier alone would report TAP: the settle gate is required.
        assertEquals(KeyFlickGesture.Action.TAP, gesture.up(63f, 50f, 100))
        // The release path of ReleasedTapRetention is the only place that may rescue
        // this geometry, and it is bounded to 30% of the key face on both axes.
        assertTrue(ReleasedTapRetention.releases(KeyFlickGesture.Action.TAP, 14f, 0f, 50, 100))
        assertFalse(ReleasedTapRetention.releases(KeyFlickGesture.Action.TAP, 14f, 0f, 40, 100))
    }

    test("leaving and returning cannot revive a tap") {
        var eligible = true
        for ((time, x) in listOf(50L to 65f, 100L to 25f)) {
            eligible = KeyTapSettle.retainEligibility(eligible, time, x, 50f, 0f, 50f, 0f, 100f, 8f)
        }
        assertFalse(eligible)
    }

    test("an invalid historical sample cannot be rescued by a valid up") {
        val gesture = KeyFlickGesture(1f)
        gesture.down(25f, 50f, 0)
        gesture.move(Float.NaN, 50f, 50)
        gesture.move(25f, 50f, 100)
        assertFalse(KeyTapSettle.canSettle(gesture.state, gesture.pendingFlick, true))
        assertEquals(KeyFlickGesture.Action.NONE, gesture.up(25f, 50f, 100))
    }
})
