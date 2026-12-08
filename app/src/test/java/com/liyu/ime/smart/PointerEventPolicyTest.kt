// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.view.MotionEvent
import io.kotest.core.spec.style.FunSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * T5：迟到事件归属校验。
 *
 * Kotest, not `org.junit.Test`: this project runs `useJUnitPlatform()` without the
 * junit-vintage engine, so JUnit 4 classes are compiled but never executed.
 */
class PointerEventPolicyTest : FunSpec({
    test("palm rejection cancels only the released stream") {
        assertEquals(MotionEvent.ACTION_CANCEL, PointerEventPolicy.releaseAction(MotionEvent.FLAG_CANCELED))
        assertEquals(MotionEvent.ACTION_UP, PointerEventPolicy.releaseAction(0))
    }

    test("an old release cannot finish a new gesture with the same pointer id") {
        assertFalse(PointerEventPolicy.belongsToGesture(200, 210, 100, 220))
        assertFalse(PointerEventPolicy.belongsToGesture(200, 210, 200, 205))
        assertTrue(PointerEventPolicy.belongsToGesture(200, 210, 200, 220))
        assertFalse(PointerEventPolicy.belongsToGesture(-1, 210, 200, 220))
    }

    test("a resampled move does not make a real earlier up stale") {
        assertTrue(PointerEventPolicy.belongsToGesture(10, 10, 10, 25))
        assertTrue(PointerEventPolicy.belongsToGesture(10, 10, 10, 24))
        // A second pointer born at 23 cannot consume a sample from before its DOWN.
        assertFalse(PointerEventPolicy.belongsToGesture(10, 23, 10, 22))
        assertTrue(PointerEventPolicy.belongsToGesture(10, 23, 10, 24))
    }
})
