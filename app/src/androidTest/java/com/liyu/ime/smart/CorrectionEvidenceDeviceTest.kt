// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.liyu.core.RimeApi
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.data.prefs.AppPrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Emulator regression for the correction evidence filter.
 *
 * [CorrectionEvidenceDeviceTest] compares the visible native candidates with
 * diagnostics off, on, and off again. All input is synthetic.
 */
@RunWith(AndroidJUnit4::class)
class CorrectionEvidenceDeviceTest {
    private data class VisibleCandidate(
        val index: Int,
        val text: String,
        val comment: String,
        val label: String,
    )

    private fun withEngine(test: suspend RimeApi.() -> Unit) = runBlocking {
        val name = "CorrectionEvidenceDeviceTest"
        val preferences = AppPrefs.defaultInstance()
        val previousStorage = preferences.profile.dataStorageMode.getValue()
        // The isolated debug package has no external Rime tree yet. Use its
        // bundled app storage for this test, then restore the device state.
        preferences.profile.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
        val session = RimeDaemon.createSession(name)
        try {
            withTimeout(180_000) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) {
                        delay(50)
                    }
                    val previousSchema = selectedSchemaId()
                    val options = listOf(
                        "ascii_mode",
                        "correction_diagnostics",
                        "emoji",
                        "experimental_candidate_ranker",
                        "experimental_correction_context",
                        "experimental_correction_context_reset",
                        "smart_correction",
                        "smart_sensitive_input",
                        "traditionalization",
                    ).associateWith { getRuntimeOption(it) }
                    try {
                        assertTrue("bundled wanxiang schema must be deployed", selectSchema("wanxiang"))
                        setRuntimeOption("ascii_mode", false)
                        setRuntimeOption("correction_diagnostics", false)
                        setRuntimeOption("emoji", false)
                        setRuntimeOption("experimental_candidate_ranker", false)
                        setRuntimeOption("experimental_correction_context", false)
                        setRuntimeOption("experimental_correction_context_reset", false)
                        setRuntimeOption("smart_correction", true)
                        setRuntimeOption("smart_sensitive_input", false)
                        setRuntimeOption("traditionalization", false)
                        clearComposition()
                        test()
                    } finally {
                        clearComposition()
                        options.forEach { (option, value) -> setRuntimeOption(option, value) }
                        selectSchema(previousSchema)
                    }
                }
            }
        } finally {
            RimeDaemon.destroySession(name)
            preferences.profile.dataStorageMode.setValue(previousStorage)
        }
    }

    private suspend fun RimeApi.capture(
        diagnostics: Boolean,
        keySequence: String,
        mixedCaps: String = "",
    ): List<VisibleCandidate> {
        prepareCapture(diagnostics, keySequence, mixedCaps)
        return getCandidates(0, CANDIDATE_WINDOW_SIZE).mapIndexed { index, candidate ->
            VisibleCandidate(
                index = index,
                text = candidate.text,
                comment = candidate.comment,
                label = candidate.label,
            )
        }
    }

    private suspend fun RimeApi.captureAll(
        diagnostics: Boolean,
        keySequence: String,
        mixedCaps: String = "",
    ): List<VisibleCandidate> {
        prepareCapture(diagnostics, keySequence, mixedCaps)
        val all = mutableListOf<VisibleCandidate>()
        var startIndex = 0
        var pages = 0
        var exhausted = false
        while (pages < MAX_CANDIDATE_PAGES) {
            val page = getCandidates(startIndex, CANDIDATE_PAGE_SIZE)
            if (page.isEmpty()) {
                exhausted = true
                break
            }
            page.forEachIndexed { offset, candidate ->
                all += VisibleCandidate(
                    index = startIndex + offset,
                    text = candidate.text,
                    comment = candidate.comment,
                    label = candidate.label,
                )
            }
            startIndex += page.size
            pages += 1
            if (page.size < CANDIDATE_PAGE_SIZE) {
                exhausted = true
                break
            }
        }
        assertTrue("candidate stream exceeded the pagination guard", exhausted)
        assertTrue(
            "the complete-stream capture must exercise pagination; pages=$pages",
            pages >= 2,
        )
        Log.i(
            TAG,
            "full candidate stream input=$keySequence pages=$pages count=${all.size} " +
                "distinct=${all.map { it.text }.toSet().size}",
        )
        return all
    }

    private suspend fun RimeApi.prepareCapture(
        diagnostics: Boolean,
        keySequence: String,
        mixedCaps: String,
    ) {
        setRuntimeOption("correction_diagnostics", diagnostics)
        clearComposition()
        assertTrue("synthetic sequence must be handled: $keySequence", simulateKeySequence(keySequence))
        assertEquals(keySequence, getRawInput())
        for (letter in mixedCaps) {
            assertTrue("protected key $letter", processVerbatimLetter(letter))
        }
        if (mixedCaps.isNotEmpty()) assertEquals(keySequence + mixedCaps, getRawInput())
    }

    private fun List<VisibleCandidate>.evidenceCounts() =
        groupingBy { it.text to it.comment }.eachCount()

    private suspend fun RimeApi.assertStable(
        label: String,
        keySequence: String,
        mixedCaps: String = "",
    ) {
        val off = capture(false, keySequence, mixedCaps)
        val on = capture(true, keySequence, mixedCaps)
        val offAgain = capture(false, keySequence, mixedCaps)
        assertTrue("$label must produce visible candidates", off.isNotEmpty())
        assertEquals("$label changed between diagnostics-off runs", off, offAgain)
        assertEquals("$label changed when diagnostics were enabled", off, on)
        Log.i(
            TAG,
            "stable label=$label count=${off.size} firstText=${off.first().text} " +
                "firstComment=${off.first().comment} firstLabel=${off.first().label}",
        )
    }

    @Test
    fun rankerToggleKeepsExactOrderAndFuzzyCandidateSet() = withEngine {
        val exactOff = capture(false, "nihao")
        setRuntimeOption("experimental_candidate_ranker", true)
        val exactOn = capture(false, "nihao")
        setRuntimeOption("experimental_candidate_ranker", false)
        val exactOffAgain = capture(false, "nihao")
        assertTrue("exact input must produce visible candidates", exactOff.isNotEmpty())
        assertEquals("ranker must not reorder an exact first candidate", exactOff, exactOn)
        assertEquals("ranker must restore exact order when disabled", exactOff, exactOffAgain)

        val fuzzyOff = capture(false, "nihaoo")
        setRuntimeOption("experimental_candidate_ranker", true)
        val fuzzyOn = capture(false, "nihaoo")
        setRuntimeOption("experimental_candidate_ranker", false)
        assertTrue("fuzzy input must produce visible candidates", fuzzyOff.isNotEmpty())
        val fuzzyOffTexts = fuzzyOff.map { it.text }
        val fuzzyOnTexts = fuzzyOn.map { it.text }
        val fuzzyOffSet = fuzzyOffTexts.toSet()
        val fuzzyOnSet = fuzzyOnTexts.toSet()
        val missing = fuzzyOffSet - fuzzyOnSet
        val added = fuzzyOnSet - fuzzyOffSet
        val fuzzyOffCounts = fuzzyOffTexts.groupingBy { it }.eachCount()
        val fuzzyOnCounts = fuzzyOnTexts.groupingBy { it }.eachCount()
        val fuzzyOffDuplicates = fuzzyOffCounts.filterValues { it > 1 }
        val fuzzyOnDuplicates = fuzzyOnCounts.filterValues { it > 1 }
        val fuzzyOffDuplicatePositions =
            fuzzyOffTexts.withIndex().groupBy({ it.value }, { it.index }).filterValues { it.size > 1 }
        val fuzzyOnDuplicatePositions =
            fuzzyOnTexts.withIndex().groupBy({ it.value }, { it.index }).filterValues { it.size > 1 }
        Log.i(
            TAG,
            "ranker fuzzy offCount=${fuzzyOff.size} onCount=${fuzzyOn.size} " +
                "offDistinct=${fuzzyOffSet.size} onDistinct=${fuzzyOnSet.size} " +
                "missing=$missing added=$added offDuplicates=$fuzzyOffDuplicates " +
                "onDuplicates=$fuzzyOnDuplicates offDuplicatePositions=$fuzzyOffDuplicatePositions " +
                "onDuplicatePositions=$fuzzyOnDuplicatePositions firstOff=${fuzzyOff.first().text} " +
                "firstOn=${fuzzyOn.first().text}",
        )
        assertEquals(
            "ranker must not drop or add candidates; missing=$missing added=$added",
            fuzzyOffSet,
            fuzzyOnSet,
        )
        assertEquals(
            "the first-page probe must not return a short window",
            CANDIDATE_WINDOW_SIZE,
            fuzzyOff.size,
        )
        assertEquals(fuzzyOff.size, fuzzyOn.size)
        assertEquals("ranker must preserve the leading fuzzy candidate", fuzzyOff.first(), fuzzyOn.first())
    }

    @Test
    fun rankerTogglePreservesCompleteCandidateMultiset() = withEngine {
        val fuzzyOff = captureAll(false, "nihaoo")
        setRuntimeOption("experimental_candidate_ranker", true)
        val fuzzyOn = captureAll(false, "nihaoo")
        setRuntimeOption("experimental_candidate_ranker", false)
        val fuzzyOffAgain = captureAll(false, "nihaoo")

        val offCounts = fuzzyOff.evidenceCounts()
        val onCounts = fuzzyOn.evidenceCounts()
        val offTextCounts = fuzzyOff.map { it.text }.groupingBy { it }.eachCount()
        val onTextCounts = fuzzyOn.map { it.text }.groupingBy { it }.eachCount()
        val offAgainTextCounts = fuzzyOffAgain.map { it.text }.groupingBy { it }.eachCount()
        val missing = offCounts
            .filter { (evidence, count) -> count > (onCounts[evidence] ?: 0) }
        val added = onCounts
            .filter { (evidence, count) -> count > (offCounts[evidence] ?: 0) }
        Log.i(
            TAG,
            "ranker full stream offCount=${fuzzyOff.size} onCount=${fuzzyOn.size} " +
                "offAgainCount=${fuzzyOffAgain.size} offDistinct=${offCounts.size} " +
                "onDistinct=${onCounts.size} missingObjects=$missing addedObjects=$added " +
                "firstOff=${fuzzyOff.first().text} firstOn=${fuzzyOn.first().text}",
        )
        assertTrue("fuzzy input must produce a complete candidate stream", fuzzyOff.isNotEmpty())
        assertEquals(
            "ranker must preserve the complete candidate count",
            fuzzyOff.size,
            fuzzyOn.size,
        )
        assertEquals(
            "ranker must preserve the complete candidate text multiset",
            offTextCounts,
            onTextCounts,
        )
        assertEquals(
            "ranker must preserve the complete candidate text/comment multiset; " +
                "missing=$missing added=$added",
            offCounts,
            onCounts,
        )
        assertEquals(
            "disabling the ranker must restore the complete candidate text multiset",
            offTextCounts,
            offAgainTextCounts,
        )
        assertEquals(
            "disabling the ranker must restore the complete candidate stream in order",
            fuzzyOff,
            fuzzyOffAgain,
        )
        assertEquals(
            "ranker must preserve the leading complete-stream candidate",
            fuzzyOff.first().text to fuzzyOff.first().comment,
            fuzzyOn.first().text to fuzzyOn.first().comment,
        )
    }

    @Test
    fun sensitiveInputBypassesRankerAndContextResetIsConsumed() = withEngine {
        setRuntimeOption("smart_sensitive_input", true)
        try {
            val sensitiveOff = capture(false, "nihaoo")
            setRuntimeOption("experimental_candidate_ranker", true)
            val sensitiveOn = capture(false, "nihaoo")
            assertTrue("sensitive input must still produce candidates", sensitiveOff.isNotEmpty())
            assertEquals(
                "sensitive input must bypass the experimental ranker",
                sensitiveOff,
                sensitiveOn,
            )
        } finally {
            setRuntimeOption("experimental_candidate_ranker", false)
            setRuntimeOption("smart_sensitive_input", false)
        }

        val contextOff = capture(false, "tianqi")
        setRuntimeOption("experimental_correction_context", true)
        setRuntimeOption("experimental_correction_context_reset", true)
        val contextOn = capture(false, "tianqi")
        assertTrue("context input must produce candidates", contextOff.isNotEmpty())
        assertEquals("empty context must pass through unchanged", contextOff, contextOn)
        assertFalse(
            "Lua must consume the one-shot context reset",
            getRuntimeOption("experimental_correction_context_reset"),
        )
        setRuntimeOption("experimental_correction_context", false)
    }

    @Test
    fun diagnosticsDoNotChangeVisibleCandidates() = withEngine {
        assertStable("exact", "nihao")
        assertStable("insertion", "nihaoo")
        assertStable("transpose", "nihoa")
        assertStable(
            "long sentence",
            "jintianwomenquchifanranhouqugongyuanpabuzuihouyiqihuijia",
        )
        assertStable("mixed caps", "nihao", "ABC")

        setRuntimeOption("smart_sensitive_input", true)
        try {
            assertStable("sensitive", "nihao")
        } finally {
            setRuntimeOption("smart_sensitive_input", false)
        }
    }

    companion object {
        private const val TAG = "CorrectionEvidenceDeviceTest"
        private const val CANDIDATE_WINDOW_SIZE = 100
        private const val CANDIDATE_PAGE_SIZE = 64
        private const val MAX_CANDIDATE_PAGES = 64
    }
}
