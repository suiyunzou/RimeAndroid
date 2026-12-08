// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.voice

import android.graphics.Insets
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.ime.core.InputView
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ime.smart.CalculatorWindow
import com.liyu.ime.smart.SmartInputPrefs
import com.liyu.ime.window.BoardWindow
import com.liyu.ime.window.BoardWindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kodein.di.direct
import org.kodein.di.instance

/** Open the synthetic input host first. Drives the real visible sheet without starting audio. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class VoiceFooterDeviceTest {
    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }

    @Test
    fun listeningSheetKeepsFooterClearAfterInsetsOnKeyboardAndToolPanel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var active: InputView? = null
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (active == null && SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync {
                active = WindowInspector.getGlobalWindowViews().asSequence()
                    .flatMap { it.descendants() }.filterIsInstance<InputView>()
                    .firstOrNull { it.isShown && it.width > 0 && it.height > 0 }
            }
            if (active == null) SystemClock.sleep(50)
        }
        val input = requireNotNull(active) { "Open the synthetic input host with this IME visible before running this test" }
        lateinit var manager: BoardWindowManager
        lateinit var keyboard: KeyboardWindow
        lateinit var calculator: CalculatorWindow
        lateinit var panel: VoicePanelView
        lateinit var originalInsets: WindowInsets
        lateinit var prefs: SmartInputPrefs
        lateinit var originalLayout: String
        lateinit var originalWindow: BoardWindow
        instrumentation.runOnMainSync {
            assertFalse("a live recording must not be disturbed", OfflineVoiceManager.isBusy())
            manager = input.di.direct.instance()
            keyboard = input.di.direct.instance()
            calculator = CalculatorWindow(input.di)
            panel = input.descendants().filterIsInstance<VoicePanelView>().single()
            originalInsets = requireNotNull(input.rootWindowInsets)
            prefs = SmartInputPrefs(input.context)
            originalLayout = prefs.layout
            // Read the current board only to restore the real UI; no production hook.
            val field = BoardWindowManager::class.java.getDeclaredField("currentWindow").apply { isAccessible = true }
            originalWindow = field.get(manager) as BoardWindow
            assertTrue("reference theme footer is required", manager.footerHeight > 0)
        }
        try {
            instrumentation.runOnMainSync {
                prefs.layout = "qwerty"
            }
            for ((label, board) in listOf("keyboard" to keyboard, "calculator" to calculator)) {
                instrumentation.runOnMainSync { manager.attachWindow(board) }
                instrumentation.waitForIdleSync()
                SystemClock.sleep(100)
                for (insetDp in listOf(0, 24)) {
                    instrumentation.runOnMainSync {
                        val bottom = (insetDp * input.resources.displayMetrics.density).toInt()
                        val inset = Insets.of(0, 0, 0, bottom)
                        input.onApplyWindowInsets(WindowInsets.Builder(originalInsets)
                            .setInsets(WindowInsets.Type.navigationBars(), inset)
                            .setInsets(WindowInsets.Type.systemGestures(), inset)
                            .setInsets(WindowInsets.Type.mandatorySystemGestures(), inset)
                            .build())
                        // These presentation setters never invoke the controller, microphone,
                        // recognizer, model store, permission activity, or downloader.
                        panel.setPhase(VoicePanelView.Phase.LISTENING)
                        panel.setCaption("界面边界测试")
                        panel.setAmplitude(0.2f)
                    }
                    instrumentation.waitForIdleSync()
                    SystemClock.sleep(100)
                    instrumentation.runOnMainSync {
                        assertEquals(manager.footerHeight, (panel.layoutParams as ConstraintLayout.LayoutParams).bottomMargin)
                        val boardPosition = IntArray(2).also { manager.view.getLocationOnScreen(it) }
                        val panelPosition = IntArray(2).also { panel.getLocationOnScreen(it) }
                        val footer = Rect(boardPosition[0], boardPosition[1] + manager.view.height - manager.footerHeight,
                            boardPosition[0] + manager.view.width, boardPosition[1] + manager.view.height)
                        val sheet = Rect(panelPosition[0], panelPosition[1], panelPosition[0] + panel.width, panelPosition[1] + panel.height)
                        assertTrue("listening sheet must be visible and measured", panel.isShown && panel.height > 0)
                        assertTrue("$label inset=$insetDp sheet=$sheet footer=$footer", sheet.bottom <= footer.top)
                        assertFalse("$label footer touch area must be outside the sheet", Rect.intersects(sheet, footer))
                        assertFalse("view-only exercise must not start recognition", OfflineVoiceManager.isBusy())
                        Log.i("VoiceFooterViewTest", "$label insetDp=$insetDp sheetBottom=${sheet.bottom} footerTop=${footer.top} footerHeight=${manager.footerHeight}")
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                panel.setPhase(VoicePanelView.Phase.HIDDEN)
                prefs.layout = originalLayout
                manager.attachWindow(originalWindow)
                input.onApplyWindowInsets(originalInsets)
                input.requestLayout()
            }
        }
    }
}
