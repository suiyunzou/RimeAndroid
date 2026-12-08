// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.core.RimeApi
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.candidates.CandidateGlyphAssetSource
import com.liyu.ime.candidates.CandidateGlyphLoader
import com.liyu.ime.candidates.CandidatePolicy
import com.liyu.ime.candidates.IndexedCandidate
import com.osfans.trime.core.CandidateProto
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Probe for "commit a prefix candidate, the remaining syllables keep their own menu".
 *
 * Reproduces the reported `woqingchu` case: the strip must show the menu for the
 * leftover `qingchu` after 我 is committed, not the whole-sentence menu again.
 *
 * Read the dump with `adb logcat -d -s PrefixRemainderProbe:I`.
 */
@RunWith(AndroidJUnit4::class)
class PrefixRemainderProbeDeviceTest {
    private fun withEngine(
        prefixDiversity: Boolean = true,
        timeoutMs: Long = 300_000,
        test: suspend RimeApi.() -> Unit,
    ) = runBlocking {
        val name = "PrefixRemainderProbeDeviceTest"
        val preferences = AppPrefs.defaultInstance()
        val previousStorage = preferences.profile.dataStorageMode.getValue()
        preferences.profile.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
        val session = RimeDaemon.createSession(name)
        try {
            withTimeout(timeoutMs) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) {
                        delay(50)
                    }
                    val previousSchema = selectedSchemaId()
                    val options = listOf(
                        "ascii_mode",
                        "candidate_prefix_diversity",
                        "emoji",
                        "experimental_candidate_ranker",
                        "experimental_correction_context",
                        "short_correction",
                        "smart_correction",
                        "strict_local_repair_disabled",
                        "traditionalization",
                    ).associateWith { getRuntimeOption(it) }
                    try {
                        assertTrue("bundled wanxiang schema must be deployed", selectSchema("wanxiang"))
                        setRuntimeOption("ascii_mode", false)
                        setRuntimeOption("emoji", false)
                        setRuntimeOption("experimental_candidate_ranker", false)
                        setRuntimeOption("experimental_correction_context", false)
                        setRuntimeOption("short_correction", false)
                        setRuntimeOption("smart_correction", true)
                        setRuntimeOption("strict_local_repair_disabled", false)
                        setRuntimeOption("traditionalization", false)
                        setRuntimeOption("candidate_prefix_diversity", prefixDiversity)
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

    private suspend fun RimeApi.dumpMenu(input: String, limit: Int = 40): List<CandidateProto> {
        clearComposition()
        assertTrue("synthetic sequence must be handled: $input", simulateKeySequence(input))
        val candidates = getCandidates(0, limit)
        Log.i(TAG, "MENU input=$input total=${candidates.size} raw=${getRawInput()}")
        candidates.forEachIndexed { index, candidate ->
            Log.i(TAG, "MENU input=$input idx=$index text=${candidate.text} comment=${candidate.comment}")
        }
        return candidates.toList()
    }

    private suspend fun RimeApi.logState(phase: String, limit: Int = 12) {
        val composition = compositionCached
        Log.i(
            TAG,
            "$phase raw=${getRawInput()} preedit=${composition.preedit} " +
                "length=${composition.length} composing=${statusCached.isComposing} " +
                "candidates=${getCandidates(0, limit).joinToString("|") { it.text }}",
        )
    }

    /** Menu size for a plain two-syllable input; answers "are we truncating?". */
    @Test
    fun dumpCandidateCounts() = withEngine {
        for (input in listOf("qingchu", "wo", "qing", "qingchuxx")) {
            val menu = dumpMenu(input, 64)
            Log.i(TAG, "COUNT input=$input size=${menu.size} first8=${menu.take(8).joinToString("|") { it.text }}")
        }
        clearComposition()
    }

    /** Reported case: selecting 我 out of woqingchu must leave the qingchu menu. */
    @Test
    fun selectPrefixKeepsRemainderForWoQingchu() = withEngine {
        val input = "woqingchu"
        val menu = dumpMenu(input, 40)
        val leader = menu.firstOrNull()?.text.orEmpty()
        val index = menu.indexOfFirst { it.text == "我" }
            .takeIf { it >= 0 }
            ?: menu.indexOfFirst { it.text.length == 1 && leader.startsWith(it.text) }
        Log.i(TAG, "PICK input=$input leader=$leader size=${menu.size} pickIndex=$index")
        if (index >= 0) {
            Log.i(TAG, "PICK text=${menu[index].text}")
            val selected = selectCandidate(index, true)
            delay(150)
            Log.i(TAG, "AFTER selected=$selected")
            logState("AFTER input=$input")
            delay(150)
            logState("AFTER2 input=$input")
        }
        clearComposition()
    }

    /** Control case the existing probe already covers with prefix diversity on. */
    @Test
    fun selectPrefixKeepsRemainderForWoXiangni() = withEngine {
        val input = "woxiangni"
        val menu = dumpMenu(input, 40)
        val index = menu.indexOfFirst { it.text == "我" }
        Log.i(TAG, "PICK input=$input size=${menu.size} pickIndex=$index")
        if (index >= 0) {
            assertTrue(selectCandidate(index, true))
            delay(150)
            logState("AFTER input=$input")
        }
        clearComposition()
    }

    /**
     * Display policy against the real engine menu and the real shipped glyph tables.
     *
     * This is the device half of `CandidatePolicyTest`: the unit tests pin the pure
     * rules, this one proves the packaged assets actually load on device and that
     * the files the strip shows contain no Latin/traditional rows.
     */
    @Test
    fun displayPolicyFiltersEngineMenu() = withEngine {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val loader = CandidateGlyphLoader(CandidateGlyphAssetSource(assets))
        loader.ensureLoaded()
        val deadline = System.currentTimeMillis() + 15_000
        while (!loader.isFinished && System.currentTimeMillis() < deadline) delay(20)
        val glyphs = loader.current()
        Log.i(TAG, "GLYPHS traditional=${glyphs.traditionalCount} common=${glyphs.commonCount}")
        assertTrue("shipped glyph assets must load on device", !glyphs.isEmpty)

        val menu = dumpMenu("wo", 64)
        val indexed = menu.mapIndexed { index, candidate -> IndexedCandidate(index, candidate) }
        val rules = CandidatePolicy.Rules(chineseMode = true, simplified = true, rareDemotion = true)
        val visible = CandidatePolicy.apply(indexed, rules, glyphs, highlightedIndex = 0)
        Log.i(TAG, "POLICY in=${indexed.size} out=${visible.size} texts=${visible.joinToString("|") { it.candidate.text }}")
        assertTrue("display policy must keep rows", visible.isNotEmpty())
        assertTrue(
            "Chinese composition must not show pure Latin rows",
            visible.none { CandidatePolicy.isPureLatinCandidate(it.candidate.text) },
        )
        assertTrue(
            "Simplified mode must not show traditional rows",
            visible.none { CandidatePolicy.containsTraditional(it.candidate.text, glyphs) },
        )
        val firstRare = visible.indexOfFirst { CandidatePolicy.isRareCandidate(it.candidate.text, glyphs) }
        if (firstRare >= 0) {
            assertTrue(
                "rare rows must be a trailing run",
                visible.drop(firstRare).all { CandidatePolicy.isRareCandidate(it.candidate.text, glyphs) },
            )
        }
        clearComposition()
    }

    companion object {
        private const val TAG = "PrefixRemainderProbe"
    }
}
