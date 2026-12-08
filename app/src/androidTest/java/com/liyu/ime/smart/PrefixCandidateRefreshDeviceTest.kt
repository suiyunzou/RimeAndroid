// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.core.CandidateContext
import com.liyu.core.RimeApi
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.daemon.RimeSession
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.R
import com.liyu.ime.candidates.CandidateViewHolder
import com.liyu.ime.candidates.compact.CompactCandidateViewAdapter
import com.liyu.ime.core.InlinePreeditMode
import com.liyu.ime.keyboard.KeyboardView
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ui.main.MainActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression for "pick a prefix candidate, the strip keeps the old page".
 *
 * Reported case: type `woqingchu`, tap 我. The engine accepts the prefix and publishes the
 * leftover `qingchu` menu (清楚|清除|轻触|…), but the strip stayed on the `woqingchu` page
 * until the next key produced a fresh response.
 *
 * The test drives the real [com.liyu.ime.core.TrimeInputMethodService] and the real
 * [com.liyu.ime.core.InputView]: the response reaches the strip over the same
 * `messageFlow` the keyboard uses, and the tap below is dispatched into the IME window's
 * view tree, so the adapter click handler, `postCandidateSelection` and the engine call are
 * the production ones.
 *
 * Read the timeline with `adb logcat -s FASTTYPE`; the test also dumps the strip before and
 * after the tap under the [TAG] tag.
 */
