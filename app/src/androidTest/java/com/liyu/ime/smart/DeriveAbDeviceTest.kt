// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.core.RimeApi
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.data.prefs.AppPrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S1 attribution: what the speller's fuzzy `derive` set does to the live engine.
 *
 * Runs the same fixture twice on the debug install (`-e arm a|b`), once with the
 * deployed fuzzy patch and once without it, and logs one line per input so
 * `parse_derive_ab.py` can diff the arms. Clean pairs come from the shipped
 * dictionary (a clean input is one the engine should already get right); typos
 * come from the frozen Stage-5 rows.
 */
@RunWith(AndroidJUnit4::class)
class DeriveAbDeviceTest {
    private data class Case(val input: String, val target: String)

    private val tag = "DeriveAbDeviceTest"

    private fun loadFixture(): Pair<List<Case>, List<Case>> {
        val context = InstrumentationRegistry.getInstrumentation().context
        val text = context.assets.open("derive-ab.json").bufferedReader().use { it.readText() }
        val json = JSONObject(text)
        fun read(key: String): List<Case> {
            val array = json.getJSONArray(key)
            return (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                Case(item.getString("input"), item.getString("target"))
            }
        }
        return read("typos") to read("clean")
    }

    private suspend fun RimeApi.firstText(input: String): String {
        clearComposition()
        if (!simulateKeySequence(input)) return "<sim-fail>"
        assertEquals(input, getRawInput())
        return getCandidates(0, 1).firstOrNull()?.text.orEmpty()
    }

    @Test
    fun deriveAb() {
        val arm = InstrumentationRegistry.getArguments().getString("arm") ?: "unknown"
        // `-e smart 0` switches smart_correction off. On the deployed schema the
        // only consumer of that option is strict_local_repair, so this isolates
        // the one correction component that is actually live on the device.
        val smart = InstrumentationRegistry.getArguments().getString("smart") != "0"
        // `-e diag 1` keeps the shipped default (switch reset: 1) and lets
        // clean_correction_evidence emit CORRECTION_EVIDENCE records.
        val diag = InstrumentationRegistry.getArguments().getString("diag") == "1"
        val (typos, clean) = loadFixture()
        runBlocking {
            val name = "DeriveAbDeviceTest"
            val preferences = AppPrefs.defaultInstance()
            val previousStorage = preferences.profile.dataStorageMode.getValue()
            preferences.profile.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
            val session = RimeDaemon.createSession(name)
            try {
                withTimeout(300_000) {
                    session.runOnReady {
                        while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) {
                            delay(50)
                        }
                        assertTrue("bundled wanxiang schema must be deployed", selectSchema("wanxiang"))
                        setRuntimeOption("ascii_mode", false)
                        setRuntimeOption("correction_diagnostics", diag)
                        setRuntimeOption("short_correction", false)
                        setRuntimeOption("smart_correction", smart)
                        setRuntimeOption("smart_sensitive_input", false)
                        setRuntimeOption("traditionalization", false)
                        clearComposition()
                        Log.i(tag, "arm=$arm smart=$smart typos=${typos.size} clean=${clean.size}")
                        for (case in clean) {
                            Log.i(
                                tag,
                                "clean arm=$arm smart=$smart input=${case.input} target=${case.target} " +
                                    "top1=${firstText(case.input).ifEmpty { "<none>" }}",
                            )
                        }
                        for (case in typos) {
                            Log.i(
                                tag,
                                "typo arm=$arm smart=$smart input=${case.input} target=${case.target} " +
                                    "top1=${firstText(case.input).ifEmpty { "<none>" }}",
                            )
                        }
                        clearComposition()
                    }
                }
            } finally {
                RimeDaemon.destroySession(name)
                preferences.profile.dataStorageMode.setValue(previousStorage)
            }
        }
    }
}
