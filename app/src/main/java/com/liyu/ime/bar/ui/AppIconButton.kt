/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.bar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.content.ContextCompat
import com.liyu.ime.R

/**
 * The launcher icon pinned to the left end of the input bar.
 *
 * Only the adaptive icon's foreground artwork is drawn, so the slot carries no
 * plate of its own: the glyph sits directly on the bar background instead of on
 * a white rounded square. That artwork keeps the adaptive icon safe-zone
 * padding around the glyph, so the glyph's own alpha bounding box is measured
 * once and scaled to fill the slot rather than shrinking into it.
 *
 * The glyph is tinted with the bar's ink colour so it keeps contrast on light
 * and dark schemes. [com.liyu.ime.bar.InputBarDelegate] hides the whole slot
 * while a composition is live.
 */
class AppIconButton(context: Context) : View(context) {
    private val icon: Drawable? =
        ContextCompat.getDrawable(context, R.drawable.ic_app_icon_foreground)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipPath = Path()
    private val iconBounds = RectF()
    private val glyphRect: RectF by lazy { measureGlyphRect(icon) }
    private var inkColor = DEFAULT_INK
    private var highlightColor = DEFAULT_HIGHLIGHT

    init {
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true
        applyInkColor()
    }

    /** Bar ink colour; the glyph is flattened to it so every scheme keeps contrast. */
    fun setInkColor(color: Int) {
        if (inkColor == color) return
        inkColor = color
        applyInkColor()
    }

    /** Pressed-state tint drawn over the glyph only; the slot itself stays transparent. */
    fun setHighlightColor(color: Int) {
        if (highlightColor == color) return
        highlightColor = color
        invalidate()
    }

    private fun applyInkColor() {
        icon?.colorFilter = PorterDuffColorFilter(inkColor, PorterDuff.Mode.SRC_IN)
        invalidate()
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // Draw the largest square that fits the slot: the bar is one candidate
        // strip tall while composing, so the icon shrinks with it instead of
        // being cropped. The whole slot stays a valid touch target.
        val side = minOf(width, height).toFloat()
        if (side <= 0f) return
        val left = (width - side) / 2f
        val top = (height - side) / 2f
        iconBounds.set(left, top, left + side, top + side)

        val drawable = icon
        if (drawable != null) {
            val glyph = glyphRect
            // Scale about the glyph's own centre so the artwork's safe-zone
            // padding collapses and the visible glyph fills the slot width.
            val centerX = iconBounds.left + side * (glyph.left + glyph.right) / 2f
            val centerY = iconBounds.top + side * (glyph.top + glyph.bottom) / 2f
            val scale = if (glyph.width() > 0f) TARGET_FILL / glyph.width() else 1f
            val checkpoint = canvas.save()
            canvas.scale(scale, scale, centerX, centerY)
            drawable.setBounds(
                iconBounds.left.toInt(),
                iconBounds.top.toInt(),
                iconBounds.right.toInt(),
                iconBounds.bottom.toInt(),
            )
            drawable.draw(canvas)
            canvas.restoreToCount(checkpoint)
        }

        if (isPressed) {
            val radius = side * CORNER_RATIO
            clipPath.reset()
            clipPath.addRoundRect(iconBounds, radius, radius, Path.Direction.CW)
            val checkpoint = canvas.save()
            canvas.clipPath(clipPath)
            paint.color = highlightColor
            canvas.drawRect(iconBounds, paint)
            canvas.restoreToCount(checkpoint)
        }
    }

    private companion object {
        /**
         * Share of the slot width the visible glyph occupies. The artwork's
         * alpha box is narrower than the adaptive icon canvas, so this is a
         * fraction of the slot, not of the drawable.
         *
         * 横屏顶栏按微信同机实测定为与应用圆钮同档的 32 dp，图标本身铺满这一格，
         * 于是左端应用图标与右端两枚圆钮的视觉直径一致。
         */
        const val TARGET_FILL = 1f

        /** Rounded-square crop for the pressed tint (~22 %), matching a launcher icon mask. */
        const val CORNER_RATIO = 0.22f

        /** Alpha above which a pixel counts as glyph ink when measuring the box. */
        const val GLYPH_ALPHA_THRESHOLD = 32

        /** Dark-ink fallback used when the theme cannot resolve a text colour. */
        const val DEFAULT_INK = 0xFF3A3A3A.toInt()

        /** Neutral fallback used when the theme cannot resolve a text colour. */
        const val DEFAULT_HIGHLIGHT = 0x33000000

        /**
         * Visible fractions of the drawable box, measured from the alpha channel.
         * A drawable that cannot be sampled is treated as fully covered.
         */
        fun measureGlyphRect(drawable: Drawable?): RectF {
            val bitmap = (drawable as? BitmapDrawable)?.bitmap
                ?: return RectF(0f, 0f, 1f, 1f)
            val width = bitmap.width
            val height = bitmap.height
            if (width <= 0 || height <= 0) return RectF(0f, 0f, 1f, 1f)
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1
            for (y in 0 until height) {
                val row = y * width
                for (x in 0 until width) {
                    if (pixels[row + x].ushr(24) < GLYPH_ALPHA_THRESHOLD) continue
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
            if (maxX < minX || maxY < minY) return RectF(0f, 0f, 1f, 1f)
            return RectF(
                minX.toFloat() / width,
                minY.toFloat() / height,
                (maxX + 1).toFloat() / width,
                (maxY + 1).toFloat() / height,
            )
        }
    }
}
