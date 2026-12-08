package com.liyu.ime.smart

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/** Monochrome outline, independent of Android's colored emoji font fallback. */
object ReferenceEmojiIcon {
    fun draw(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = size / 16f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawCircle(cx, cy, (size - paint.strokeWidth) / 2, paint)
        canvas.drawArc(RectF(cx-size*.24f, cy-size*.14f, cx+size*.24f, cy+size*.26f),
            10f, 160f, false, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(cx-size*.17f, cy-size*.12f, size*.045f, paint)
        canvas.drawCircle(cx+size*.17f, cy-size*.12f, size*.045f, paint)
    }
}
