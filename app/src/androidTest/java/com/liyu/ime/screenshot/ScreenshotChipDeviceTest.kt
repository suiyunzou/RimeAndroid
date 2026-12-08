package com.liyu.ime.screenshot

import android.content.res.Configuration
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScreenshotChipDeviceTest {
    @Test
    fun onlyTapSendsAndOnlyLeftSwipeDismisses() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val density = context.resources.displayMetrics.density
            val chip = ScreenshotChipView(context)
            chip.measure(View.MeasureSpec.makeMeasureSpec((384 * density).toInt(), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec((40 * density).toInt(), View.MeasureSpec.EXACTLY))
            chip.layout(0, 0, chip.measuredWidth, chip.measuredHeight)
            var sent = 0
            var dismissed = 0
            chip.onSendClick = { sent++ }
            chip.onDismissClick = { dismissed++ }
            fun event(action: Int, x: Float, y: Float) {
                val now = SystemClock.uptimeMillis()
                MotionEvent.obtain(now, now, action, x * density, y * density, 0).also {
                    chip.dispatchTouchEvent(it); it.recycle()
                }
            }
            event(MotionEvent.ACTION_DOWN, 80f, 20f)
            event(MotionEvent.ACTION_UP, 80f, 20f)
            assertEquals(1, sent)
            event(MotionEvent.ACTION_DOWN, 80f, 20f)
            event(MotionEvent.ACTION_MOVE, 10f, 20f)
            event(MotionEvent.ACTION_UP, 10f, 20f)
            assertEquals(1, dismissed)
            assertEquals(1, sent)
            for ((x, y) in listOf(150f to 20f, 80f to 90f)) {
                chip.translationX = 0f
                event(MotionEvent.ACTION_DOWN, 80f, 20f)
                event(MotionEvent.ACTION_MOVE, x, y)
                event(MotionEvent.ACTION_UP, x, y)
            }
            event(MotionEvent.ACTION_DOWN, 80f, 20f)
            event(MotionEvent.ACTION_MOVE, 10f, 20f)
            event(MotionEvent.ACTION_CANCEL, 10f, 20f)
            assertEquals(1, dismissed)
            assertEquals(1, sent)
            chip.animate().cancel()
        }
    }

    @Test
    fun compactChipContainsOnlyThumbnailAndSingleLineTitleAtLargeFontSizes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (scale in listOf(1f, 1.5f, 2f)) {
                val base = instrumentation.targetContext
                val context = base.createConfigurationContext(Configuration(base.resources.configuration).apply { fontScale = scale })
                val density = context.resources.displayMetrics.density
                val chip = ScreenshotChipView(context)
                chip.measure(View.MeasureSpec.makeMeasureSpec((320 * density).toInt(), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec((40 * density).toInt(), View.MeasureSpec.EXACTLY))
                chip.layout(0, 0, chip.measuredWidth, chip.measuredHeight)
                assertEquals(2, chip.childCount)
                val title = chip.getChildAt(1) as TextView
                assertEquals("发送图片", title.text.toString())
                assertEquals(1, title.lineCount)
                assertEquals(0, title.layout.getEllipsisCount(0))
                assertTrue(chip.measuredWidth <= (320 * density).toInt())
            }
        }
    }
}
