// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import com.liyu.ui.settingskit.Palette

class FlypyKeyboardMap(context: Context, private val palette: Palette, private val style: () -> String) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    init {
        contentDescription = "小鹤键位图：" + ('a'..'z').joinToString("；") { "${it.uppercaseChar()} ${FlypyLayout.hintFor(it)}" }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val gap = density * 4
        val keyWidth = (width - 11 * gap) / 10
        val rowHeight = height / 3f
        FlypyLayout.rows.forEachIndexed { row, letters ->
            val left = (width - letters.length * (keyWidth + gap) + gap) / 2
            letters.forEachIndexed { column, key ->
                val bounds = RectF(left + column * (keyWidth + gap), row * rowHeight + gap,
                    left + column * (keyWidth + gap) + keyWidth, (row + 1) * rowHeight - gap)
                paint.color = palette.group
                canvas.drawRoundRect(bounds, density * 5, density * 5, paint)
                FlypyKeyHint.draw(canvas, bounds, key.uppercase(), FlypyLayout.hintFor(key), style(),
                    palette.ink, palette.muted, Typeface.DEFAULT, density)
            }
        }
    }
}
