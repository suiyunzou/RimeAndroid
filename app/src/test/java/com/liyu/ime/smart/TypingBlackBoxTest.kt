// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.osfans.trime.core.CandidateProto
import io.kotest.core.spec.style.FunSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * 黑匣子回合的记录口径。
 *
 * Kotest, not `org.junit.Test`: this project runs `useJUnitPlatform()` without the
 * junit-vintage engine, so JUnit 4 classes are compiled but never executed.
 */
class TypingBlackBoxTest : FunSpec({
    var dir: File? = null

    beforeTest {
        OfflinePrivacyPolicy.finishEditor()
        dir = createTempDirectory("rime-black-box").toFile()
        TypingBlackBox.storageDir = dir
        TypingBlackBox.clearAll()
        TypingBlackBox.enabled = true
        TypingBlackBox.autoSnapshotEnabled = true
        TypingBlackBox.showCandidateSourceBadge = true
        TypingBlackBox.showQuickReportButton = true
    }

    afterTest {
        dir?.deleteRecursively()
        dir = null
        TypingBlackBox.storageDir = null
        TypingBlackBox.clearAll()
    }

    test("candidate source classifier distinguishes missing letter correction fuzzy and exact") {
        val missingLetter = CandidateProto(
            text = "我侃侃而谈",
            comment = "\u2063local:correction|wokankanetan|wǒ kǎn kǎn ér tán",
            label = "2",
        )
        assertEquals(
            CandidateSourceClassifier.Source.MISSING_LETTER,
            CandidateSourceClassifier.classify(missingLetter, "wokankanetan"),
        )
        assertEquals("补字母", CandidateSourceClassifier.badgeOf(missingLetter, "wokankanetan"))

        val neighborRepair = CandidateProto(
            text = "我们的",
            comment = "\u2063local:correction|womwnde|wǒ men de",
            label = "1",
        )
        assertEquals(
            CandidateSourceClassifier.Source.CORRECTION,
            CandidateSourceClassifier.classify(neighborRepair, "womwnde"),
        )
        assertEquals("纠错", CandidateSourceClassifier.badgeOf(neighborRepair, "womwnde"))

        val fuzzyCand = CandidateProto(
            text = "中国",
            comment = "zhōng guó",
            label = "2",
        )
        assertEquals(
            CandidateSourceClassifier.Source.FUZZY,
            CandidateSourceClassifier.classify(fuzzyCand, "zongguo"),
        )
        assertEquals("模糊", CandidateSourceClassifier.badgeOf(fuzzyCand, "zongguo"))

        val exactCand = CandidateProto(
            text = "中国",
            comment = "zhōngguó",
            label = "1",
        )
        assertEquals(
            CandidateSourceClassifier.Source.EXACT,
            CandidateSourceClassifier.classify(exactCand, "zhongguo"),
        )
    }

    test("full round records touch engine candidates and deep selection auto captures") {
        TypingBlackBox.noteTouchKey(seq = 1, code = "z", dxRatio = 0.12f, dyRatio = -0.05f, holdMs = 45, downTimeMs = 100, upTimeMs = 145)
        TypingBlackBox.noteTouchKey(seq = 2, code = "o", dxRatio = -0.08f, dyRatio = 0.04f, holdMs = 50, downTimeMs = 130, upTimeMs = 180, settled = true)
        TypingBlackBox.noteCompositionLatency(18L)

        val candidates = arrayOf(
            CandidateProto("总过", "zǒng guò", "1"),
            CandidateProto("纵果", "zòng guǒ", "2"),
            CandidateProto("中国", "zhōng guó", "3"),
        )
        TypingBlackBox.noteEngineSnapshot(
            schemaId = "wanxiang",
            rawInput = "zongguo",
            preedit = "zong guo",
            caretPos = 7,
            candidates = candidates,
        )
        TypingBlackBox.noteCandidateSelected(2, "中国")
        TypingBlackBox.noteCommitLatency(8L)
        TypingBlackBox.noteCommit("中国")

        val history = TypingBlackBox.snapshotHistoryForTest()
        assertEquals(1, history.size)
        val round = history.single()
        assertEquals(TypingBlackBox.Outcome.COMMIT_ALT, round.outcome)
        assertEquals(2, round.selectedIndex)
        assertEquals("中国", round.committedText)
        assertEquals(15L, round.keys[1].overlapMs)
        assertEquals("fuzzy", round.topCandidates[2].sourceTag)
        assertNotNull(round.autoCapturedReason)
        assertTrue(round.autoCapturedReason!!.startsWith("deep_candidate"))

        val exported = TypingBlackBox.exportJsonLines()
        assertTrue(exported.contains("\"maxRaw\":\"zongguo\""))
        assertTrue(exported.contains("\"committed\":\"中国\""))
        assertTrue(exported.contains("\"src\":\"fuzzy\""))
    }

    test("backspace abandoned rewrite is detected and auto captured") {
        for ((idx, ch) in "wokankan".withIndex()) {
            TypingBlackBox.noteTouchKey(seq = idx + 1, code = ch.toString())
        }
        TypingBlackBox.noteEngineSnapshot(
            schemaId = "wanxiang",
            rawInput = "wokankan",
            preedit = "wo kan kan",
            caretPos = 8,
            candidates = arrayOf(CandidateProto("我看看", "", "1")),
        )
        repeat(8) {
            TypingBlackBox.noteTouchKey(seq = 0, code = "DEL")
        }
        TypingBlackBox.noteEngineSnapshot(
            schemaId = "wanxiang",
            rawInput = "",
            preedit = "",
            caretPos = 0,
            candidates = emptyArray(),
        )

        val history = TypingBlackBox.snapshotHistoryForTest()
        assertEquals(1, history.size)
        val round = history.single()
        assertEquals(TypingBlackBox.Outcome.ABANDONED_BACKSPACE, round.outcome)
        assertEquals("abandoned_rewrite", round.autoCapturedReason)
    }

    test("a neighbor replacement candidate is recorded as a substitution") {
        // 邻键裁定候选命中时记 sub:true（实际是否改字由开关决定，默认关闭），
        // 供新数据集统计误伤率。
        TypingBlackBox.noteTouchKey(
            seq = 1, code = "k", dxRatio = 0.49f, dyRatio = -0.14f, holdMs = 88,
            edgeAlt = "l", substituted = true,
        )
        TypingBlackBox.noteTouchKey(seq = 2, code = "e", dxRatio = -0.48f, dyRatio = -0.13f, holdMs = 103, edgeAlt = "w")
        TypingBlackBox.noteEngineSnapshot(
            schemaId = "wanxiang",
            rawInput = "nilibulihai",
            preedit = "ni li bu li hai",
            caretPos = 11,
            candidates = arrayOf(CandidateProto("你厉不厉害", "", "1")),
        )

        val exported = TypingBlackBox.exportJsonLines()
        assertTrue(exported.contains("\"k\":\"k\",\"dx\":0.49"))
        assertTrue(exported.contains("\"alt\":\"l\",\"sub\":true"))
        // 只发提示、没有改判的样本不带 sub 字段。
        assertTrue(exported.contains("\"alt\":\"w\"}"))
        assertFalse(exported.contains("\"alt\":\"w\",\"sub\""))
    }

    test("sensitive editor suspends all recording") {
        // Password variation
        OfflinePrivacyPolicy.updateEditor(0x81, 0)
        assertTrue(OfflinePrivacyPolicy.sensitiveEditor)

        TypingBlackBox.noteTouchKey(seq = 1, code = "a")
        TypingBlackBox.noteEngineSnapshot(
            schemaId = "wanxiang",
            rawInput = "a",
            preedit = "a",
            caretPos = 1,
            candidates = arrayOf(CandidateProto("啊", "", "1")),
        )
        TypingBlackBox.noteCommit("啊")

        assertTrue(TypingBlackBox.snapshotHistoryForTest().isEmpty())
        assertFalse(TypingBlackBox.exportJsonLines().contains("啊"))
    }
})
