// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/** Shared keycap drawing for the live keyboard and the settings key map. */
object FlypyKeyHint {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(canvas: Canvas, bounds: RectF, label: String, hint: String, style: String,
             color: Int, muted: Int, typeface: Typeface, density: Float) {
        fun text(value: String, x: Float, y: Float, size: Float, ink: Int, align: Paint.Align = Paint.Align.CENTER, max: Float = bounds.width() - density * 6) {
            paint.apply { this.typeface = typeface; textSize = size * density; this.color = ink; textAlign = align }
            val measured = paint.measureText(value)
            if (measured > max && measured > 0) paint.textSize *= max / measured
            canvas.drawText(value, x, y - (paint.ascent() + paint.descent()) / 2f, paint)
        }
        val cx = bounds.centerX()
        val cy = bounds.centerY()
        when (style) {
            "main" -> {
                text(hint, cx, cy - density * 2, 17f, color)
                text(label, cx, bounds.bottom - density * 8, 10f, muted)
            }
            "corners" -> {
                text(label, cx, cy, 24f, color)
                hint.split('/').take(3).forEachIndexed { index, part ->
                    val left = index != 2
                    text(part, if (left) bounds.left + density * 3 else bounds.right - density * 3,
                        if (index == 0) bounds.top + density * 8 else bounds.bottom - density * 8,
                        9f, muted, if (left) Paint.Align.LEFT else Paint.Align.RIGHT, bounds.width() * .52f)
                }
            }
            else -> {
                text(label, cx, cy - density * 4, 24f, color)
                text(hint, cx, bounds.bottom - density * 8, 10f, muted)
            }
        }
    }
}
