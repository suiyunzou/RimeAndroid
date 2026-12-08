package com.liyu.ime.popup

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.View
import com.liyu.data.theme.ThemeScope

/** A joined keycap and enlarged head. Visual only: it cannot intercept a touch. */
internal class LetterPreviewView(
    context: Context,
    private val scope: ThemeScope,
    private val label: String,
    private val headLeft: Float,
    private val headWidth: Float,
    private val stemLeft: Float,
    private val stemWidth: Float,
    private val capHeight: Float,
) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Path()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        val t = 16 * d
        val b = t + 54 * d
        val bottom = b + 8 * d + capHeight
        val r = 8 * d
        val sr = minOf(8.5f * d, stemWidth / 2)
        val right = headLeft + headWidth
        val stemRight = stemLeft + stemWidth
        outline.apply {
            moveTo(headLeft + r, t)
            lineTo(right - r, t)
            quadTo(right, t, right, t + r)
            lineTo(right, b - r)
            quadTo(right, b, maxOf(stemRight, right - r), b)
            cubicTo(stemRight + 2*d, b, stemRight, b + 4*d, stemRight, b + 10*d)
            lineTo(stemRight, bottom - sr)
            quadTo(stemRight, bottom, stemRight - sr, bottom)
            lineTo(stemLeft + sr, bottom)
            quadTo(stemLeft, bottom, stemLeft, bottom - sr)
            lineTo(stemLeft, b + 10*d)
            cubicTo(stemLeft, b + 4*d, stemLeft - 2*d, b, minOf(stemLeft, headLeft + r), b)
            quadTo(headLeft, b, headLeft, b - r)
            lineTo(headLeft, t + r)
            quadTo(headLeft, t, headLeft + r, t)
            close()
        }
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = scope.colors.keyBackColor
        paint.setShadowLayer(8*d, 0f, 5*d, 0x33111111)
        canvas.drawPath(outline, paint)
        paint.clearShadowLayer()
        paint.color = scope.colors.keyTextColor
        paint.textSize = 33 * resources.displayMetrics.scaledDensity
        paint.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        paint.textAlign = Paint.Align.CENTER
        val available = headWidth - 8*d
        paint.textSize *= minOf(1f, available / paint.measureText(label).coerceAtLeast(1f),
            46*d / (paint.descent() - paint.ascent()).coerceAtLeast(1f))
        canvas.drawText(label, headLeft + headWidth/2, 43*d - (paint.ascent()+paint.descent())/2, paint)
    }
}
