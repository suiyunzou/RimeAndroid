// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.core.RimeApi
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.keyboard.KeyboardView
import com.liyu.ime.keyboard.KeyView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PinyinTouchCalibrationDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val calibration = PinyinTouchCalibration

    @Test
    fun calibrationUsesLiveKeyboardAndCanBeDisabledAndReset() = runBlocking<Unit> {
        assertTrue("test requires an isolated emulator profile with default settings", calibration.isEnabled(context))
        assertFalse("test requires a profile with no saved calibrations", calibration.hasProfiles(context))
        val storage = AppPrefs.defaultInstance().profile.dataStorageMode
        val previousStorage = storage.getValue()
        val screenshot = context.getSharedPreferences("screenshot_send", Context.MODE_PRIVATE)
        val previousPermissionRequest = screenshot.takeIf { it.contains("permission_requested") }
            ?.getBoolean("permission_requested", false)
        assertTrue(screenshot.edit().remove("permission_requested").commit())
        storage.setValue(DataStorageMode.APP_STORAGE)
        val session = RimeDaemon.createSession(javaClass.simpleName)
        var activity: PinyinTouchCalibrationActivity? = null
        try {
            withTimeout(180_000) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) delay(50)
                    if (selectedSchemaId() != "wanxiang") assertTrue(selectSchema("wanxiang"))
                    setRuntimeOption("ascii_mode", false)
                    clearComposition()
                }
            }
            val page = instrumentation.startActivitySync(
                Intent(context, PinyinTouchCalibrationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as PinyinTouchCalibrationActivity
            activity = page
            await("calibration page has window focus") { main { page.hasWindowFocus() } }
            main { pressText(page.window.decorView, "开始校准") }
            await("focused calibration editor and real full keyboard") {
                main { keyboard() != null && descendants(page.window.decorView).filterIsInstance<EditText>().any { it.hasFocus() } }
            }
            val keyboard = main { requireNotNull(keyboard()) }
            afterQueue(keyboard) { setRuntimeOption("ascii_mode", false) }
            val targetCount = calibration.state.value.total
            assertTrue(targetCount > 0)

            repeat(targetCount) { index ->
                await("prompt ${index + 1} drawn") { calibration.displayedPrompt?.completed == index }
                val target = requireNotNull(calibration.state.value.target)
                main { tapLetter(requireNotNull(keyboard()), target, useNeighbor = index == 0) }
                await("sample ${index + 1}, goal $target") { calibration.state.value.completed == index + 1 }
            }
            assertTrue(calibration.state.value.ready)
            assertEquals("", session.run { getRawInput() })
            assertFalse("calibration must not request photo access", screenshot.getBoolean("permission_requested", false))
            main { pressText(page.window.decorView, "应用校准") }
            assertTrue(calibration.hasProfiles(context))
            assertEquals(null, calibration.state.value.token)

            main { pressText(page.window.decorView, "高斯邻键评分") }
            assertFalse(calibration.isEnabled(context))
            assertTrue(calibration.hasProfiles(context))
            main { pressText(page.window.decorView, "高斯邻键评分") }
            assertTrue(calibration.isEnabled(context))

            main { pressText(page.window.decorView, "重置校准") }
            await("reset confirmation") { main { findLabel("重置") != null } }
            main { clickLabel(requireNotNull(findLabel("重置"))) }
            await("calibration cleared") { !calibration.hasProfiles(context) }
            assertTrue(calibration.isEnabled(context))
        } finally {
            activity?.let { main { it.finish() } }
            if (calibration.hasProfiles(context)) calibration.reset(context)
            calibration.setEnabled(context, true)
            RimeDaemon.destroySession(javaClass.simpleName)
            storage.setValue(previousStorage)
            screenshot.edit().apply {
                if (previousPermissionRequest == null) remove("permission_requested")
                else putBoolean("permission_requested", previousPermissionRequest)
            }.commit()
        }
    }

    private fun tapLetter(view: KeyboardView, letter: Char, useNeighbor: Boolean) {
        val code = KeyEvent.KEYCODE_A + (letter - 'a')
        val target = checkNotNull(view.pinyinTouchLayout?.key(code))
        val x = target.left + target.width * if (useNeighbor) 1.22f else 0.64f
        val y = target.top + target.height * 0.55f
        val down = SystemClock.uptimeMillis()
        val properties = Array(2) { index ->
            MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coordinates = Array(2) { index ->
            MotionEvent.PointerCoords().apply { this.x = x + index; this.y = y; pressure = 1f; size = 1f }
        }
        fun send(action: Int, pointers: Int) {
            val event = MotionEvent.obtain(
                down, SystemClock.uptimeMillis(), action, pointers, properties, coordinates,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try {
                view.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, 1)
        if (useNeighbor) {
            val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            send(MotionEvent.ACTION_POINTER_DOWN or second, 2)
            send(MotionEvent.ACTION_POINTER_UP or second, 2)
        }
        send(MotionEvent.ACTION_UP, 1)
    }

    private fun keyboard(): KeyboardView? = WindowInspector.getGlobalWindowViews()
        .asSequence().flatMap(::descendants).filterIsInstance<KeyboardView>()
        .firstOrNull { view -> view.isShown && descendants(view).filterIsInstance<KeyView>().any { it.feedbackKeyCode == KeyEvent.KEYCODE_A } }

    private fun findLabel(text: String): TextView? = WindowInspector.getGlobalWindowViews()
        .asSequence().flatMap(::descendants).filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == text }

    private fun pressText(root: View, text: String) {
        val label = descendants(root).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == text }
        clickLabel(label)
    }

    private fun clickLabel(label: TextView) {
        var button: View? = label
        while (button != null && !button.isClickable) button = button.parent as? View
        assertTrue("clickable control for ${label.text}", button?.performClick() == true)
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }

    private suspend fun afterQueue(view: KeyboardView, action: suspend RimeApi.() -> Unit) {
        val complete = CompletableDeferred<Unit>()
        main { view.service.postRimeJob { runCatching { action() }.fold(complete::complete, complete::completeExceptionally) } }
        withTimeout(10_000) { complete.await() }
    }

    private fun <T> main(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return requireNotNull(result).getOrThrow()
    }

    private fun await(label: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return
            SystemClock.sleep(10)
        }
        throw AssertionError("Timed out: $label")
    }
}
