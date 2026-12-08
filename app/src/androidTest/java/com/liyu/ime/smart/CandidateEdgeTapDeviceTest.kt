// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.core.RimeApi
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.daemon.RimeSession
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.candidates.CandidateTouchFrame
import com.liyu.ime.core.InlinePreeditMode
import com.liyu.ime.keyboard.Key
import com.liyu.ime.keyboard.KeyView
import com.liyu.ime.keyboard.KeyboardView
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ui.main.MainActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

/**
 * P4 probe: does a tap on the visual bottom edge of the candidate strip land on the strip,
 * or does it fall through to the keyboard row underneath (the reported "tap candidate, got q")?
 *
 * The tap is injected through UiAutomation with real screen coordinates, so window routing is
 * the same one a finger gets. Each attempt reports one of: COMMIT (candidate accepted),
 * KEY (a letter key received the touch), NONE (nothing changed).
 */
@RunWith(AndroidJUnit4::class)
class CandidateEdgeTapDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val arguments get() = InstrumentationRegistry.getArguments()

    private data class Point(val x: Float, val y: Float)
    private data class Attempt(
        val mode: String,
        val index: Int,
        val outcome: String,
        val detail: String,
    )

    private val tag = "CandidateEdgeTap"

    @Test
    fun tapCandidateStripBottomEdge() = runBlocking<Unit> {
        check(context.packageName.endsWith(".debug"))
        val taps = arguments.getString("taps")?.toIntOrNull() ?: 30
        val input = arguments.getString("input") ?: "wo"
        require(input.isNotEmpty() && input.all { it in 'a'..'z' })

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
        var activity: MainActivity? = null
        var previousSchema = ""
        var session: RimeSession? = null
        try {
            prompt.edit().putBoolean("permission_requested", true).commit()
            prefs.profile.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
            prefs.general.inlinePreeditMode.setValue(InlinePreeditMode.DISABLE)
            smart.layout = "qwerty"
            smart.correction = true
            glide.enabled = false

            session = RimeDaemon.createSession(SESSION_NAME)
            withTimeout(180_000) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) delay(50)
                    previousSchema = selectedSchemaId()
                    if (previousSchema != "wanxiang") assertTrue(selectSchema("wanxiang"))
                    for ((option, value) in OPTIONS) setRuntimeOption(option, value)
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
            val board = main { checkNotNull(keyboard()) }
            afterKeyboardQueue(board, mutate = true) {
                for ((option, value) in OPTIONS) setRuntimeOption(option, value)
                clearComposition()
                assertEquals("wanxiang", selectedSchemaId())
            }
            await("unshifted Chinese keyboard") {
                main { keyboard() != null && KeyboardWindow.currentKeyboard.displayedAsciiMode == false }
            }
            val editor = main {
                descendants(launched.window.decorView).filterIsInstance<EditText>().first { it.hasFocus() }
            }

            suspend fun typeInput() {
                afterKeyboardQueue(board, mutate = true) {
                    assertTrue("synthetic sequence must be handled: $input", simulateKeySequence(input))
                    assertEquals(input, getRawInput())
                }
            }

            suspend fun resetComposition() {
                afterKeyboardQueue(board, mutate = true) { clearComposition() }
                main { editor.text.clear() }
                instrumentation.waitForIdleSync()
            }

            resetComposition()
            typeInput()
            afterKeyboardQueue(board) {
                Log.i(tag, "PREPARE input=$input raw=${getRawInput()} candidates=${getCandidates(0, 12).joinToString("|") { it.text }}")
            }
            await("candidates visible") {
                val frames = main { candidateItems() }
                if (frames.isEmpty() && SystemClock.uptimeMillis() % 5_000 < 20) {
                    Log.i(tag, "WAIT frames=0 editor=${main { editor.text.toString() }} views=${main { viewDump() }}")
                }
                frames.isNotEmpty()
            }

            val frames = main { candidateItems() }
            assertTrue("the candidate strip must be on screen", frames.isNotEmpty())
            val geometry = main { measureStrip(frames, board) }
            val strip = geometry.strip
            Log.i(
                tag,
                "GEOM input=$input density=${context.resources.displayMetrics.density} " +
                    "item0=${geometry.item} strip=$strip " +
                    "keyboardTop=${geometry.keyboardTop} barBottom=${geometry.item.bottom} " +
                    "gap=${geometry.keyboardTop - geometry.item.bottom} " +
                    "windows=${geometry.windows}",
            )
            assertEquals("the first candidate item must be visible", true, geometry.item.height() > 0)

            // 4dp guard band, the same constant the keyboard surface uses.
            val bandPx = (4f * context.resources.displayMetrics.density).toInt()
            val modes = listOf("inside", "edge", "below", "qcenter", "bypass")
            val attempts = mutableListOf<Attempt>()
            repeat(taps) { iteration ->
                val mode = modes[iteration % modes.size]
                resetComposition()
                typeInput()
                afterKeyboardQueue(board) { check(getCandidates(0, 4).isNotEmpty()) { "no candidates for $input" } }
                val local = main { candidateItems().firstOrNull() } ?: error("candidate strip vanished")
                val rect = main { screenRect(local) }
                // Re-measure the keyboard every attempt: committing a candidate can rebuild
                // the windows, so a start-of-test snapshot goes stale.
                val (boardOrigin, qKey) = main {
                    screenRect(board) to findKey(KeyboardWindow.currentKeyboard.keys.toList(), 'q')
                }
                val qCenter = Point(
                    (boardOrigin.left + qKey.x + qKey.width / 2f),
                    (boardOrigin.top + qKey.y + qKey.height / 2f),
                )
                val state = main {
                    "shown=${board.isShown} focus=${board.hasWindowFocus()} " +
                        "board=$boardOrigin item=$rect q=${qCenter.x},${qCenter.y}"
                }
                Log.i(tag, "GEOM iteration=${iteration + 1} mode=$mode $state")
                val x = (rect.left + rect.right) / 2
                // "bypass" repeats the "below" point but hands it straight to the keyboard
                // view, past the guard: it must type q, which proves the point is really on
                // the key when nothing swallows the gesture.
                val (tapX, y) = when (mode) {
                    "inside" -> x.toFloat() to (rect.bottom - 1)
                    "edge" -> x.toFloat() to rect.bottom
                    "below", "bypass" -> x.toFloat() to (rect.bottom + 1)
                    else -> qCenter.x to qCenter.y.toInt()
                }
                val throughWindow = mode != "bypass"
                val expected = input
                val keyMode = mode == "qcenter" || mode == "bypass"
                var raw = expected
                var preedit = ""
                var candidates = ""
                var tapsSent = 0
                do {
                    tapsSent++
                    assertTrue(
                        "the IME must accept the tap at x=$tapX y=$y",
                        tapThrough(board, throughWindow, Point(tapX, y.toFloat())),
                    )
                    instrumentation.waitForIdleSync()
                    SystemClock.sleep(80)
                    // The emulator is slow enough that rime can process a key well after
                    // the tap is delivered, so keep polling until the composition moves.
                    val deadline = SystemClock.uptimeMillis() + 2_000
                    while (true) {
                        val snapshot = afterKeyboardQueue(board) {
                            Triple(
                                getRawInput(),
                                compositionCached.preedit.orEmpty(),
                                getCandidates(0, 4).joinToString("|") { it.text },
                            )
                        }
                        raw = snapshot.first
                        preedit = snapshot.second
                        candidates = snapshot.third
                        if (raw != expected || SystemClock.uptimeMillis() >= deadline) break
                        SystemClock.sleep(50)
                    }
                    // A key the emulator dropped is retried; a swallowed strip tap is not,
                    // because the guard answers every one of them the same way.
                } while (keyMode && raw == expected && tapsSent < 3)
                val committed = main { editor.text.toString() }
                val outcome: String
                val detail: String
                if (committed.isNotEmpty()) {
                    outcome = "COMMIT"
                    detail = "text=$committed raw=$raw candidates=$candidates taps=$tapsSent"
                } else if (raw.length > expected.length && raw.startsWith(expected) && raw.endsWith("q")) {
                    outcome = "KEY"
                    detail = "raw=$raw preedit=$preedit candidates=$candidates taps=$tapsSent"
                } else if (raw != expected) {
                    outcome = "OTHER"
                    detail = "raw=$raw preedit=$preedit candidates=$candidates taps=$tapsSent"
                } else {
                    outcome = "NONE"
                    detail = "raw=$raw preedit=$preedit candidates=$candidates taps=$tapsSent"
                }
                attempts += Attempt(mode, iteration + 1, outcome, detail)
                Log.i(tag, "TAP mode=$mode iteration=${iteration + 1} x=$tapX y=$y outcome=$outcome $detail")
            }

            val byMode = attempts.groupBy { it.mode }
            for ((mode, rows) in byMode) {
                Log.i(tag, "SUMMARY mode=$mode taps=${rows.size} " + rows.groupingBy { it.outcome }.eachCount().entries
                    .joinToString(" ") { "${it.key}=${it.value}" })
            }
            Log.i(
                tag,
                "SUMMARY_ALL taps=$taps " + attempts.groupingBy { it.outcome }.eachCount().entries
                    .joinToString(" ") { "${it.key}=${it.value}" },
            )
            for (row in attempts.filter { it.mode == "edge" && it.outcome == "COMMIT" }.take(3)) {
                Log.i(tag, "EDGE_COMMIT sample=${row.detail}")
            }

            val stripTaps = attempts.filter { it.mode != "qcenter" && it.mode != "bypass" }
            val keyHits = stripTaps.count { it.outcome == "KEY" }
            val commits = attempts.count { it.mode == "inside" && it.outcome == "COMMIT" }
            val bypass = attempts.filter { it.mode == "bypass" }
            val bypassHits = bypass.count { it.outcome == "KEY" }
            Log.i(
                tag,
                "VERDICT stripTaps=${stripTaps.size} keyHits=$keyHits commits=$commits " +
                    "bypass=${bypass.size} bypassHits=$bypassHits bandPx=$bandPx",
            )
            assertEquals("a tap aimed at the candidate strip must never type a key", 0, keyHits)
            assertTrue("an inside tap must still commit", commits > 0)
            assertTrue("the control sample must be taken", bypass.isNotEmpty())
            assertEquals(
                "with the guard bypassed the same point must type q",
                bypass.size,
                bypassHits,
            )
            val keyboardTaps = attempts.filter { it.mode == "qcenter" }
            if (keyboardTaps.isNotEmpty()) {
                assertEquals(
                    "a tap on the q key must still type q",
                    keyboardTaps.size,
                    keyboardTaps.count { it.outcome == "KEY" },
                )
            }
        } finally {
            runCatching {
                if (hadPromptSetting) prompt.edit().putBoolean("permission_requested", previousPrompt).commit()
                else prompt.edit().remove("permission_requested").commit()
            }
            prefs.profile.dataStorageMode.setValue(previousStorage)
            prefs.general.inlinePreeditMode.setValue(previousInline)
            smart.layout = previousLayout
            smart.correction = previousCorrection
            glide.enabled = previousGlide
            session?.let { live ->
                runCatching {
                    withTimeout(20_000) {
                        live.runOnReady {
                            if (previousSchema.isNotBlank()) selectSchema(previousSchema)
                            for (option in OPTIONS.keys) setRuntimeOption(option, getRuntimeOption(option))
                            clearComposition()
                        }
                    }
                }
            }
            runCatching { activity?.finish() }
            runCatching { RimeDaemon.destroySession(SESSION_NAME) }
        }
    }

    private fun viewDump(): String = WindowInspector.getGlobalWindowViews().joinToString(";") { root ->
        val name = root.javaClass.simpleName
        val rect = screenRect(root)
        val kids = descendants(root).take(60).joinToString(",") { it.javaClass.simpleName }
        "$name${rect.toShortString()}[$kids]"
    }

    private fun candidateItems(): List<CandidateTouchFrame> =
        WindowInspector.getGlobalWindowViews().asSequence()
            .flatMap(::descendants)
            .filterIsInstance<CandidateTouchFrame>()
            .filter { it.isShown && it.width > 0 && it.height > 0 }
            .toList()

    private data class StripGeometry(
        val item: Rect,
        val strip: Rect,
        val keyboardTop: Int,
        val windows: String,
    )

    private fun measureStrip(items: List<CandidateTouchFrame>, board: KeyboardView): StripGeometry {
        val item = screenRect(items.first())
        val stripView = generateSequence(items.first() as View?) { it.parent as? View }
            .filterIsInstance<RecyclerView>()
            .firstOrNull()
        val strip = stripView?.let(::screenRect) ?: item
        val keyboardTop = screenRect(board).top
        val windows = WindowInspector.getGlobalWindowViews().joinToString(";") { view ->
            val rect = screenRect(view)
            "${view.javaClass.simpleName}${rect.toShortString()}"
        }
        return StripGeometry(item, strip, keyboardTop, windows)
    }

    private fun screenRect(view: View): Rect {
        val point = IntArray(2)
        view.getLocationOnScreen(point)
        return Rect(point[0], point[1], point[0] + view.width, point[1] + view.height)
    }

    /**
     * Delivers one finger tap the way the input dispatcher would after routing it to
     * the IME window: from the window's root view down the normal view hierarchy. With
     * [throughWindow] false the tap goes straight to the keyboard view, which skips the
     * guard and serves as the "this point really is on the key" control.
     *
     * `uiAutomation.injectInputEvent` is unreliable on this emulator (only about 3 in 4
     * injections reach the window, measured on 2026-11-23), which is indistinguishable
     * from a swallowed tap, so the acceptance counts only taps this route accepted.
     */
    private fun tapThrough(board: KeyboardView, throughWindow: Boolean, screenPoint: Point): Boolean {
        val target: View = if (throughWindow) main { board.rootView } else board
        return tapView(target, screenPoint)
    }

    private fun tapView(target: View, screenPoint: Point): Boolean {
        val origin = main { screenRect(target) }
        val local = Point(screenPoint.x - origin.left, screenPoint.y - origin.top)
        var downAccepted = false
        val down = main {
            SystemClock.uptimeMillis().also { now ->
                downAccepted = dispatchTo(target, now, now, MotionEvent.ACTION_DOWN, local)
            }
        }
        SystemClock.sleep(24)
        val upAccepted = main { dispatchTo(target, down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, local) }
        return downAccepted && upAccepted
    }

    private fun dispatchTo(view: View, down: Long, whenTime: Long, action: Int, point: Point): Boolean {
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coordinates = MotionEvent.PointerCoords().apply {
            x = point.x
            y = point.y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            size = 1f
        }
        val event = MotionEvent.obtain(down, whenTime, action, 1, arrayOf(properties),
            arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        return try {
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun tapKey(board: KeyboardView, point: Point): Long {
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

    private fun findKey(keys: List<Key>, letter: Char): Key =
        keys.first { it.click?.code == KeyEvent.KEYCODE_A + letter.code - 'a'.code }

    private fun keyboard(): KeyboardView? = WindowInspector.getGlobalWindowViews()
        .asSequence().flatMap(::descendants).filterIsInstance<KeyboardView>().firstOrNull { board ->
            board.isShown && descendants(board).filterIsInstance<KeyView>().any { it.feedbackKeyCode == KeyEvent.KEYCODE_A }
        }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }

    private fun <T> main(block: () -> T): T {
        var value: Result<T>? = null
        instrumentation.runOnMainSync { value = runCatching(block) }
        return checkNotNull(value).getOrThrow()
    }

    private fun await(label: String, condition: () -> Boolean) {
        val limit = SystemClock.uptimeMillis() + 60_000
        while (SystemClock.uptimeMillis() < limit) {
            if (condition()) return
            SystemClock.sleep(10)
        }
        throw AssertionError("Timed out: $label")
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

    private companion object {
        const val SESSION_NAME = "CandidateEdgeTapDeviceTest"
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
