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
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Long-sentence candidate dump for the character-grammar re-ranker.
 *
 * Reads `probe/inputs.jsonl` from the app's external files directory, drives
 * the engine once per row and writes `probe/outputs.jsonl` with the candidate
 * menu the engine actually produced.  The format is deliberately dumb so the
 * Python side (`scripts/char-grammar/eval/`) scores the same rows before and
 * after the re-ranker without either side guessing.
 *
 * Input row:  {"id": "...", "input": "pinyin", "options": {"char_grammar_rerank": true}}
 * Output row: {"id": "...", "input": "...", "status": "ok",
 *              "candidates": ["..."], "comments": ["..."], "labels": ["..."],
 *              "elapsed_ms": 1.23}
 *
 * `options` is optional; every key is applied before the row is typed and
 * restored afterwards, so one run can interleave switch-on and switch-off rows
 * and stay comparable.
 */
@RunWith(AndroidJUnit4::class)
class LongSentenceProbeDeviceTest {
    private val tag = "LongSentenceProbe"

    private fun probeDir(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.getExternalFilesDir(null), "probe")
        dir.mkdirs()
        return dir
    }

    private fun readRows(file: File): List<JSONObject> =
        file.readLines().filter { it.isNotBlank() }.map { JSONObject(it) }

    @Test
    fun dumpCandidateMenu() {
        runBlocking<Unit> {
        val dir = probeDir()
        val inputFile = File(dir, "inputs.jsonl")
        // Probe-only test: an ordinary `connectedAndroidTest` run has no input
        // file and must not fail because of it.
        org.junit.Assume.assumeTrue(
            "probe inputs not staged at ${inputFile.absolutePath}",
            inputFile.isFile,
        )
        val rows = readRows(inputFile)
        val outputFile = File(dir, "outputs.jsonl")
        outputFile.writeText("")

        val preferences = AppPrefs.defaultInstance()
        val previousStorage = preferences.profile.dataStorageMode.getValue()
        preferences.profile.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
        val session = RimeDaemon.createSession("LongSentenceProbe")
        try {
            withTimeout(5_400_000) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) {
                        delay(50)
                    }
                    val previousSchema = selectedSchemaId()
                    assertTrue("bundled wanxiang schema must be deployed", selectSchema("wanxiang"))
                    setRuntimeOption("ascii_mode", false)
                    setRuntimeOption("emoji", false)
                    setRuntimeOption("smart_correction", true)
                    setRuntimeOption("smart_sensitive_input", false)
                    setRuntimeOption("traditionalization", false)
                    setRuntimeOption("experimental_candidate_ranker", false)
                    setRuntimeOption("experimental_correction_context", false)
                    setRuntimeOption("char_grammar_rerank", false)
                    clearComposition()

                    // Flushed per row: a probe that hits its own timeout must still
                    // leave what it already measured on disk, because the run costs
                    // tens of minutes and is not repeatable from memory.
                    val out = outputFile.bufferedWriter()
                    for (row in rows) {
                        val id = row.optString("id", "")
                        val input = row.getString("input")
                        val options = row.optJSONObject("options")
                        val applied = mutableListOf<Pair<String, Boolean>>()
                        if (options != null) {
                            for (key in options.keys()) {
                                applied += key to getRuntimeOption(key)
                                setRuntimeOption(key, options.getBoolean(key))
                            }
                        }
                        try {
                            clearComposition()
                            val started = System.nanoTime()
                            val typed = simulateKeySequence(input)
                            val typedMs = (System.nanoTime() - started) / 1_000_000.0
                            val record = JSONObject()
                            record.put("id", id)
                            record.put("input", input)
                            record.put("typed_ms", typedMs)
                            if (!typed) {
                                record.put("status", "engine_error")
                                record.put("candidates", JSONArray())
                                record.put("comments", JSONArray())
                                record.put("labels", JSONArray())
                            } else {
                                val menuStarted = System.nanoTime()
                                val candidates = getCandidates(0, row.optInt("depth", 32))
                                val menuMs = (System.nanoTime() - menuStarted) / 1_000_000.0
                                val texts = JSONArray()
                                val comments = JSONArray()
                                val labels = JSONArray()
                                candidates.forEach { candidate ->
                                    texts.put(candidate.text)
                                    comments.put(candidate.comment)
                                    labels.put(candidate.label)
                                }
                                record.put("status", "ok")
                                record.put("menu_ms", menuMs)
                                record.put("raw_input", getRawInput())
                                record.put("candidates", texts)
                                record.put("comments", comments)
                                record.put("labels", labels)
                            }
                            out.append(record.toString()).append('\n')
                            out.flush()
                        } finally {
                            for ((key, value) in applied) {
                                setRuntimeOption(key, value)
                            }
                            clearComposition()
                        }
                    }
                    out.close()
                    Log.i(tag, "wrote ${rows.size} rows to ${outputFile.absolutePath}")
                    selectSchema(previousSchema)
                }
            }
        } finally {
            RimeDaemon.destroySession("LongSentenceProbe")
            preferences.profile.dataStorageMode.setValue(previousStorage)
        }
        }
    }
}
