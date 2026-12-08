/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.settingskit

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.content.Context
import android.util.TypedValue
import kotlin.math.roundToInt

/**
 * Rounded 「‹ 返回」 capsule used as the navigation icon of the redesigned top bar.
 *
 * The reference design replaces the old Android back arrow with a white (dark #2C2C2E in dark
 * mode) pill that carries the word 返回. A plain vector cannot draw text, so the pill is drawn
 * here with [Paint]; the toolbar gives it its intrinsic size.
 */
internal class BackPillDrawable(
    context: Context,
    palette: Palette,
) : Drawable() {
    private val density = context.resources.displayMetrics.density
    private val textPixels = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 18f, context.resources.displayMetrics)
    private val chevron = ChevronDrawable(palette.ink, (textPixels * .49f).roundToInt(), (textPixels * .95f).roundToInt(), 2f * density)
    private val gap = 7f * density

    private val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (palette.dark) 0xFF2C2C2E.toInt() else 0xFFFFFFFF.toInt()
        }

    private val borderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density
            color = palette.divider
        }

    private val textPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.ink
            textSize = textPixels
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.CENTER
        }

    override fun getIntrinsicWidth(): Int =
        (26 * density + chevron.intrinsicWidth + gap + textPaint.measureText("返回")).roundToInt()

    override fun getIntrinsicHeight(): Int = (40 * density).toInt()

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        val inset = 2f * density
        val rect = RectF(
            bounds.left + inset,
            bounds.top + inset,
            bounds.right - inset,
            bounds.bottom - inset,
        )
        val radius = rect.height() / 2f
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        canvas.drawRoundRect(rect, radius, radius, borderPaint)
        val baseline = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        val textWidth = textPaint.measureText("返回")
        val left = (rect.centerX() - (chevron.intrinsicWidth + gap + textWidth) / 2f).roundToInt()
        val top = (rect.centerY() - chevron.intrinsicHeight / 2f).roundToInt()
        chevron.setBounds(left, top, left + chevron.intrinsicWidth, top + chevron.intrinsicHeight)
        chevron.draw(canvas)
        canvas.drawText("返回", left + chevron.intrinsicWidth + gap + textWidth / 2f, baseline, textPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        borderPaint.alpha = alpha
        textPaint.alpha = alpha
        chevron.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
        textPaint.colorFilter = colorFilter
        chevron.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
