// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.data.theme.ColorManager
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReferenceCursorOverlayDeviceTest {
    @Test
    fun capsuleFollowsTheCaretAlongTheTextAndAcrossLines() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var failure: Throwable? = null
        instrumentation.runOnMainSync {
            failure = runCatching {
                val view = ReferenceGestureOverlay(instrumentation.targetContext, emptyList())
                val density = view.resources.displayMetrics.density
                val width = (360 * density).roundToInt()
                val height = (220 * density).roundToInt()
                val board = ColorManager.currentScope()?.colors?.keyboardBackColor ?: Color.rgb(220, 221, 223)
                val capsule = if (ColorUtils.calculateLuminance(board) < .3) 0xff171717.toInt() else 0xfffcfcfd.toInt()
                val line = "0123456789ABCDEFGHIJ"
                val text = "$line\n$line\n$line"

                fun render(caret: Int, touchY: Float): Rect {
                    view.showCursor(text, caret, touchY * density)
                    view.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                    )
                    view.layout(0, 0, width, height)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        view.draw(Canvas(bitmap))
                        val pixels = IntArray(width * height)
                        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                        val bounds = Rect()
                        for (y in 0 until height) {
                            for (x in 0 until width) {
                                if (pixels[y * width + x] == capsule) bounds.union(x, y, x + 1, y + 1)
                            }
                        }
                        assertTrue("the lens must be drawn inside the keyboard", bounds.width() > width / 3)
                        assertTrue("the adjacent line remains in the document behind the lens",
                            (bounds.bottom until (bounds.bottom + 35f * density).toInt().coerceAtMost(height)).any { y ->
                                (width / 20 until width / 2).any { x -> pixels[y * width + x] != board }
                            })
                        return bounds
                    } finally {
                        bitmap.recycle()
                    }
                }

                val start = render(2, 88f)
                val sameCaret = render(2, 155f)
                val right = render(13, 155f)
                val below = render(line.length + 1 + 13, 155f)
                assertEquals("changing finger height alone does not move a stationary caret", start, sameCaret)
                assertTrue("the lens moves right along the same line", right.left > start.left + 20 * density)
                assertEquals(start.centerY(), right.centerY())
                assertTrue("the lens moves down with the next line", below.centerY() > right.centerY() + 12 * density)
                view.close()
                assertEquals(View.GONE, view.visibility)
                Log.i("ReferenceCursorOverlay", "capsule start=$start right=$right below=$below")
            }.exceptionOrNull()
        }
        failure?.let { throw it }
    }
}
