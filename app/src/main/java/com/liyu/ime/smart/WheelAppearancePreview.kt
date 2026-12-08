// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View

/** The miniature uses the live renderer, so changing a style cannot leave a stale pictogram. */
class WheelAppearancePreview(context: Context, private val prefs: SmartInputPrefs,
    private val dark: Boolean, private val setting: String, private val value: String) : View(context) {
    private val density = resources.displayMetrics.density
    private val wheel = RadialMenuView(context).apply {
        previewDark = dark
        isHapticFeedbackEnabled = false
        setPreviewMode(true)
    }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val visibleBounds = Rect()
    private var originX = 150f * density
    private var motionStartedAt = 0L
    private val demonstratesMotion: Boolean
        get() = setting == "wheel_motion_style" && value == prefs.wheelMotionStyle && prefs.followFinger
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val virtualWidth = (300 * density).toInt()
        val virtualHeight = (174 * density).toInt()
        wheel.measure(MeasureSpec.makeMeasureSpec(virtualWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(virtualHeight, MeasureSpec.EXACTLY))
        wheel.layout(0, 0, virtualWidth, virtualHeight)
        wheel.configureAppearance(
            if (setting == "wheel_icon_visibility") value else prefs.wheelIconVisibility,
            if (setting == "wheel_focus_style") value else prefs.wheelFocusStyle,
            if (setting == "wheel_cursor_placement") value else prefs.wheelCursorPlacement,
            if (setting == "wheel_motion_style") value else prefs.wheelMotionStyle,
        )
        wheel.configurePreview(prefs.wheelSlots, if (setting == "wheel_style") value else prefs.wheelStyle,
            prefs.originGlow, prefs.followFinger,
            if (setting == "wheel_origin_placement") value else prefs.wheelOriginPlacement)
        originX = (if (setting == "wheel_origin_placement" && value == "finger") 128f else 150f) * density
        val gestureX = if (setting == "wheel_origin_placement") 128f * density else originX
        wheel.begin(originX, 150 * density, prefs.wheelSlots,
            if (setting == "wheel_style") value else prefs.wheelStyle, prefs.originGlow, prefs.followFinger,
            gestureOriginX = gestureX, gestureOriginY = 150 * density)
        if (setting != "wheel_style") wheel.update(gestureX, 95 * density)
        motionStartedAt = 0L
    }
    override fun onDraw(canvas: Canvas) {
        if (wheel.width == 0) return
        // Most tiles are settled snapshots, not independent animation loops.
        // Only the selected motion option plays once, on its own visible View.
        val motionEnabled = demonstratesMotion && wheel.previewAnimationsEnabled && isShown && getLocalVisibleRect(visibleBounds)
        val now = SystemClock.uptimeMillis()
        if (motionEnabled && motionStartedAt == 0L) motionStartedAt = now
        val elapsed = if (motionEnabled) (now - motionStartedAt).coerceAtLeast(0L) else DEMO_DURATION
        val animate = motionEnabled && elapsed < DEMO_DURATION
        if (demonstratesMotion) {
            val progress = ((elapsed - 180L) / 560f).coerceIn(0f, 1f)
            wheel.update(originX + (-42f + 84f * progress) * density, 95 * density)
        }
        val scale = minOf(width.toFloat() / wheel.width, height.toFloat() / wheel.height)
        canvas.save()
        canvas.translate((width-wheel.width*scale)/2, (height-wheel.height*scale)/2)
        canvas.scale(scale, scale)
        if (setting == "wheel_origin_placement") {
            pen.color = if (dark) 0xff48484b.toInt() else 0xffd3d4da.toInt()
            canvas.drawRoundRect(RectF(105*density, 139*density, 195*density, 160*density), 4*density, 4*density, pen)
        }
        wheel.drawPreviewFrame(canvas, elapsedMillis = 1500L + elapsed, settled = !animate)
        canvas.restore()
        if (animate) postInvalidateDelayed(32L)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) motionStartedAt = 0L
    }

    companion object { private const val DEMO_DURATION = 1200L }
}
