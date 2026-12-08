// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TypingPreviewTest {
    private fun input(raw: String = "", caret: Int = raw.length, schema: String = "wanxiang", ascii: Boolean = false) =
        ConfirmedInput(raw, caret, schema, ascii)

    private fun seeded(raw: String = "") = TypingPreview().apply { confirm(barrier(7), input(raw)) }

    @Test fun fastTypingStaysInOrderWhileNativeConfirmsEachPrefix() {
        val preview = seeded()
        val spelling = "jintianwomenquchifanranhouqugongyuanpabuzuihouyiqihuijia"
        val tokens = spelling.map { requireNotNull(preview.accept(7, it)) }
        assertEquals(spelling, preview.text())
        assertTrue(preview.isCandidateRefreshing)
        assertFalse(preview.confirm(tokens.last(), input(spelling)))
        for ((i, token) in tokens.dropLast(1).withIndex()) {
            assertTrue(preview.confirm(token, input(spelling.substring(0, i + 1))))
            assertEquals(spelling, preview.text())
            assertTrue(preview.isCandidateRefreshing)
        }
        assertTrue(preview.confirm(tokens.last(), input(spelling)))
        assertNull(preview.text())
        assertFalse(preview.isCandidateRefreshing)
    }

    @Test fun controlRequiresFreshBaselineBeforeNextGroup() {
        val preview = seeded("ni")
        val old = requireNotNull(preview.accept(7, 'h'))
        assertEquals("nih", preview.text())
        val backspace = preview.barrier(7)
        val next = requireNotNull(preview.accept(7, 'a'))
        assertNull(preview.text())
        assertTrue(preview.isCandidateRefreshing)
        assertFalse(preview.confirm(old, input("nih")))
        assertFalse(preview.confirm(next, input("na")))
        assertTrue(preview.confirm(backspace, input("n")))
        assertEquals("na", preview.text())
        assertTrue(preview.confirm(next, input("na")))
        assertFalse(preview.isCandidateRefreshing)
    }

    @Test fun newerControlAndNewEditorRejectOldConfirmations() {
        val preview = seeded()
        val old = requireNotNull(preview.accept(7, 'n'))
        val older = preview.barrier(7)
        val newer = preview.barrier(7)
        assertFalse(preview.confirm(older, input("n")))
        assertTrue(preview.isCandidateRefreshing)
        preview.reset(8)
        assertFalse(preview.confirm(newer, input("n")))
        assertFalse(preview.confirm(old, input("n")))
        assertNull(preview.accept(7, 'i'))
        assertNull(preview.text())
        assertFalse(preview.isCandidateRefreshing)
        val fresh = preview.barrier(8)
        assertTrue(preview.confirm(fresh, input()))
        assertNotNull(preview.accept(8, 'h'))
        assertEquals("h", preview.text())
    }

    @Test fun usesActualRawAndDiscardsPreviewOnFailureOrUnsafeInput() {
        val preview = seeded("a")
        val a = requireNotNull(preview.accept(7, 'b'))
        val b = requireNotNull(preview.accept(7, 'c'))
        assertTrue(preview.confirm(a, input("n'hao")))
        assertEquals("n'haoc", preview.text())
        assertTrue(preview.confirm(b, null))
        assertNull(preview.text())
        assertNull(preview.accept(7, 'x'))
        for (unsafe in listOf(input("h", 0), input("ü"), input("a1"), input(ascii = true), input(schema = "other"))) {
            val barrier = preview.barrier(7)
            assertTrue(preview.confirm(barrier, unsafe))
            assertNull(preview.accept(7, 'z'))
            assertNull(preview.text())
        }
        assertTrue(preview.confirm(preview.barrier(7), input()))
        assertNull(preview.accept(7, 'A'))
        assertNull(preview.accept(7, '1'))
    }

    @Test fun unavailableOrPartiallyConvertedPreeditIsNeverProjectedAsRaw() {
        assertTrue(input("").isUnconverted(null, 0))
        assertTrue(input("nihao").isUnconverted("ni hao", 0))
        assertTrue(input("xi'an").isUnconverted("xi’an", 0))
        assertFalse(input("nihao").isUnconverted("你hao", 0))
        assertFalse(input("nihao").isUnconverted("ni hao", 2))
        assertFalse(input("nihao").isUnconverted(null, 0))
    }

    @Test fun usesConfirmedSyllableBreaksWhileKeepingTypedSuffix() {
        val preview = seeded()
        val confirmed = input("nishuo").copy(preedit = "ni shuo\u2038")
        assertTrue(preview.confirm(preview.barrier(7), confirmed))
        val h = requireNotNull(preview.accept(7, 'h'))
        requireNotNull(preview.accept(7, 'a'))
        assertEquals("ni shuoha", preview.text())
        assertTrue(preview.confirm(h, input("nishuoh").copy(preedit = "ni shuo h\u2038")))
        assertEquals("ni shuo ha", preview.text())
    }

    @Test fun preservesRawSpellingWhenTheNativeCandidateCorrectsIt() {
        val preview = seeded()
        assertTrue(preview.confirm(preview.barrier(7), input("nihso").copy(preedit = "ni hao\u2038")))
        requireNotNull(preview.accept(7, 'r'))
        assertEquals("nihsor", preview.text())
    }

    @Test fun defaultSoftCursorDoesNotDropAnInProgressPreview() {
        val preview = seeded()
        val n = requireNotNull(preview.accept(7, 'n'))
        requireNotNull(preview.accept(7, 'i'))
        assertTrue(preview.confirm(n, input("n").takeIf { it.isUnconverted("n\u2038", 0) }))
        assertEquals("ni", preview.text())
        assertTrue(preview.isCandidateRefreshing)
        assertTrue(input("nihao").isUnconverted("ni hao\u2038", 0))
        assertFalse(input("nihao").isUnconverted("ni\u2038hao", 0))
        assertFalse(input("nihao").isUnconverted("ni hao\u2038\u2038", 0))
        assertFalse(input("nihao").isUnconverted("你hao\u2038", 1))
        assertFalse(input("nihao").isUnconverted("ni hao\u2038", 2))
    }

    @Test fun correctedNativeSpellingKeepsRawPreviewButRejectsSelectedAsciiPrefix() {
        val preview = seeded("jintian")
        val w = requireNotNull(preview.accept(7, 'w'))
        requireNotNull(preview.accept(7, 'o'))
        assertTrue(preview.confirm(w, input("jintianw").takeIf {
            it.isUnconverted("jin tia wn\u2038", 0)
        }))
        assertEquals("jintianwo", preview.text())
        assertTrue(preview.isCandidateRefreshing)
        assertTrue(input("nv").isUnconverted("nü\u2038", 0))
        assertFalse(input("nihao").isUnconverted("ni hoa\u2038", 2))
        assertFalse(input("nihao").isUnconverted("   '’\u2038", 0))
        assertFalse(input("nihao").isUnconverted("ni🙂hao\u2038", 0))
    }
    @Test fun cancellingAnUnstartedFutureLetterNeverBlocksEarlierOrLaterAcknowledgements() {
        val preview = seeded()
        val n = requireNotNull(preview.accept(7, 'n'))
        val i = requireNotNull(preview.accept(7, 'i'))
        val a = requireNotNull(preview.accept(7, 'a'))
        assertTrue(preview.abandon(i))
        assertFalse(preview.abandon(i))
        assertFalse(preview.confirm(i, input("ni")))
        assertTrue(preview.isCandidateRefreshing)
        assertNull(preview.text())
        assertTrue(preview.confirm(n, input("n")))
        assertNull(preview.text())
        assertTrue(preview.confirm(a, input("na")))
        assertFalse(preview.isCandidateRefreshing)
        assertNotNull(preview.accept(7, 'o'))
        assertEquals("nao", preview.text())
    }

    @Test fun cancellingAnUnstartedBarrierCannotStrandPendingLetters() {
        val preview = seeded()
        val old = requireNotNull(preview.accept(7, 'n'))
        val barrier = preview.barrier(7)
        val next = requireNotNull(preview.accept(7, 'a'))
        assertTrue(preview.abandon(barrier))
        assertFalse(preview.confirm(barrier, input()))
        assertTrue(preview.isCandidateRefreshing)
        assertNull(preview.text())
        assertTrue(preview.abandon(next))
        assertTrue(preview.isCandidateRefreshing)
        assertFalse(preview.confirm(old, input("n")))
        assertFalse(preview.isCandidateRefreshing)
        assertNull(preview.text())
    }
}
