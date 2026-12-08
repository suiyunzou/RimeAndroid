// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ui.settingskit

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

internal class ChevronDrawable(
    color: Int,
    private val markWidth: Int,
    private val markHeight: Int,
    strokeWidth: Float,
    private val down: Boolean = false,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        this.strokeWidth = strokeWidth
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    override fun getIntrinsicWidth() = markWidth
    override fun getIntrinsicHeight() = markHeight

    override fun draw(canvas: Canvas) {
        val inset = paint.strokeWidth / 2f
        path.rewind()
        if (down) {
            path.moveTo(bounds.left + inset, bounds.top + inset)
            path.lineTo(bounds.exactCenterX(), bounds.bottom - inset)
            path.lineTo(bounds.right - inset, bounds.top + inset)
        } else {
            path.moveTo(bounds.right - inset, bounds.top + inset)
            path.lineTo(bounds.left + inset, bounds.exactCenterY())
            path.lineTo(bounds.right - inset, bounds.bottom - inset)
        }
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
