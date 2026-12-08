// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Touch-order bookkeeping. These counters are the only evidence a device session can
 * produce for "the letters arrived in the wrong order", so they must be exact and they
 * must keep working while the FASTTYPE log is off.
 *
 * Kotest, not `org.junit.Test`: this project runs `useJUnitPlatform()` without the
 * junit-vintage engine, so JUnit 4 classes are compiled but never executed.
 */
class TouchOrderMetricsTest : FunSpec({
    beforeTest {
        FluencyMetrics.resetSamples()
        FastTypeTrace.setEnabled(false)
    }

    test("press order is allocated whether or not logging is on") {
        val first = FastTypeTrace.nextPressSeq()
        val second = FastTypeTrace.nextPressSeq()
        assertTrue(second > first)

        FastTypeTrace.setEnabled(true)
        val third = FastTypeTrace.nextPressSeq()
        FastTypeTrace.setEnabled(false)
        val fourth = FastTypeTrace.nextPressSeq()
        assertTrue(third > second)
        assertTrue(fourth > third)
        assertFalse(FastTypeTrace.isEnabled)
    }

    test("a commit older than the last one is one order break") {
        FluencyMetrics.noteLetterCommit(1)
        FluencyMetrics.noteLetterCommit(2)
        assertTrue(FluencyMetrics.summary().contains("顺序违例 0"))

        // The second thumb lifted first: press 1 arrives after press 2 was committed.
        FluencyMetrics.noteLetterCommit(1)
        assertTrue(FluencyMetrics.summary().contains("顺序违例 1"))
    }

    test("settles drops and stale events are counted separately") {
        FluencyMetrics.noteSettleAttempt()
        FluencyMetrics.noteSettleAttempt()
        FluencyMetrics.noteSettleCommitted()
        FluencyMetrics.noteDroppedTap()
        FluencyMetrics.noteDroppedTap()
        FluencyMetrics.noteDroppedTap()
        FluencyMetrics.noteStaleEvent()

        val summary = FluencyMetrics.summary()
        assertTrue(summary.contains("重叠结算：1/2 次成功"))
        assertTrue(summary.contains("丢字母 3"))
        assertTrue(summary.contains("迟到事件 1"))
    }

    test("an invalid press seq never breaks the ordering counter") {
        FluencyMetrics.noteLetterCommit(0)
        FluencyMetrics.noteLetterCommit(-4)
        assertTrue(FluencyMetrics.summary().contains("触控顺序：暂无样本"))
    }

    test("reset clears every touch counter") {
        FluencyMetrics.noteSettleAttempt()
        FluencyMetrics.noteDroppedTap()
        FluencyMetrics.noteStaleEvent()
        FluencyMetrics.noteLetterCommit(2)
        FluencyMetrics.noteLetterCommit(1)
        assertFalse(FluencyMetrics.summary().contains("触控顺序：暂无样本"))

        FluencyMetrics.resetSamples()
        assertTrue(FluencyMetrics.summary().contains("触控顺序：暂无样本"))
    }
})
