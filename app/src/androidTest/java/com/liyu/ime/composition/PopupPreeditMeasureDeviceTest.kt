/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.ime.composition

import android.text.Layout
import android.view.View
import android.view.ViewGroup
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.osfans.trime.core.CompositionProto
import com.liyu.data.theme.ColorManager
import com.liyu.data.theme.ThemeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import splitties.views.setPaddingDp
import kotlin.math.ceil

/** Uses Android's real weighted/WRAP_CONTENT measurement, with the floating window's constraints. */
@RunWith(AndroidJUnit4::class)
class PopupPreeditMeasureDeviceTest {
    private fun withMeasuredPreedit(text: String, check: (PreeditUi, ConstraintLayout, Int) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            // Load the configured reference theme without changing the user's theme preference.
            ThemeManager.activeTheme
            val scope = requireNotNull(ColorManager.currentScope())
            assertTrue("the reference iOS theme is required", scope.theme.isIosStyle)
            val ui = PreeditUi(
                context, scope,
                setupPreeditView = { setPaddingDp(3, 1, 3, 1) },
                fillAvailableWidth = false,
            )
            val parent = ConstraintLayout(context)
            parent.addView(ui.root, ConstraintLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            })
            ui.update(CompositionProto(length = text.length, cursorPos = text.length, selStart = 0, selEnd = text.length, preedit = text))
            val widthLimit = (240 * context.resources.displayMetrics.density).toInt()
            parent.measure(
                View.MeasureSpec.makeMeasureSpec(widthLimit, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            parent.layout(0, 0, parent.measuredWidth, parent.measuredHeight)
            check(ui, parent, widthLimit)
        }
    }

    @Test
    fun fullPinyinTailFitsInContentSizedPopup() {
        listOf("hao", "ni'hao", "nü'er", "你好'ni'hao").forEach { text ->
            withMeasuredPreedit(text) { ui, parent, _ ->
                val view = ui.preedit
                assertEquals(text, view.text.toString())
                val desired = ceil(Layout.getDesiredWidth(view.text, view.paint).toDouble()).toInt()
                val available = view.width - view.compoundPaddingLeft - view.compoundPaddingRight
                assertTrue("'$text' must retain its last glyph: desired=$desired available=$available", available >= desired)
                val right = view.layout.getPrimaryHorizontal(text.length) + view.compoundPaddingLeft - view.scrollX
                assertTrue("the last glyph must be inside its visible text viewport", right <= view.width - view.compoundPaddingRight + 1)
                assertTrue(ui.root.right <= parent.width)
            }
        }
    }

    @Test
    fun longPreeditRetainsTextAndRespectsPopupWidthLimit() {
        val text = List(40) { "ni'hao" }.joinToString("'")
        withMeasuredPreedit(text) { ui, parent, widthLimit ->
            assertEquals("overflow handling must not truncate the composition data", text, ui.preedit.text.toString())
            assertTrue(parent.width in 1..widthLimit)
            assertTrue(ui.root.right <= parent.width)
            assertTrue(ui.preedit.right <= ui.root.width)
        }
    }
}
