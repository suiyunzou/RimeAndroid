// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * The overlap settle decides whether an earlier thumb still counts as its own key's
 * press when a second thumb lands first. It used to require the cumulative tap flag,
 * which dies for good once the finger leaves the key face, so an ordinary two-thumb
 * rollover dropped the older letter and the letters that did arrive looked swapped.
 *
 * Kotest, not `org.junit.Test`: this project runs `useJUnitPlatform()` without the
 * junit-vintage engine, so JUnit 4 classes are compiled but never executed.
 */
class OverlapSettleTest : FunSpec({
    fun settles(
        state: KeyFlickGesture.State = KeyFlickGesture.State.DOWN,
        pending: KeyFlickGesture.Action = KeyFlickGesture.Action.NONE,
        insideKeyFace: Boolean = true,
    ) = KeyTapSettle.canSettle(state, pending, insideKeyFace)

    test("a held press inside its key settles even when the tap flag expired") {
        // Geometry, not the cumulative flag, is what the settle path consults now:
        // the flag is already false after a thumb rolled off and back on its key.
        assertTrue(settles())
    }

    test("a press outside its key face never settles") {
        assertFalse(settles(insideKeyFace = false))
    }

    test("a detected flick is not a tap") {
        for (action in listOf(
            KeyFlickGesture.Action.FLICK_UP,
            KeyFlickGesture.Action.FLICK_DOWN,
            KeyFlickGesture.Action.LOCK_FLICK_UP,
            KeyFlickGesture.Action.LOCK_FLICK_DOWN,
        )) {
            assertFalse(settles(pending = action))
        }
    }

    test("a long press is not a tap") {
        assertFalse(settles(state = KeyFlickGesture.State.LONG_PRESSED))
        assertFalse(settles(state = KeyFlickGesture.State.CANCELLED))
        assertFalse(settles(state = KeyFlickGesture.State.UP))
        assertFalse(settles(state = KeyFlickGesture.State.IDLE))
    }

    test("the key face excludes its right and bottom edges but keeps the gap fill") {
        // Left/top are inclusive, right/bottom exclusive, and the filled gap belongs
        // to the key: the hit test in the dispatcher already grants it.
        assertTrue(KeyTapSettle.isInsideKey(0f, 0f, 0f, 50f, 0f, 100f))
        assertFalse(KeyTapSettle.isInsideKey(50f, 50f, 0f, 50f, 0f, 100f))
        assertFalse(KeyTapSettle.isInsideKey(10f, 100f, 0f, 50f, 0f, 100f))
        assertFalse(KeyTapSettle.isInsideKey(-0.5f, 50f, 0f, 50f, 0f, 100f))
        assertTrue(KeyTapSettle.isInsideKey(-4f, 50f, -6f, 56f, 0f, 100f))
    }
})
