// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Point
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import com.liyu.ime.R
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.liyu.core.RimeApi
import com.liyu.core.RimeMessage
import com.liyu.ime.candidates.CandidateViewHolder
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.daemon.RimeSession
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.composition.PreeditTextView
import com.liyu.ime.core.InlinePreeditMode
import com.liyu.ime.core.InputView
import com.liyu.ime.keyboard.CommonKeyboardActionListener
import com.liyu.ime.keyboard.KeyView
import com.liyu.ime.keyboard.KeyboardView
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ui.main.MainActivity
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
import org.kodein.di.instance
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Target-component check. Uses the isolated debug app and only synthetic input. */
@RunWith(AndroidJUnit4::class)
class TypingPreviewDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val evidenceLabel = InstrumentationRegistry.getArguments().getString("evidenceLabel", "manual").also {
        require(it.matches(Regex("[a-z0-9-]+")))
    }
    private fun evidence(extension: String) = File(context.filesDir, "typing-preview-$evidenceLabel.$extension")
    private data class Draw(val time: Long, val text: String)
    private data class Tap(val time: Long, val prefix: String)
    private data class CandidateDraw(val time: Long, val dimmed: Boolean)

    private fun <T> main(block: () -> T): T {
        var value: Result<T>? = null
        instrumentation.runOnMainSync { value = runCatching(block) }
        return requireNotNull(value).getOrThrow()
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            yieldAll(descendants(view.getChildAt(index)))
        }
    }

    private fun dismissNotificationPrompt() = main {
        val title = context.getString(R.string.notification_permission_title)
        val cancel = context.getString(android.R.string.cancel)
        WindowInspector.getGlobalWindowViews().filter { root ->
            descendants(root).filterIsInstance<TextView>().any { it.text.toString() == title }
        }.forEach { root ->
            descendants(root).filterIsInstance<TextView>().firstOrNull { it.isClickable && it.text.toString() == cancel }
                ?.performClick()
        }
    }

    private fun normalized(text: CharSequence): String =
        text.toString().lowercase().filter { it in 'a'..'z' }

    private fun await(label: String, timeout: Long = 20_000, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return
            SystemClock.sleep(10)
        }
        throw AssertionError("Timed out: $label")
    }

    private fun keyboard(): KeyboardView? = WindowInspector.getGlobalWindowViews()
        .asSequence().flatMap(::descendants).filterIsInstance<KeyboardView>()
        .firstOrNull { keyboard -> keyboard.isShown && descendants(keyboard)
            .filterIsInstance<KeyView>().any { it.feedbackKeyCode == KeyEvent.KEYCODE_A } }

    private fun keyView(keyboard: KeyboardView, code: Int): KeyView =
        descendants(keyboard).filterIsInstance<KeyView>().first { it.isShown && it.feedbackKeyCode == code }

    private fun keyCenter(keyboard: KeyboardView, key: KeyView): Pair<Float, Float> {
        val parentLocation = IntArray(2).also(keyboard::getLocationOnScreen)
        val keyLocation = IntArray(2).also(key::getLocationOnScreen)
        return (keyLocation[0] - parentLocation[0] + key.width / 2f) to
            (keyLocation[1] - parentLocation[1] + key.height / 2f)
    }

    private fun dispatchKeyTouch(
        keyboard: KeyboardView, down: Long, action: Int, point: Pair<Float, Float>,
        eventTime: Long = SystemClock.uptimeMillis(),
    ) {
        MotionEvent.obtain(down, eventTime, action, point.first, point.second, 0)
            .also { event -> try { keyboard.dispatchTouchEvent(event) } finally { event.recycle() } }
    }

    private suspend fun <T> afterKeyboardQueue(
        keyboard: KeyboardView,
        timeoutMs: Long = 5_000,
        block: suspend RimeApi.() -> T,
    ): T {
        // Joining a lazy Job directly starts it ahead of the keyboard queue.
        val result = CompletableDeferred<T>()
        main { keyboard.service.postRimeJob { result.complete(block()) } }
        return withTimeout(timeoutMs) { result.await() }
    }

    private fun tap(keyboard: KeyboardView, code: Int): Long {
        val center = main { keyCenter(keyboard, keyView(keyboard, code)) }
        val down = SystemClock.uptimeMillis()
        main { dispatchKeyTouch(keyboard, down, MotionEvent.ACTION_DOWN, center) }
        SystemClock.sleep(8)
        return main {
            SystemClock.uptimeMillis().also { dispatchKeyTouch(keyboard, down, MotionEvent.ACTION_UP, center) }
        }
    }

    private fun candidateRow(text: String): Pair<RecyclerView, CandidateViewHolder>? {
        for (list in WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
            .filterIsInstance<RecyclerView>().filter { it.id == R.id.candidate_view && it.isShown }) {
            for (index in 0 until list.childCount) {
                val row = list.getChildViewHolder(list.getChildAt(index)) as? CandidateViewHolder ?: continue
                if (row.text == text && row.itemView.getGlobalVisibleRect(Rect())) return list to row
            }
        }
        return null
    }

    private fun compactCandidateStrip(): RecyclerView? =
        WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
            .filterIsInstance<RecyclerView>().firstOrNull { it.id == R.id.candidate_view && it.isShown }

    private fun tapCandidate(pair: Pair<RecyclerView, CandidateViewHolder>, expectPressed: Boolean = false) {
        val (list, row) = pair
        val point = main {
            val visible = Rect()
            check(row.itemView.getGlobalVisibleRect(visible))
            val origin = Point()
            check(list.getGlobalVisibleRect(Rect(), origin))
            val x = visible.exactCenterX() - origin.x
            val y = visible.exactCenterY() - origin.y
            check(list.findChildViewUnder(x, y) === row.itemView) { "Tap must hit the intended visible candidate" }
            x to y
        }
        val down = SystemClock.uptimeMillis()
        main {
            MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, point.first, point.second, 0)
                .also { event -> try { list.dispatchTouchEvent(event) } finally { event.recycle() } }
            if (expectPressed) assertTrue("DOWN must reach the current candidate", row.itemView.isPressed)
        }
        SystemClock.sleep(8)
        main {
            MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, point.first, point.second, 0)
                .also { event -> try { list.dispatchTouchEvent(event) } finally { event.recycle() } }
        }
    }
    @Test
    fun shiftAppearanceMatchesInChineseAndEnglish() = runBlocking<Unit> {
        assertTrue(context.packageName.endsWith(".debug"))
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_RUN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        try {
            dismissNotificationPrompt()
            await("test editor window focus") { main { activity.hasWindowFocus() } }
            main { activity.showTestKeyboard() }
            await("visible letter keyboard") { main { keyboard() != null } }

            fun shiftColors(): Pair<Int, Int> = main {
                val key = keyView(requireNotNull(keyboard()), KeyEvent.KEYCODE_SHIFT_LEFT)
                val bitmap = Bitmap.createBitmap(key.width, key.height, Bitmap.Config.ARGB_8888)
                try {
                    key.draw(Canvas(bitmap))
                    val faceWidth = key.width - key.paddingLeft - key.paddingRight
                    val y = (key.paddingTop + key.height - key.paddingBottom) / 2
                    bitmap.getPixel(key.paddingLeft + faceWidth / 2, y) to
                        bitmap.getPixel(key.paddingLeft + faceWidth / 4, y)
                } finally {
                    bitmap.recycle()
                }
            }

            val initialKeyboard = main { requireNotNull(keyboard()) }
            val initialAsciiMode = afterKeyboardQueue(initialKeyboard) { getRuntimeOption("ascii_mode") }
            suspend fun setLanguage(ascii: Boolean) {
                afterKeyboardQueue(main { requireNotNull(keyboard()) }) { setRuntimeOption("ascii_mode", ascii) }
                await("keyboard language is ${if (ascii) "English" else "Chinese"}") {
                    main { KeyboardWindow.currentKeyboard.displayedAsciiMode == ascii && keyboard() != null }
                }
            }
            try {
                setLanguage(false)
                val chineseIdle = shiftColors()
                tap(main { requireNotNull(keyboard()) }, KeyEvent.KEYCODE_SHIFT_LEFT)
                val chineseShifted = shiftColors()
                assertTrue("Chinese Shift shows a filled arrow", chineseIdle.first != chineseShifted.first)
                assertEquals("Chinese Shift keeps its keycap color", chineseIdle.second, chineseShifted.second)
                tap(main { requireNotNull(keyboard()) }, KeyEvent.KEYCODE_SHIFT_LEFT)

                setLanguage(true)
                tap(main { requireNotNull(keyboard()) }, KeyEvent.KEYCODE_SHIFT_LEFT)
                val englishShifted = shiftColors()
                assertEquals("Shift arrow and keycap colors (ARGB)",
                    chineseShifted.toList().map { it.toUInt().toString(16) },
                    englishShifted.toList().map { it.toUInt().toString(16) })
                tap(main { requireNotNull(keyboard()) }, KeyEvent.KEYCODE_SHIFT_LEFT)
            } finally {
                main { KeyboardWindow.currentKeyboard.resetShift() }
                setLanguage(initialAsciiMode)
            }
        } finally {
            main { activity.finish() }
        }
    }

    @Test
    fun wheelAndLensRespondAndCapsComposeUntilSpace() = runBlocking<Unit> {
        assertTrue(context.packageName.endsWith(".debug"))
        val inline = AppPrefs.defaultInstance().general.inlinePreeditMode
        val previousInline = inline.getValue()
        val cursorPrefs = CursorGesturePrefs(context)
        val previousCursor = cursorPrefs.enabled
        val smartPrefs = SmartInputPrefs(context)
        val previousSlots = smartPrefs.wheelSlots
        val screenshotPrefs = context.getSharedPreferences("screenshot_send", android.content.Context.MODE_PRIVATE)
        val previousPrompt = screenshotPrefs.all["permission_requested"] as? Boolean
        val sessionName = "KeyboardRefinementsDeviceTest"
        var activity: MainActivity? = null
        var previousScript: Boolean? = null
        val session = RimeDaemon.createSession(sessionName)
        try {
            inline.setValue(InlinePreeditMode.DISABLE)
            cursorPrefs.enabled = true
            smartPrefs.wheelSlots = listOf("traditional")
            screenshotPrefs.edit().putBoolean("permission_requested", true).commit()
            withTimeout(120_000) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) delay(50)
                    assertTrue(selectSchema("wanxiang"))
                    previousScript = getRuntimeOption("traditionalization")
                }
            }
            val launched = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).setAction(Intent.ACTION_RUN)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            activity = launched
            dismissNotificationPrompt()
            await("test editor window focus") { main { launched.hasWindowFocus() } }
            main { launched.showTestKeyboard() }
            await("visible letter keyboard") { main { keyboard() != null } }
            val keyboard = main { requireNotNull(keyboard()) }
            val editor = main { descendants(launched.window.decorView).filterIsInstance<EditText>().first { it.hasFocus() } }
            afterKeyboardQueue(keyboard) {
                setRuntimeOption("ascii_mode", false)
                setRuntimeOption("traditionalization", false)
                clearComposition()
            }
            val waiting = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val blocked = main { keyboard.service.postRimeJob {
                waiting.complete(Unit)
                release.await()
            } }
            try {
                withTimeout(5_000) { waiting.await() }
                val center = main { keyCenter(keyboard, keyView(keyboard, KeyEvent.KEYCODE_SPACE)) }
                val down = main { SystemClock.uptimeMillis().also { dispatchKeyTouch(keyboard, it, MotionEvent.ACTION_DOWN, center) } }
                await("space wheel opens while the engine queue waits", 1_200) {
                    main { descendants(keyboard).filterIsInstance<RadialMenuView>().any { it.isActive } }
                }
                main {
                    val target = center.first to center.second - 56 * keyboard.resources.displayMetrics.density
                    dispatchKeyTouch(keyboard, down, MotionEvent.ACTION_MOVE, target)
                    val released = SystemClock.uptimeMillis()
                    dispatchKeyTouch(keyboard, down, MotionEvent.ACTION_UP, target)
                    assertEquals("繁", SpaceKeyLabel.script())
                    Log.i("KeyboardRefinements", "wheel badge=繁 after ${SystemClock.uptimeMillis() - released}ms with queue blocked")
                }
            } finally {
                release.complete(Unit)
                blocked.join()
            }
            val switched = afterKeyboardQueue(keyboard) {
                val actual = getRuntimeOption("traditionalization")
                setRuntimeOption("traditionalization", false)
                actual
            }
            assertTrue("native option must apply after earlier jobs drain", switched)
            for (letter in "nihao") tap(keyboard, KeyEvent.KEYCODE_A + letter.code - 'a'.code)
            tap(keyboard, KeyEvent.KEYCODE_SHIFT_LEFT)
            for (letter in "abc") tap(keyboard, KeyEvent.KEYCODE_A + letter.code - 'a'.code)
            tap(keyboard, KeyEvent.KEYCODE_SHIFT_LEFT)
            for (letter in "shijie") tap(keyboard, KeyEvent.KEYCODE_A + letter.code - 'a'.code)
            await("mixed candidate is visible") { main { candidateRow("你好ABC世界") != null } }
            assertEquals("", main { editor.text.toString() })
            tap(keyboard, KeyEvent.KEYCODE_SPACE)
            await("one host commit") { main { editor.text.toString() == "你好ABC世界" } }
            Log.i("KeyboardRefinements", "QWERTY caps toggle and space -> 你好ABC世界")

            fun editorPreview() = descendants(keyboard).filterIsInstance<ReferenceGestureOverlay>()
                .firstOrNull { it.isShown && it.width > 0 }
            val document = "周末去海边吧。\n天气不错。\n第三行"
            main {
                editor.setText(document)
                editor.setSelection(document.length)
            }
            // setText can restart the InputConnection. Wait for the new editor
            // before starting a gesture tied to its EditorInfo identity.
            instrumentation.waitForIdleSync()
            await("editor connection has the seeded text") {
                main { keyboard.service.currentInputConnection?.getTextBeforeCursor(3, 0)?.toString() == "第三行" }
            }
            afterKeyboardQueue(keyboard) { Unit }
            val origin = main { keyCenter(keyboard, keyView(keyboard, KeyEvent.KEYCODE_G)) }
            val down = main { SystemClock.uptimeMillis().also { dispatchKeyTouch(keyboard, it, MotionEvent.ACTION_DOWN, origin) } }
            await("visible editor preview", 1_200) { main { editorPreview() != null } }
            val releaseAt = main {
                assertEquals("the lens opens at the existing caret", document.length, editorPreview()?.caret)
                val density = keyboard.resources.displayMetrics.density
                val dragOrigin = origin.first - 7.5f * density to origin.second
                dispatchKeyTouch(keyboard, down, MotionEvent.ACTION_MOVE, dragOrigin,
                    eventTime = down + KeyFlickGesture.LONG_PRESS_MS - 1)
                assertEquals("a queued pre-hold sample does not move the lens", document.length, editorPreview()?.caret)
                assertEquals(document.length, editor.selectionStart)
                val paint = Paint().apply { textSize = 19 * density }
                val startX = paint.measureText("第三行")
                val firstLineY = origin.second - 48 * density
                val afterSecond = dragOrigin.first + (paint.measureText("周末") - startX) / 1.5f to firstLineY
                val afterThird = dragOrigin.first + (paint.measureText("周末去") - startX) / 1.5f to firstLineY
                dispatchKeyTouch(keyboard, down, MotionEvent.ACTION_MOVE, afterSecond)
                afterThird
            }
            await("diagonal drag puts both carets after 周末") {
                main { editor.selectionStart == 2 && editor.selectionEnd == 2 && editorPreview()?.caret == 2 }
            }
            main {
                dispatchKeyTouch(keyboard, down, MotionEvent.ACTION_UP, releaseAt)
                assertTrue("the keyboard text overlay closes on finger lift", editorPreview() == null)
            }
            await("final release position is applied in the host") {
                main { editor.selectionStart == 3 && editor.selectionEnd == 3 && editor.text.toString() == document }
            }
            Log.i("KeyboardRefinements", "cursor page third-line end -> both carets at 2 -> release at 3")
        } finally {
            main { activity?.finish() }
            session.runOnReady {
                clearComposition()
                previousScript?.let { setRuntimeOption("traditionalization", it) }
            }
            RimeDaemon.destroySession(sessionName)
            inline.setValue(previousInline)
            cursorPrefs.enabled = previousCursor
            smartPrefs.wheelSlots = previousSlots
            screenshotPrefs.edit().apply {
                if (previousPrompt == null) remove("permission_requested")
                else putBoolean("permission_requested", previousPrompt)
            }.commit()
        }
    }

    @Test
    fun longPinyinDrawsBeforeNativeCatchupAndRawEnterKeepsOrder() = runBlocking<Unit> {
        assertTrue("device verification must use the isolated debug package", context.packageName.endsWith(".debug"))
        val preferences = AppPrefs.defaultInstance()
        val inline = preferences.general.inlinePreeditMode
        val previousInline = inline.getValue()
        val previousStorage = preferences.profile.dataStorageMode.getValue()
        val screenshotPrefs = context.getSharedPreferences("screenshot_send", android.content.Context.MODE_PRIVATE)
        val hadScreenshotPrompt = screenshotPrefs.contains("permission_requested")
        val previousScreenshotPrompt = screenshotPrefs.getBoolean("permission_requested", false)
        screenshotPrefs.edit().putBoolean("permission_requested", true).commit()
        // The debug package is isolated from formal app data; restore its preferences below.
        preferences.profile.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
        inline.setValue(InlinePreeditMode.DISABLE)
        val sessionName = "TypingPreviewDeviceTest"
        var engineSession: RimeSession? = null
        var activity: MainActivity? = null
        var observer: ViewTreeObserver? = null
        var drawListener: ViewTreeObserver.OnDrawListener? = null
        val draws = mutableListOf<Draw>()
        val candidateDraws = mutableListOf<CandidateDraw>()
        val nativeFrames = CopyOnWriteArrayList<Draw>()
        val taps = mutableListOf<Tap>()
        val input = "jintianwomenquchifanranhouqugongyuanpabuzuihouyiqihuijia"
        val baseline = InstrumentationRegistry.getArguments().getString("phase1Baseline") == "true"
        val measurementsOnly = InstrumentationRegistry.getArguments().getString("phase1MeasurementsOnly") == "true"
        val serial = InstrumentationRegistry.getArguments().getString("phase1Serial") == "true"
        val captureScreenshot = InstrumentationRegistry.getArguments().getString("captureScreenshot") == "true"
        var nativeObserver: kotlinx.coroutines.Job? = null
        try {
            val session = RimeDaemon.createSession(sessionName)
            engineSession = session
            withTimeout(180_000) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) delay(50)
                    if (selectedSchemaId() != "wanxiang") {
                        assertTrue("bundled full pinyin must be available", selectSchema("wanxiang"))
                    }
                    setRuntimeOption("ascii_mode", false)
                    clearComposition()
                }
            }
            val launched = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).setAction(Intent.ACTION_RUN)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            activity = launched
            dismissNotificationPrompt()
            await("test editor window focus") { main { launched.hasWindowFocus() } }
            main { launched.showTestKeyboard() }
            await("visible letter keyboard") { main { keyboard() != null } }
            val keyboard = main { requireNotNull(keyboard()) }
            val editor = main {
                descendants(launched.window.decorView).filterIsInstance<EditText>().first { it.hasFocus() }
            }
            await("native editor initialization") {
                main { keyboard.service.currentInputConnection != null && editor.hasFocus() }
            }
            // Empty native state is established after the real editor's lifecycle barriers.
            val cleared = main { keyboard.service.postRimeJob {
                simulateKeySequence("ni")
                val probe = typingInputSnapshot()
                Log.i("TypingPreviewDevice", "probe raw=${getRawInput()} caret=${getRawCaret()} schema=${schemaCached.schemaId}" +
                    " snapshot=${probe?.input} preeditCodePoints=${probe?.composition?.preedit?.map { it.code.toString(16) }}")
                clearComposition()
            } }
            cleared.join()
            instrumentation.waitForIdleSync()
            assertTrue("use the standard smart-correction profile for both measurements", afterKeyboardQueue(keyboard) {
                getRuntimeOption("smart_correction") && !getRuntimeOption("correction_diagnostics")
            })
            val messages = session.run { messageFlow }
            nativeObserver = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                messages.collect { message ->
                    val composition = when (message) {
                        is RimeMessage.PagedCandidatesMessage -> message.context?.composition
                        is RimeMessage.BulkCandidatesMessage -> message.context?.composition
                        else -> null
                    }
                    val text = normalized(composition?.preedit.orEmpty())
                    if (text.isNotEmpty() && input.startsWith(text)) {
                        nativeFrames += Draw(SystemClock.uptimeMillis(), text)
                    }
                }
            }
            val preedit = main {
                WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<PreeditTextView>().first { it.isAttachedToWindow }
            }
            main {
                observer = preedit.viewTreeObserver
                drawListener = ViewTreeObserver.OnDrawListener {
                    val text = normalized(preedit.text)
                    if (preedit.isShown && text.isNotEmpty()) {
                        val time = SystemClock.uptimeMillis()
                        draws += Draw(time, text)
                        candidateDraws += CandidateDraw(time, (compactCandidateStrip()?.alpha ?: 1f) < 1f)
                    }
                }
                observer!!.addOnDrawListener(drawListener)
            }
            input.forEachIndexed { index, letter ->
                val started = SystemClock.uptimeMillis()
                val released = tap(keyboard, KeyEvent.KEYCODE_A + letter.code - 'a'.code)
                taps += Tap(released, input.take(index + 1))
                val remaining = 40 - (SystemClock.uptimeMillis() - started)
                if (remaining > 0) SystemClock.sleep(remaining)
            }
            await("the full pinyin actually drawn", 15_000) {
                main { draws.any { it.text == input } }
            }
            val fullDraw = main { draws.first { it.text == input }.time }
            val lastKeyToDraw = fullDraw - taps.last().time
            val tailVisible = main {
                val textLayout = requireNotNull(preedit.layout)
                preedit.compoundPaddingLeft + textLayout.getPrimaryHorizontal(preedit.text.length) - preedit.renderedHorizontalOffset <=
                    preedit.width - preedit.compoundPaddingRight + 1f
            }
            await("native engine catches up", 30_000) {
                nativeFrames.any { it.text == input }
            }
            val nativeReady = nativeFrames.first { it.text == input }.time
            val nativeLatencies = taps.map { key ->
                requireNotNull(nativeFrames.firstOrNull { it.time >= key.time && it.text.startsWith(key.prefix) })
                    .time - key.time
            }.sorted()
            val raw = session.runOnReady { getRawInput() }
            assertEquals("native keys must be neither lost nor duplicated", input, raw)
            assertEquals("preview must not commit into the editor", "", main { editor.text.toString() })
            val drawCopy = main { draws.toList() }
            val candidateDrawCopy = main { candidateDraws.toList() }
            val dimmedMs = candidateDrawCopy.zipWithNext().sumOf { (before, after) ->
                if (before.dimmed) after.time - before.time else 0L
            }
            val latencies = taps.mapNotNull { key -> drawCopy.firstOrNull {
                it.time >= key.time && it.text.startsWith(key.prefix)
            }?.let { it.time - key.time } }.sorted()
            val metrics = JSONObject().apply {
                put("input", input)
                put("key_count", taps.size)
                put("interval_ms", 40)
                put("smart_correction", true)
                put("draw_observations", drawCopy.size)
                put("observed_keys", latencies.size)
                put("key_to_draw_p50_ms", latencies[latencies.size / 2])
                put("key_to_draw_p95_ms", latencies[((latencies.size - 1) * 0.95).toInt()])
                put("last_key_to_full_draw_ms", lastKeyToDraw)
                put("last_key_to_native_ready_ms", nativeReady - taps.last().time)
                put("key_to_native_ready_p95_ms", nativeLatencies[((nativeLatencies.size - 1) * 0.95).toInt()])
                put("native_candidate_frames", nativeFrames.size)
                put("dimmed_candidate_draws", candidateDrawCopy.count { it.dimmed })
                put("dimmed_candidate_ms", dimmedMs)
                put("raw_exact", raw == input)
                put("latest_letter_visible", tailVisible)
                put("draws", JSONArray().apply { drawCopy.forEach { draw ->
                    put(JSONObject().put("uptime_ms", draw.time).put("text", draw.text))
                } })
            }
            evidence("json").writeText(metrics.toString(2))
            Log.i("TypingPreviewDevice", metrics.toString())
            suspend fun measureSerialReplay() {
                nativeObserver?.cancel()
                val perKey = afterKeyboardQueue(keyboard, timeoutMs = 60_000) {
                    clearComposition()
                    input.map { key ->
                        val started = SystemClock.elapsedRealtimeNanos()
                        if (baseline) typingInputSnapshot { processKey(key.code) }
                        else processPinyinLetters(key.toString())
                        SystemClock.elapsedRealtimeNanos() - started
                    }.also {
                        assertEquals("serial replay must preserve every letter", input, getRawInput())
                        clearComposition()
                    }
                }.sorted()
                metrics.put("serial_soft_key_p95_ms", perKey[((perKey.size - 1) * 0.95).toInt()] / 1e6)
                metrics.put("serial_soft_key_count", perKey.size)
                evidence("json").writeText(metrics.toString(2))
            }
            if (captureScreenshot) instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                evidence("png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            if (baseline || measurementsOnly) {
                if (serial) measureSerialReplay()
                return@runBlocking
            }
            assertEquals("the visible candidate strip must stay undimmed", 0, candidateDrawCopy.count { it.dimmed })
            assertEquals("every key needs a corresponding drawn prefix", taps.size, latencies.size)
            tap(keyboard, KeyEvent.KEYCODE_DEL)
            tap(keyboard, KeyEvent.KEYCODE_ENTER)
            await("backspace followed by raw Enter preserves FIFO") {
                main { editor.text.toString() == input.dropLast(1) }
            }
            assertEquals("", session.runOnReady { getRawInput() })
            main { editor.setText("") }
            val reset = main { keyboard.service.postRimeJob { clearComposition() } }
            reset.join()
            instrumentation.waitForIdleSync()
            "nihao".forEach { letter ->
                tap(keyboard, KeyEvent.KEYCODE_A + letter.code - 'a'.code)
                SystemClock.sleep(32)
            }
            await("visible current hello candidate") {
                main { candidateRow("你好") != null }
            }
            val appendGate = CompletableDeferred<Unit>()
            val appendEntered = CompletableDeferred<Unit>()
            main { keyboard.service.postReadOnlyRimeJob { appendEntered.complete(Unit); appendGate.await() } }
            try {
                withTimeout(5_000) { appendEntered.await() }
                tap(keyboard, KeyEvent.KEYCODE_M)
                tap(keyboard, KeyEvent.KEYCODE_A)
                val visible = main { requireNotNull(candidateRow("你好")) }
                assertEquals("pending append keeps candidate strip at full alpha", 1f, main { visible.first.alpha }, 0f)
                tapCandidate(visible, expectPressed = true)
            } finally { appendGate.complete(Unit) }
            val (selectedRaw, selectedPreedit) = afterKeyboardQueue(keyboard) {
                getRawInput() to compositionCached.preedit.orEmpty()
            }
            await("optimistic choice preserves the pending suffix") {
                val editorText = main { editor.text.toString() }
                selectedRaw.endsWith("ma") &&
                    (editorText == "你好" || (editorText.isEmpty() && selectedPreedit.startsWith("你好")))
            }
            afterKeyboardQueue(keyboard) { clearComposition() }
            main { editor.setText("") }
            "nihao".forEach { letter -> tap(keyboard, KeyEvent.KEYCODE_A + letter.code - 'a'.code) }
            await("visible hello candidate before the control barrier") { main { candidateRow("你好") != null } }
            val gate = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<Unit>()
            main { keyboard.service.postRimeJob { entered.complete(Unit); gate.await() } }
            try {
                withTimeout(5_000) { entered.await() }
                tap(keyboard, KeyEvent.KEYCODE_DEL)
                tap(keyboard, KeyEvent.KEYCODE_O)
                val stale = main { requireNotNull(candidateRow("你好")) }
                assertEquals("a queued barrier keeps the strip at full alpha", 1f, main { stale.first.alpha }, 0f)
                tapCandidate(stale, expectPressed = true)
            } finally { gate.complete(Unit) }
            assertEquals("control barrier keeps the exact raw text", "nihao", afterKeyboardQueue(keyboard) { getRawInput() })
            await("fresh candidate after the control barrier") {
                main {
                    val row = candidateRow("你好")?.second
                    row?.selection?.let { selected ->
                        session.run { selected.context.matches(compositionCached, schemaCached.schemaId) }
                    } == true
                }
            }
            assertEquals("old candidate cannot cross a control barrier", "", main { editor.text.toString() })
            tapCandidate(main { requireNotNull(candidateRow("你好")) }, expectPressed = true)
            await("current visible candidate commits exactly once") { main { editor.text.toString() == "你好" } }
            assertEquals("", session.runOnReady { getRawInput() })
            metrics.put("candidate_pending_tap_preserved_suffix", true)
            metrics.put("candidate_past_control_barrier_rejected", true)
            metrics.put("candidate_final_tap_committed", "你好")
            metrics.put("raw_enter_and_backspace_order", true)
            main {
                editor.setText("()")
                editor.setSelection(1)
            }
            val pairGate = CompletableDeferred<Unit>()
            val pairEntered = CompletableDeferred<Unit>()
            main { keyboard.service.postReadOnlyRimeJob { pairEntered.complete(Unit); pairGate.await() } }
            try {
                withTimeout(5_000) { pairEntered.await() }
                tap(keyboard, KeyEvent.KEYCODE_N)
                tap(keyboard, KeyEvent.KEYCODE_DEL)
            } finally { pairGate.complete(Unit) }
            assertEquals("pending letter must be consumed by Backspace", "", afterKeyboardQueue(keyboard) { getRawInput() })
            assertEquals("Backspace must leave the surrounding pair intact", "()", main { editor.text.toString() })
            metrics.put("pair_backspace_ran_after_pending_letter", true)
            main { editor.setText("") }
            val inputView = main {
                WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<InputView>().first { it.isShown }
            }
            val actions: CommonKeyboardActionListener by inputView.instance()
            val atGate = CompletableDeferred<Unit>()
            val atEntered = CompletableDeferred<Unit>()
            main { keyboard.service.postReadOnlyRimeJob { atEntered.complete(Unit); atGate.await() } }
            try {
                withTimeout(5_000) { atEntered.await() }
                tap(keyboard, KeyEvent.KEYCODE_N)
                tap(keyboard, KeyEvent.KEYCODE_I)
                assertTrue("stock Wanxiang must handle the typed @", main { actions.tryEmailCandidates("@") })
                tap(keyboard, KeyEvent.KEYCODE_M)
                tap(keyboard, KeyEvent.KEYCODE_A)
            } finally { atGate.complete(Unit) }
            assertEquals("the letters after @ remain in the next composition", "ma", afterKeyboardQueue(keyboard) { getRawInput() })
            await("literal @ follows the preceding Chinese composition") {
                main { editor.text.toString().let { it.length > 1 && it.endsWith('@') && it.count { c -> c == '@' } == 1 } }
            }
            metrics.put("literal_at_preserved_key_order", true)
            afterKeyboardQueue(keyboard) { clearComposition() }
            main { editor.setText("") }
            afterKeyboardQueue(keyboard) { setRuntimeOption("ascii_mode", true) }
            try {
                val asciiGate = CompletableDeferred<Unit>()
                val asciiEntered = CompletableDeferred<Unit>()
                main { keyboard.service.postReadOnlyRimeJob { asciiEntered.complete(Unit); asciiGate.await() } }
                try {
                    withTimeout(5_000) { asciiEntered.await() }
                    tap(keyboard, KeyEvent.KEYCODE_N)
                    tap(keyboard, KeyEvent.KEYCODE_I)
                } finally { asciiGate.complete(Unit) }
                await("English keys retain their ordinary editor behavior") { main { editor.text.toString() == "ni" } }
                assertEquals("", afterKeyboardQueue(keyboard) { getRawInput() })
                metrics.put("ascii_passthrough_preserved", true)
            } finally {
                afterKeyboardQueue(keyboard) { setRuntimeOption("ascii_mode", false) }
            }
            evidence("json").writeText(metrics.toString(2))
            assertTrue("long pinyin must keep the newest letter in view", tailVisible)
            assertTrue("last pinyin draw took ${lastKeyToDraw}ms; target <=150ms", lastKeyToDraw in 0..150)
            if (serial) measureSerialReplay()
            Log.i("TypingPreviewDevice", "PASS raw/order/zero-preview-commit/optimistic-selection; lastDraw=${lastKeyToDraw}ms")
        } finally {
            nativeObserver?.cancel()
            main {
                if (observer?.isAlive == true && drawListener != null) observer!!.removeOnDrawListener(drawListener)
                activity?.finish()
            }
            engineSession?.let { withTimeout(30_000) { it.runOnReady { clearComposition() } } }
            inline.setValue(previousInline)
            preferences.profile.dataStorageMode.setValue(previousStorage)
            screenshotPrefs.edit().apply {
                if (hadScreenshotPrompt) putBoolean("permission_requested", previousScreenshotPrompt)
                else remove("permission_requested")
            }.commit()
            if (engineSession != null) RimeDaemon.destroySession(sessionName)
        }
    }
}
