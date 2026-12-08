// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import org.junit.Assert.*
import org.junit.Test

class CandidatePressGuardTest {
    @Test fun stableTouchResolvesTheOriginalBinding() {
        val guard = CandidatePressGuard<String>()
        guard.begin("甲")
        assertEquals("甲", guard.resolve("甲"))
    }

    @Test fun rebindBeforeReleaseNeverSelectsTheNewItem() {
        val guard = CandidatePressGuard<String>()
        guard.begin("甲")
        guard.rebind("乙")
        assertNull(guard.resolve("乙"))
        guard.rebind("甲")
        assertNull(guard.resolve("甲"))
    }

    @Test fun dragAndLongPressCancellationDoNotBecomeClicks() {
        val guard = CandidatePressGuard<String>()
        guard.begin("甲")
        guard.cancel()
        assertNull(guard.resolve("甲"))
    }

    @Test fun accessibilityAfterTouchCompletionUsesCurrentBinding() {
        val guard = CandidatePressGuard<String>()
        guard.begin("甲")
        guard.cancel()
        guard.finish()
        assertEquals("乙", guard.resolve("乙"))
        guard.begin("丙")
        assertEquals("丙", guard.resolve("丙"))
    }

    @Test fun emptyDownCannotAcquireACandidateHalfwayThrough() {
        val guard = CandidatePressGuard<String>()
        guard.begin(null)
        guard.rebind("甲")
        assertNull(guard.resolve("甲"))
    }
    @Test fun orphanAndOldUpsDoNotOwnTheCurrentCandidatePress() {
        val path = CandidateTouchPath(8f)
        assertFalse(path.owns(100, 150))
        assertTrue(path.begin(0, 200, 200, 10f, 10f))
        assertFalse(path.owns(100, 220))
        assertTrue(path.owns(200, 220))
        assertTrue(path.sample(220, 11f, 12f))
        // A resampled MOVE at 220 may be followed by a real UP at 210.
        assertTrue(path.owns(200, 210))
        assertTrue(path.sample(210, 11f, 12f))
        assertFalse(path.owns(200, 199))
        path.finish()
        assertFalse(path.owns(200, 230))
    }

    @Test fun rejectedCandidateMovementStaysCancelledAfterReturning() {
        val path = CandidateTouchPath(8f)
        assertTrue(path.begin(0, 100, 100, 10f, 10f))
        assertFalse(path.sample(120, 19f, 10f))
        assertFalse(path.sample(140, 10f, 10f))
        assertFalse(path.owns(100, 160))
    }

    @Test fun invalidCandidateCoordinatesAndTimesCannotProduceATap() {
        val path = CandidateTouchPath(8f)
        assertFalse(path.begin(0, 100, 100, Float.NaN, 10f))
        assertFalse(path.begin(0, 100, 99, 10f, 10f))
        assertTrue(path.begin(0, 100, 100, 10f, 10f))
        assertFalse(path.sample(110, Float.POSITIVE_INFINITY, 10f))
        assertFalse(path.owns(100, 120))
    }

    @Test fun aSecondFingerCancellationCannotSelectEitherReboundItem() {
        val path = CandidateTouchPath(8f)
        val guard = CandidatePressGuard<String>()
        assertTrue(path.begin(0, 100, 100, 10f, 10f))
        guard.begin("甲")
        // The unsplit parent delivers POINTER_DOWN to the original child.
        guard.cancel()
        path.finish()
        guard.rebind("乙")
        assertFalse(path.owns(100, 130))
        assertNull(guard.resolve("乙"))
        guard.finish()
        assertEquals("乙", guard.resolve("乙"))
    }

}