@RunWith(AndroidJUnit4::class)
class PrefixCandidateRefreshDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private data class Point(val x: Float, val y: Float)

    private val tag = TAG

    @Test
    fun tappingPrefixCandidatePaintsRemainingMenu() = withTestKeyboard { board, type ->
        type(INPUT)
        await("the woqingchu menu") { stripTexts().contains(LEADER) }
        log("BEFORE strip=${stripTexts()}")
        log("BEFORE engine=${engineState(board)}")

        val menu = afterKeyboardQueue(board) { getCandidates(0, 12).map { it.text } }
        log("ENGINE_BEFORE menu=$menu")
        val pick = menu.indexOf(PICK)
        assertTrue("the engine menu must contain the prefix candidate $PICK: $menu", pick >= 0)

        assertTrue("the 我 row must be presented and tappable", tapCandidateRow(pick))
        // Sample for two seconds: a follow-up response must not drag the strip back to the
        // page the user already left.
        val trace = sampleStrip(2_000)
        log("AFTER trace=$trace")
        log("AFTER engine=${engineState(board)}")
        assertEquals(
            "the strip must end on the leftover menu, not the page before the tap: $trace",
            REMAINDER_LEADER,
            trace.last(),
        )
        val after = afterKeyboardQueue(board) { getCandidates(0, 12).map { it.text } }
        log("ENGINE_AFTER menu=$after")
        assertEquals(
            "the strip must show the leftover menu the engine returns",
            after,
            stripTexts().take(after.size),
        )
        assertFalse("the committed prefix must not stay in the menu: $after", after.contains(PICK))
        val composed = editorText()
        log("AFTER editor=$composed")
        assertTrue("the leftover syllables must stay in the composition: $composed", composed.contains("qing"))
    }

    /**
     * A late selection echo from before the tap must not pull the engine caret into the
     * middle of the composition: with the caret off the end, every smart candidate channel
     * bails out (`docs/specs/candidate-caret-touch.md` I3/E2) and the strip falls back to the
     * literal whole-sentence page — the exact page the user already left.
     */
    @Test
    fun lateSelectionEchoKeepsTheRemainingMenu() = withTestKeyboard { board, type ->
        // Snapshot an echo from an earlier, shorter composition: this is what a fast typist
        // leaves in flight, and it is the case that can put the engine caret in the middle.
        type("wo")
        val staleEcho = editorText().length
        log("ECHO early editor=$staleEcho ${editorText()}")
        type("qingchu")
        await("the woqingchu menu") { stripTexts().contains(LEADER) }
        val menu = afterKeyboardQueue(board) { getCandidates(0, 12).map { it.text } }
        val pick = menu.indexOf(PICK)
        assertTrue("the engine menu must contain the prefix candidate $PICK: $menu", pick >= 0)
        assertTrue("the 我 row must be presented and tappable", tapCandidateRow(pick))
        await("the remaining menu after tapping $PICK") { stripTexts().firstOrNull() == REMAINDER_LEADER }
        val caretAtEnd = afterKeyboardQueue(board) { getRawCaret() }
        log("ECHO after tap caret=$caretAtEnd editor=${editorText()}")

        // The host echoes the composition it had before the tap; the engine must keep its
        // caret at the end instead of honouring an echo that predates the selection.
        main {
            board.service.onUpdateSelection(staleEcho, staleEcho, staleEcho, staleEcho, 0, staleEcho)
        }
        SystemClock.sleep(400)
        val trace = sampleStrip(600)
        val caretAfter = afterKeyboardQueue(board) { getRawCaret() }
        log("ECHO after stale echo caret=$caretAfter strip=$trace editor=${editorText()}")
        assertEquals("a late echo must not move the caret off the end", caretAtEnd, caretAfter)
        assertEquals(
            "a late echo must not replace the leftover menu with the whole-sentence page: $trace",
            REMAINDER_LEADER,
            trace.last(),
        )
    }

    /**
     * The gate that drops candidates from an older response must keep working: after the user
     * types on, the page of the previous response may not be painted again.
     */
    @Test
    fun previousResponsePageIsRejected() = withTestKeyboard { board, type ->
        type("wo")
        await("the wo menu") { stripTexts().isNotEmpty() }
        val page = displayedPage()
        log("STALE page=${pageTexts()} current=${page?.isCurrentPage()}")
        assertNotNull("the strip must be bound to one response page", page)
        assertTrue("the displayed page belongs to the current response", page!!.isCurrentPage())
        val before = pageTexts()

        type("q")
        await("the woq menu") { stripTexts().isNotEmpty() && pageTexts() != before }
        val now = displayedPage()
        log("STALE after typing q page=${pageTexts()} current=${now?.isCurrentPage()} stale=${page.isCurrentPage()}")
        assertFalse("the previous response page must be stale once the input moved on", page.isCurrentPage())
        assertTrue("the strip must be re-bound to the newer response", now != null && now.isCurrentPage())
        val engineAfter = afterKeyboardQueue(board) { getCandidates(0, 12).map { it.text } }
        assertEquals(
            "the strip must show the newer response, not the previous page",
            engineAfter,
            stripTexts().take(engineAfter.size),
        )
    }

    // ---------------------------------------------------------------- harness

    private fun withTestKeyboard(
        block: suspend (KeyboardView, suspend (String) -> Unit) -> Unit,
    ) = runBlocking<Unit> {
        check(context.packageName.endsWith(".debug"))
        val prefs = AppPrefs.defaultInstance()
        val smart = SmartInputPrefs(context)
        val glide = GlidePrefs(context)
        val prompt = context.getSharedPreferences("screenshot_send", Context.MODE_PRIVATE)
        val hadPromptSetting = prompt.contains("permission_requested")
        val previousPrompt = prompt.getBoolean("permission_requested", false)
        val previousStorage = prefs.profile.dataStorageMode.getValue()
        val previousInline = prefs.general.inlinePreeditMode.getValue()
        // The first-run guide owns MainActivity until it is finished; a device that has never
        // seen it must not turn this test into "SetupActivity took the focus".
        val previousWelcomeSeen = prefs.profile.setupWelcomeSeen.getValue()
        val previousStorageChosen = prefs.profile.setupStorageChosen.getValue()
        val previousLayout = smart.layout
        val previousCorrection = smart.correction
        val previousGlide = glide.enabled
        var activity: MainActivity? = null
        var previousSchema = ""
        var session: RimeSession? = null
        try {
            prompt.edit().putBoolean("permission_requested", true).commit()
            prefs.profile.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
            prefs.profile.setupWelcomeSeen.setValue(true)
            prefs.profile.setupStorageChosen.setValue(true)
            // The reported case runs with the default inline preedit mode: the composition
            // lives in the keyboard, the host editor only sees the composing region.
            prefs.general.inlinePreeditMode.setValue(InlinePreeditMode.COMPOSING_TEXT)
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
            }
            await("unshifted Chinese keyboard") {
                main { keyboard() != null && KeyboardWindow.currentKeyboard.displayedAsciiMode == false }
            }
            await("editor ready") {
                main { descendants(launched.window.decorView).filterIsInstance<EditText>().any { it.hasFocus() } }
            }

            val typed = StringBuilder()
            block(board) { input ->
                // Real key presses, not a scripted engine sequence: the reported bug showed
                // up after ordinary typing, so the typing-preview path must run too.
                typeByKeys(board, input)
                typed.append(input)
                val expected = typed.toString()
                val deadline = SystemClock.uptimeMillis() + 15_000
                var composed = ""
                while (SystemClock.uptimeMillis() < deadline) {
                    composed = afterKeyboardQueue(board) { getRawInput() }
                    if (composed == expected) break
                    delay(50)
                }
                assertEquals("the pressed keys must compose the input", expected, composed)
            }
        } finally {
            runCatching {
                if (hadPromptSetting) prompt.edit().putBoolean("permission_requested", previousPrompt).commit()
                else prompt.edit().remove("permission_requested").commit()
            }
            prefs.profile.dataStorageMode.setValue(previousStorage)
            prefs.profile.setupWelcomeSeen.setValue(previousWelcomeSeen)
            prefs.profile.setupStorageChosen.setValue(previousStorageChosen)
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

    /** The compact strip currently on screen, if any. */
    private fun candidateStrip(): RecyclerView? = WindowInspector.getGlobalWindowViews().asSequence()
        .flatMap(::descendants)
        .filterIsInstance<RecyclerView>()
        .firstOrNull { it.id == R.id.candidate_view && it.isShown && it.width > 0 && it.height > 0 }

    /** Types [input] by pressing the keys, at the pace of a fast user. */
    private fun typeByKeys(board: KeyboardView, input: String) {
        val keys = main { KeyboardWindow.currentKeyboard.keys.toList() }
        for (letter in input) {
            val key = keys.firstOrNull { it.click?.code == android.view.KeyEvent.KEYCODE_A + letter.code - 'a'.code }
                ?: error("no key for $letter")
            val point = Point(key.x + key.width / 2f, key.y + key.height / 2f)
            val down = main {
                SystemClock.uptimeMillis().also { now ->
                    dispatchTo(board, now, now, MotionEvent.ACTION_DOWN, point)
                }
            }
            SystemClock.sleep(24)
            main { dispatchTo(board, down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, point) }
            SystemClock.sleep(45)
        }
    }

    /** Strip first-row samples while a response settles; keeps the timing visible in the log. */
    private fun sampleStrip(durationMs: Long): List<String> {
        val deadline = SystemClock.uptimeMillis() + durationMs
        val samples = mutableListOf<String>()
        while (SystemClock.uptimeMillis() < deadline) {
            val first = stripTexts().firstOrNull().orEmpty()
            if (samples.lastOrNull() != first) samples += first
            SystemClock.sleep(40)
        }
        if (samples.isEmpty()) samples += ""
        return samples
    }

    /** Raw input, caret, cache and the host's composing region, for before/after evidence. */
    private suspend fun engineState(board: KeyboardView): String = afterKeyboardQueue(board) {
        "raw=${getRawInput()} caret=${getRawCaret()} preview=${compositionCached.preedit} " +
            "composing=${statusCached.isComposing} menu=${getCandidates(0, 4).joinToString("|") { it.text }}"
    } + " editor=${editorText()}"

    /** The host editor's text: with inline preedit on, this is the composition the user sees. */
    private fun editorText(): String = main {
        WindowInspector.getGlobalWindowViews().asSequence()
            .flatMap(::descendants)
            .filterIsInstance<EditText>()
            .firstOrNull { it.hasFocus() }
            ?.text?.toString().orEmpty()
    }

    private fun stripTexts(): List<String> = main {
        val strip = candidateStrip() ?: return@main emptyList()
        val adapter = strip.adapter as? CompactCandidateViewAdapter ?: return@main emptyList()
        adapter.items.map { it.candidate.text }
    }

    /** The response page the visible strip was built from. */
    private fun pageTexts(): List<String> = main {
        val strip = candidateStrip() ?: return@main emptyList()
        val adapter = strip.adapter as? CompactCandidateViewAdapter ?: return@main emptyList()
        adapter.items.filter { it.index >= 0 }.map { it.candidate.text }
    }

    private suspend fun displayedPage(): CandidateContext? {
        val page: CandidateContext? = main {
            val strip = candidateStrip() ?: return@main null
            val adapter = strip.adapter as? CompactCandidateViewAdapter ?: return@main null
            adapter.items.firstOrNull { it.context != null }?.context
        }
        return page
    }

    /**
     * Taps the candidate row at [position] the way a finger does: down and up dispatched
     * into the IME window's root view, so the edge guard, the RecyclerView, the row's
     * gesture frame and the adapter click listener all run.
     */
    private fun tapCandidateRow(position: Int): Boolean {
        val strip = main { candidateStrip() } ?: return false
        main { strip.scrollToPosition(position) }
        instrumentation.waitForIdleSync()
        fun boundRow(): View? = main {
            (strip.findViewHolderForAdapterPosition(position) as? CandidateViewHolder)?.itemView
        }
        var itemView = boundRow()
        if (itemView == null) {
            SystemClock.sleep(200)
            instrumentation.waitForIdleSync()
            itemView = boundRow()
        }
        if (itemView == null) {
            log("TAP position=$position has no bound row")
            return false
        }
        val rect = main { screenRect(itemView) }
        val root = main { itemView.rootView }
        val centre = Point((rect.left + rect.right) / 2f, (rect.top + rect.bottom) / 2f)
        log("TAP position=$position rect=$rect centre=$centre")
        return tapView(root, centre)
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
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            x = point.x
            y = point.y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            size = 1f
        }
        val event = MotionEvent.obtain(
            down, whenTime, action, 1, arrayOf(properties), arrayOf(coordinates),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        return try {
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun screenRect(view: View): Rect {
        val point = IntArray(2)
        view.getLocationOnScreen(point)
        return Rect(point[0], point[1], point[0] + view.width, point[1] + view.height)
    }

    private fun keyboard(): KeyboardView? = WindowInspector.getGlobalWindowViews()
        .asSequence().flatMap(::descendants).filterIsInstance<KeyboardView>().firstOrNull { board ->
            board.isShown && descendants(board).filterIsInstance<com.liyu.ime.keyboard.KeyView>()
                .any { it.feedbackKeyCode == android.view.KeyEvent.KEYCODE_A }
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
        val limit = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < limit) {
            if (condition()) return
            SystemClock.sleep(20)
        }
        throw AssertionError("Timed out waiting for $label; strip=${stripTexts()}; windows=${windowSummary()}")
    }

    /** Windows on screen, so a guide or permission dialog that stole the focus is visible. */
    private fun windowSummary(): String = WindowInspector.getGlobalWindowViews().joinToString(";") { root ->
        "${root.javaClass.simpleName}${screenRect(root).toShortString()}"
    }

    private fun log(message: String) {
        Log.i(tag, message)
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
        const val TAG = "PrefixCandidateRefresh"
        const val SESSION_NAME = "PrefixCandidateRefreshDeviceTest"
        const val INPUT = "woqingchu"
        const val LEADER = "我清楚"
        const val PICK = "我"
        const val REMAINDER_LEADER = "清楚"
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
