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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Menu dump for the two candidate-side contract items that the frozen D13 set does
 * not cover: a complete parse that hides one dropped letter (`wokankanetan` should
 * reach 我侃侃而谈) and the tolerance the shipped `fuzz/` rules declare (`zongguo`
 * should reach 中国 through zh/z).
 *
 * Read with `adb logcat -d -s RepairMenuProbe:I`. The dump is logging only; the
 * assertions cover the engine contract (raw input round-trip, menu reachable), not
 * the exact menu, so the same test can run before and after a native rebuild and the
 * two dumps are compared by hand.
 */
@RunWith(AndroidJUnit4::class)
class RepairMenuProbeDeviceTest {
    private fun withEngine(timeoutMs: Long = 300_000, test: suspend RimeApi.() -> Unit) = runBlocking {
        val name = "RepairMenuProbeDeviceTest"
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
                        "candidate_key_repair",
                        "candidate_parse_repair",
                        "candidate_prefix_diversity",
                        "candidate_prefix_rank_legacy",
                        "candidate_prefix_wide",
                        "candidate_typo_prefix",
                        "emoji",
                        "experimental_candidate_ranker",
                        "experimental_correction_context",
                        "experimental_correction_context_reset",
                        "short_correction",
                        "short_correction_low_quality",
                        "short_correction_probe",
                        "smart_correction",
                        "smart_sensitive_input",
                        "strict_local_repair_disabled",
                        "strict_local_repair_probe",
                        "traditionalization",
                    ).associateWith { getRuntimeOption(it) }
                    try {
                        assertTrue("bundled wanxiang schema must be deployed", selectSchema("wanxiang"))
                        setRuntimeOption("ascii_mode", false)
                        setRuntimeOption("emoji", false)
                        setRuntimeOption("traditionalization", false)
                        setRuntimeOption("experimental_candidate_ranker", false)
                        setRuntimeOption("experimental_correction_context", false)
                        setRuntimeOption("experimental_correction_context_reset", false)
                        // The app's own defaults: every correction source the settings page
                        // ships enabled is enabled here too.
                        setRuntimeOption("short_correction", true)
                        setRuntimeOption("short_correction_low_quality", false)
                        setRuntimeOption("short_correction_probe", false)
                        setRuntimeOption("smart_correction", true)
                        setRuntimeOption("smart_sensitive_input", false)
                        setRuntimeOption("strict_local_repair_disabled", false)
                        setRuntimeOption("strict_local_repair_probe", false)
                        setRuntimeOption("candidate_prefix_diversity", true)
                        setRuntimeOption("candidate_prefix_rank_legacy", false)
                        setRuntimeOption("candidate_prefix_wide", false)
                        setRuntimeOption("candidate_parse_repair", true)
                        setRuntimeOption("candidate_key_repair", true)
                        setRuntimeOption("candidate_typo_prefix", true)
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

    private suspend fun RimeApi.dump(input: String, limit: Int = 40): List<String> {
        clearComposition()
        assertTrue("synthetic sequence must be handled: $input", simulateKeySequence(input))
        assertEquals(input, getRawInput())
        val candidates = getCandidates(0, limit)
        Log.i(TAG, "BEGIN input=$input count=${candidates.size}")
        candidates.forEachIndexed { index, candidate ->
            Log.i(
                TAG,
                "CAND input=$input idx=$index text=${candidate.text.replace("\n", "\\n")} " +
                    "comment=${candidate.comment.replace("\n", "\\n")}",
            )
        }
        Log.i(TAG, "END input=$input")
        clearComposition()
        return candidates.map { it.text }
    }

    @Test
    fun dumpRepairAndToleranceMenus() = withEngine {
        for (input in INPUTS) dump(input)
    }

    private companion object {
        const val TAG = "RepairMenuProbe"

        /**
         * The first two are the reported case: a complete parse that hides a dropped
         * letter. The middle pair isolates the zh/z tolerance, the last three are
         * controls that must not change.
         */
        val INPUTS = listOf(
            "wokankanetan",
            "wozhendezhidao",
            "wozjendezhidao",
            "zongguo",
            "zhongguo",
            "dexjaoguo",
            "zhognguo",
            "penyou",
            "zhongguore",
            "womwnde",
            "nihaoma",
            "woxiangni",
        )
    }
}
