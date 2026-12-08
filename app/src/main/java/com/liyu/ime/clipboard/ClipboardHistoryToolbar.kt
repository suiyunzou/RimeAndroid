// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.clipboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.liyu.data.theme.ThemeScope
import splitties.dimensions.dp

/** One history header for direct entry, clipboard history and the segment panel. */
internal class ClipboardHistoryToolbar(
    context: Context,
    private val scope: ThemeScope,
    onBack: () -> Unit,
    onTab: (Int) -> Unit,
    onClear: () -> Unit,
    backToSegments: Boolean,
) : LinearLayout(context) {
    private var selected = 0
    private val tabs = listOf("最近记录", "收藏").mapIndexed { index, title ->
        TextView(context).apply {
            text = title
            textSize = 15f
            includeFontPadding = false
            gravity = Gravity.CENTER
            isFocusable = true
            contentDescription = title
            setOnClickListener { onTab(index) }
        }
    }
    private val track = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(3), context.dp(3), context.dp(3), context.dp(3))
        tabs.forEachIndexed { index, tab ->
            addView(tab, LayoutParams(context.dp(if (index == 0) 86 else 60), -1))
        }
    }
    private val back = Icon(false).apply {
        contentDescription = if (backToSegments) "返回分词" else "返回键盘"
        setOnClickListener { onBack() }
    }
    private val clear = Icon(true).apply {
        contentDescription = "清空最近记录"
        setOnClickListener { onClear() }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(8), context.dp(8), context.dp(12), context.dp(8))
        addView(back, LayoutParams(context.dp(48), context.dp(48)))
        addView(track, LayoutParams(-2, context.dp(48)))
        addView(View(context), LayoutParams(0, 1, 1f))
        addView(clear, LayoutParams(context.dp(48), context.dp(48)))
        refreshColors()
    }

    fun select(index: Int) {
        selected = index.coerceIn(0, 1)
        clear.contentDescription = if (selected == 0) "清空最近记录" else "清空收藏"
        refreshColors()
    }

    private fun pill(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = context.dp(20).toFloat()
    }

    fun refreshColors() {
        val ink = scope.colors.keyTextColor
        val background = scope.colors.keyboardBackColor
        track.background = pill(ColorUtils.blendARGB(background, ink, .06f))
        tabs.forEachIndexed { index, tab ->
            tab.setTextColor(ink)
            tab.isSelected = index == selected
            tab.background = RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 25)),
                pill(if (index == selected) ColorUtils.blendARGB(background, ink, .12f) else android.graphics.Color.TRANSPARENT),
                pill(android.graphics.Color.WHITE),
            )
        }
        listOf(back, clear).forEach {
            it.background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 25)), null, pill(android.graphics.Color.WHITE))
            it.invalidate()
        }
    }

    private inner class Icon(private val trash: Boolean) : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        init { isFocusable = true; isClickable = true }
        override fun onDraw(canvas: Canvas) {
            val x = width / 2f
            val y = height / 2f
            val unit = resources.displayMetrics.density
            pen.color = scope.colors.keyTextColor
            pen.strokeWidth = 1.7f * unit
            if (trash) {
                canvas.drawLine(x - 8 * unit, y - 7 * unit, x + 8 * unit, y - 7 * unit, pen)
                canvas.drawRoundRect(x - 6 * unit, y - 7 * unit, x + 6 * unit, y + 10 * unit, 2 * unit, 2 * unit, pen)
                canvas.drawLine(x - 3 * unit, y - 10 * unit, x + 3 * unit, y - 10 * unit, pen)
                for (side in listOf(-1, 1)) canvas.drawLine(x + side * 2 * unit, y - 3 * unit, x + side * 2 * unit, y + 6 * unit, pen)
            } else {
                canvas.drawLine(x + 3 * unit, y - 7 * unit, x - 3 * unit, y, pen)
                canvas.drawLine(x - 3 * unit, y, x + 3 * unit, y + 7 * unit, pen)
            }
        }
    }
}
