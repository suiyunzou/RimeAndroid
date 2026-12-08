// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.core.RimeApi
import com.liyu.core.RimeMessage
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.daemon.RimeSession
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.core.InlinePreeditMode
import com.liyu.ime.keyboard.Key
import com.liyu.ime.keyboard.KeyView
import com.liyu.ime.keyboard.KeyboardView
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ui.main.MainActivity
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.CompositionProto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.IdentityHashMap
import kotlin.math.ceil

/** Replays labeled, synthetic finger taps on the active IME. Use a clean emulator debug package. */
@RunWith(AndroidJUnit4::class)
class PinyinTouchBenchmarkDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val arguments get() = InstrumentationRegistry.getArguments()

    private data class Edge(val index: Int, val neighbor: Char, val insetFraction: Float)
    private data class Trial(
        val name: String,
        val typed: String,
        val intended: String = typed,
        val expectedCandidate: String? = null,
        val edge: Edge? = null,
    )

    private data class Point(val x: Float, val y: Float)
    private data class ResultRow(
        val mode: String,
        val round: Int,
        val trial: Trial,
        val lastKeyToCandidatesMs: Double,
        val leader: String?,
        val repaired: List<Pair<String, String>>,
    ) {
        val wanted get() = trial.typed != trial.intended
        val hit get() = repaired.any { (text, pinyin) ->
            pinyin == trial.intended && (trial.expectedCandidate == null || text == trial.expectedCandidate)
        }
        val unintendedRepair get() = repaired.any { (text, pinyin) ->
            !wanted || pinyin != trial.intended || trial.expectedCandidate?.let { text != it } == true
        }
    }

    private val trials = listOf(
        Trial("wanted_shared_edge", TYPO, TARGET_PINYIN, TARGET_TEXT, Edge(6, 'h', .10f)),
        Trial("wanted_inner_edge", TYPO, TARGET_PINYIN, TARGET_TEXT, Edge(6, 'h', .83f)),
        Trial("unwanted_inner_edge", TYPO, edge = Edge(6, 'h', .91f)),
        Trial("unwanted_center", TYPO),
        Trial("literal_shared_edge", TARGET_PINYIN, edge = Edge(6, 'j', .12f)),
        Trial("short_literal", "nihao"),
        Trial("long_literal", "jintianwomenquchifanranhouqugongyuanpabuzuihouyiqihuijia"),
    )

    @Test
    fun replayKnownTouchIntent() = runBlocking<Unit> {
        check(context.packageName.endsWith(".debug"))
        val stockApk = arguments.getString("touchBenchmarkBaselineApk") == "true"
        val syntheticProfile = arguments.getString("touchBenchmarkSyntheticProfile") == "true"
        require(!stockApk || !syntheticProfile)
        if (syntheticProfile) require(android.os.Process.myUid() / 100_000 == 10) {
            "Synthetic profiles may only be applied under the dedicated emulator user 10"
        }
        val rounds = arguments.getString("touchBenchmarkRounds", "6").toInt().also { require(it in 1..20) }
        val intervalMs = arguments.getString("touchBenchmarkIntervalMs", "32").toLong().also { require(it in 8..80) }
        val prefs = AppPrefs.defaultInstance()
        val smart = SmartInputPrefs(context)
        val glide = GlidePrefs(context)
        val prompt = context.getSharedPreferences("screenshot_send", Context.MODE_PRIVATE)
        val hadPromptSetting = prompt.contains("permission_requested")
        val previousPrompt = prompt.getBoolean("permission_requested", false)
        val previousStorage = prefs.profile.dataStorageMode.getValue()
        val previousInline = prefs.general.inlinePreeditMode.getValue()
        val previousLayout = smart.layout
        val previousCorrection = smart.correction
        val previousGlide = glide.enabled
        val previousEnabled = if (stockApk) null else Feature.previousEnabled(context)
        var activity: MainActivity? = null
        var previousSchema = ""
        var previousOptions = emptyMap<String, Boolean>()
        var engineSession: RimeSession? = null
        var syntheticProfileApplied = false
        try {
            prompt.edit().putBoolean("permission_requested", true).commit()
            prefs.profile.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
            prefs.general.inlinePreeditMode.setValue(InlinePreeditMode.DISABLE)
            smart.layout = "qwerty"
            smart.correction = true
            glide.enabled = false
            val session = RimeDaemon.createSession(SESSION_NAME)
            engineSession = session
            withTimeout(180_000) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) delay(50)
                    previousSchema = selectedSchemaId()
                    previousOptions = OPTIONS.keys.associateWith { getRuntimeOption(it) }
                    if (previousSchema != "wanxiang") assertTrue(selectSchema("wanxiang"))
                    clearComposition()
                }
            }
            val launched = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).setAction(Intent.ACTION_RUN)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            activity = launched
            await("test activity focus") { main { launched.hasWindowFocus() } }
            main { launched.showTestKeyboard() }
            await("editable full keyboard") { main { keyboard()?.service?.currentInputConnection != null } }
            val initial = main { checkNotNull(keyboard()) }
            afterKeyboardQueue(initial, mutate = true) {
                for ((option, value) in OPTIONS) setRuntimeOption(option, value)
                clearComposition()
                assertEquals("wanxiang", selectedSchemaId())
                assertTrue(getRuntimeOption("smart_correction"))
            }
            await("unshifted Chinese keyboard") {
                main { keyboard() != null && KeyboardWindow.currentKeyboard.displayedAsciiMode == false }
            }
            val board = main { checkNotNull(keyboard()) }
            val editor = main { descendants(launched.window.decorView).filterIsInstance<EditText>().first { it.hasFocus() } }
            val geometry = main { KeyboardWindow.currentKeyboard.keys.toList() }
            val points = trials.associateWith { trial -> trial.typed.mapIndexed { index, letter ->
                val key = findKey(geometry, letter)
                val edge = trial.edge?.takeIf { it.index == index }
                if (edge == null) Point(key.x + key.width / 2f, key.y + key.height / 2f)
                else edgePoint(key, findKey(geometry, edge.neighbor), edge.insetFraction, board.resources.displayMetrics.density)
            } }

            // The same composition object is in the candidate publication and the drained
            // engine snapshot, including inputs whose displayed spelling differs from raw.
            val frameTimes = IdentityHashMap<CompositionProto, Long>()
            val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                session.run { messageFlow }.collect { message ->
                    val frame = when (message) {
                        is RimeMessage.BulkCandidatesMessage -> message.context
                        is RimeMessage.PagedCandidatesMessage -> message.context
                        else -> null
                    }
                    if (frame != null) synchronized(frameTimes) {
                        frameTimes[frame.composition] = SystemClock.elapsedRealtimeNanos()
                    }
                }
            }
            suspend fun replay(mode: String, round: Int, trial: Trial): ResultRow {
                afterKeyboardQueue(board, mutate = true) { clearComposition() }
                instrumentation.waitForIdleSync()
                synchronized(frameTimes) { frameTimes.clear() }
                var lastRelease = 0L
                for (point in points.getValue(trial)) {
                    val started = SystemClock.uptimeMillis()
                    lastRelease = tap(board, point)
                    val remaining = intervalMs - (SystemClock.uptimeMillis() - started)
                    if (remaining > 0) SystemClock.sleep(remaining)
                }
                val (composition, candidates) = afterKeyboardQueue(board) {
                    assertEquals("raw keys in ${trial.name} (${mode})", trial.typed, getRawInput())
                    compositionCached to getCandidates(0, CANDIDATE_LIMIT)
                }
                var readyAt = 0L
                await("final native frame for ${trial.name} (${mode})") {
                    readyAt = synchronized(frameTimes) { frameTimes[composition] ?: 0L }
                    readyAt >= lastRelease
                }
                assertEquals("no synthetic text may be committed", "", main { editor.text.toString() })
                return ResultRow(mode, round, trial, (readyAt - lastRelease) / 1e6,
                    candidates.firstOrNull()?.text, repairs(candidates, trial.typed))
            }

            val rows = mutableListOf<ResultRow>()
            val modes = when {
                stockApk -> listOf("v104_stock")
                syntheticProfile -> listOf("legacy_off", "gaussian_default", "gaussian_calibrated")
                else -> listOf("legacy_off", "gaussian_default")
            }
            fun selectMode(mode: String) {
                if (!stockApk) main {
                    Feature.setEnabled(context, mode != "legacy_off")
                    val needsProfile = syntheticProfile && mode == "gaussian_calibrated"
                    if (needsProfile && !syntheticProfileApplied) {
                        Feature.applySyntheticProfile(context, board)
                        syntheticProfileApplied = true
                    } else if (!needsProfile && syntheticProfileApplied) {
                        Feature.removeSyntheticProfile(context)
                        syntheticProfileApplied = false
                    }
                }
            }
            try {
                for (mode in modes) {
                    selectMode(mode)
                    replay(mode, -1, trials.first())
                    replay(mode, -1, trials.last())
                }
                repeat(rounds) { round ->
                    val offset = (round / 2) % modes.size
                    val rotated = modes.drop(offset) + modes.take(offset)
                    val order = if (round % 2 == 0) rotated else rotated.asReversed()
                    for (mode in order) {
                        selectMode(mode)
                        for (trial in trials) rows += replay(mode, round, trial)
                    }
                }
            } finally {
                observer.cancel()
            }
            val json = report(rows, modes, rounds, intervalMs, points)
            File(context.filesDir, if (stockApk) "pinyin-touch-benchmark-stock.json" else "pinyin-touch-benchmark-crossover.json")
                .writeText(json.toString(2))
            val oldMode = modes.first()
            assertTrue("the stock rule must recover the known edge typo",
                rows.any { it.mode == oldMode && it.trial.name == "wanted_shared_edge" && it.hit })
            assertTrue("the stock rule must propose the known unwanted substitution at the inner edge",
                rows.any { it.mode == oldMode && it.trial.name == "unwanted_inner_edge" && it.unintendedRepair })
            if (!stockApk) {
                for (replicas in rows.groupBy { it.round to it.trial.name }.values) {
                    assertEquals("the first candidate must agree across arms", 1, replicas.map { it.leader }.distinct().size)
                }
            }
        } finally {
            try {
                if (previousSchema.isNotBlank()) withTimeout(20_000) {
                    engineSession?.runOnReady {
                        clearComposition()
                        if (selectedSchemaId() != previousSchema) selectSchema(previousSchema)
                        for ((option, value) in previousOptions) setRuntimeOption(option, value)
                    }
                }
            } finally {
                main {
                    activity?.finish()
                    try {
                        if (syntheticProfileApplied) Feature.removeSyntheticProfile(context)
                    } finally {
                        if (previousEnabled != null) Feature.setEnabled(context, previousEnabled)
                    }
                }
                smart.layout = previousLayout
                smart.correction = previousCorrection
                glide.enabled = previousGlide
                prefs.general.inlinePreeditMode.setValue(previousInline)
                prefs.profile.dataStorageMode.setValue(previousStorage)
                prompt.edit().apply {
                    if (hadPromptSetting) putBoolean("permission_requested", previousPrompt)
                    else remove("permission_requested")
                }.commit()
                if (engineSession != null) RimeDaemon.destroySession(SESSION_NAME)
            }
        }
    }

    private fun report(
        rows: List<ResultRow>,
        modes: List<String>,
        rounds: Int,
        intervalMs: Long,
        points: Map<Trial, List<Point>>,
    ) = JSONObject().apply {
        put("method", "Synthetic target labels; last ACTION_UP to final native candidate frame, including queue time; no UI draw timing")
        put("unintended_repair", "A trial with any top-16 local correction whose pinyin or known target text differs from the label")
        put("negative_trials", "Designed controls use literal intent, including a typo-shaped literal stress case; not a population error rate")
        if ("gaussian_calibrated" in modes) {
            put("calibration", "Production calibration coordinator trained on synthetic targets 0.12 key widths to the right of center")
        }
        put("rounds", rounds)
        put("tap_interval_ms", intervalMs)
        put("candidate_limit", CANDIDATE_LIMIT)
        put("modes", JSONObject().apply {
            for (mode in modes) put(mode, summarize(rows.filter { it.mode == mode }))
        })
        put("trials", JSONArray().apply {
            for (row in rows) put(JSONObject().apply {
                put("mode", row.mode)
                put("round", row.round + 1)
                put("case", row.trial.name)
                put("typed", row.trial.typed)
                put("intended", row.trial.intended)
                put("leader", row.leader)
                put("wanted_repair", row.wanted)
                put("target_found", row.hit)
                put("unintended_repair", row.unintendedRepair)
                put("last_key_to_native_candidates_ms", row.lastKeyToCandidatesMs)
                put("repairs", JSONArray().apply {
                    for ((text, pinyin) in row.repaired) put(JSONObject().put("text", text).put("pinyin", pinyin))
                })
            })
        })
        put("edge_points_px", JSONObject().apply {
            for ((case, trajectory) in points) case.edge?.let {
                val (x, y) = trajectory[it.index]
                put(case.name, JSONObject().put("index", it.index).put("x", x.toDouble()).put("y", y.toDouble()))
            }
        })
    }

    private fun summarize(rows: List<ResultRow>) = JSONObject().apply {
        val wanted = rows.filter { it.wanted }
        val negatives = rows.filterNot { it.wanted }
        val unwanted = negatives.count { it.unintendedRepair }
        put("negative_count", negatives.size)
        put("unintended_repair_count_on_negatives", unwanted)
        put("unintended_repair_rate_on_negatives", unwanted.toDouble() / negatives.size)
        put("wanted_count", wanted.size)
        put("wanted_repair_count", wanted.count { it.hit })
        put("unintended_repair_count_all", rows.count { it.unintendedRepair })
        put("last_key_to_native_candidates_p50_ms", percentile(rows, .5))
        put("last_key_to_native_candidates_p95_ms", percentile(rows, .95))
        put("cases", JSONObject().apply {
            for ((name, byCase) in rows.groupBy { it.trial.name }) put(name, JSONObject().apply {
                put("count", byCase.size)
                put("unintended_repair_count", byCase.count { it.unintendedRepair })
                put("wanted_repair_count", byCase.count { it.wanted && it.hit })
                put("p50_ms", percentile(byCase, .5))
                put("p95_ms", percentile(byCase, .95))
            })
        })
    }

    private fun percentile(rows: List<ResultRow>, percentile: Double): Double {
        val values = rows.map { it.lastKeyToCandidatesMs }.sorted()
        return values[ceil(percentile * values.size).toInt() - 1]
    }

    private fun repairs(candidates: Array<CandidateProto>, typed: String): List<Pair<String, String>> =
        candidates.mapNotNull { candidate ->
            val hint = CorrectionPresentation.parse(candidate.comment) ?: return@mapNotNull null
            if (hint.sentence || hint.original != typed) return@mapNotNull null
            val pinyin = CorrectionPresentation.foldPinyin(hint.corrected).filter { it in 'a'..'z' }
            candidate.text to pinyin
        }

    private fun edgePoint(primary: Key, alternate: Key, fraction: Float, density: Float): Point {
        val primaryLeft = primary.x - primary.extraWidthLeft
        val primaryRight = primary.x + primary.width + primary.extraWidthRight
        val alternateLeft = alternate.x - alternate.extraWidthLeft
        val alternateRight = alternate.x + alternate.width + alternate.extraWidthRight
        check(primary.y == alternate.y && (primaryLeft == alternateRight || primaryRight == alternateLeft)) {
            "The test requires horizontally adjacent hit rectangles on the 26-key layout"
        }
        val inset = minOf(3f * density, primary.width * .12f)
        val x = if (primaryLeft == alternateRight) primaryLeft + inset * fraction else primaryRight - inset * fraction
        return Point(x, primary.y + primary.height / 2f)
    }

    private fun findKey(keys: List<Key>, letter: Char): Key =
        keys.first { it.click?.code == KeyEvent.KEYCODE_A + letter.code - 'a'.code }

    private fun <T> main(block: () -> T): T {
        var value: Result<T>? = null
        instrumentation.runOnMainSync { value = runCatching(block) }
        return checkNotNull(value).getOrThrow()
    }

    private fun await(label: String, condition: () -> Boolean) {
        val limit = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < limit) {
            if (condition()) return
            SystemClock.sleep(5)
        }
        throw AssertionError("Timed out: $label")
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }

    private fun keyboard(): KeyboardView? = WindowInspector.getGlobalWindowViews()
        .asSequence().flatMap(::descendants).filterIsInstance<KeyboardView>().firstOrNull { board ->
            board.isShown && descendants(board).filterIsInstance<KeyView>().any { it.feedbackKeyCode == KeyEvent.KEYCODE_A }
        }

    private suspend fun <T> afterKeyboardQueue(
        keyboard: KeyboardView,
        mutate: Boolean = false,
        block: suspend RimeApi.() -> T,
    ): T {
        val value = CompletableDeferred<T>()
        val operation: suspend RimeApi.() -> Unit = {
            try {
                value.complete(block())
            } catch (error: Throwable) {
                value.completeExceptionally(error)
            }
        }
        main {
            if (mutate) keyboard.service.postRimeJob(operation)
            else keyboard.service.postReadOnlyRimeJob(operation)
        }
        return withTimeout(30_000) { value.await() }
    }

    private fun tap(board: KeyboardView, point: Point): Long {
        val down = main {
            SystemClock.uptimeMillis().also { dispatch(board, it, MotionEvent.ACTION_DOWN, point) }
        }
        SystemClock.sleep(6)
        return main {
            SystemClock.elapsedRealtimeNanos().also { dispatch(board, down, MotionEvent.ACTION_UP, point) }
        }
    }

    private fun dispatch(board: KeyboardView, down: Long, action: Int, point: Point) {
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coordinates = MotionEvent.PointerCoords().apply {
            x = point.x
            y = point.y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            size = 1f
        }
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, arrayOf(properties),
            arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try {
            assertTrue("keyboard must accept finger input", board.dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
    }

    // Keep feature-only references out of the stock APK benchmark class's verification path.
    private object Feature {
        fun previousEnabled(context: Context): Boolean {
            check(!PinyinTouchCalibration.hasProfiles(context)) {
                "The default-profile benchmark requires a debug emulator with no saved touch calibration"
            }
            return PinyinTouchCalibration.isEnabled(context)
        }

        fun setEnabled(context: Context, enabled: Boolean) {
            assertTrue(PinyinTouchCalibration.setEnabled(context, enabled))
            assertEquals(enabled, PinyinTouchCalibration.isEnabled(context))
        }

        fun applySyntheticProfile(context: Context, board: KeyboardView) {
            check(!PinyinTouchCalibration.hasProfiles(context))
            val layout = checkNotNull(board.pinyinTouchLayout)
            val token = PinyinTouchCalibration.begin()
            try {
                val editor = EditorInfo().apply {
                    packageName = context.packageName
                    inputType = InputType.TYPE_CLASS_TEXT
                    privateImeOptions = PinyinTouchCalibration.privateImeOptions(token)
                }
                repeat(PinyinTouchCalibration.state.value.total) {
                    val progress = PinyinTouchCalibration.state.value
                    val target = checkNotNull(progress.target)
                    val key = checkNotNull(layout.key(KeyEvent.KEYCODE_A + (target - 'a')))
                    PinyinTouchCalibration.markPromptDisplayed(token, progress.completed)
                    assertTrue(PinyinTouchCalibration.record(
                        context, editor, layout, key.left + key.width * .62f, key.top + key.height * .5f,
                        PinyinTouchCalibration.displayedPrompt,
                    ))
                    assertEquals(progress.completed + 1, PinyinTouchCalibration.state.value.completed)
                }
                assertTrue(PinyinTouchCalibration.apply(context, token))
            } finally {
                PinyinTouchCalibration.cancel(token)
            }
        }

        fun removeSyntheticProfile(context: Context) {
            if (PinyinTouchCalibration.hasProfiles(context)) assertTrue(PinyinTouchCalibration.reset(context))
        }
    }

    private companion object {
        const val SESSION_NAME = "PinyinTouchBenchmarkDeviceTest"
        const val TYPO = "daonizjelimaiyige"
        const val TARGET_PINYIN = "daonizhelimaiyige"
        const val TARGET_TEXT = "到你这里买一个"
        const val CANDIDATE_LIMIT = 16
        val OPTIONS = mapOf(
            "ascii_mode" to false,
            "smart_correction" to true,
            "smart_sensitive_input" to false,
            "strict_local_repair_disabled" to false,
            "correction_diagnostics" to false,
            "traditionalization" to false,
            "emoji" to false,
        )
    }
}
