// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import splitties.dimensions.dp

/**
 * The numeric page's top bar: one row of common punctuation, scrolled sideways, tapped to commit.
 *
 * The reference keyboard puts its punctuation on this kind of strip instead of a grid, because
 * the marks are a *sequence* — you scan left to right and stop at the one you want — so a single
 * row at a uniform pitch reads faster than wrapped columns.
 *
 * The strip takes the place of the candidate/tool bar on that page, so it adds no height: the
 * caller puts it in the bar's slot and gives it the bar's height. It owns no keyboard, theme or
 * commit policy — the caller supplies the ink colour and the commit action, and calls [applyInk]
 * when the theme changes. The mark order comes from [ReferencePunctuationCatalog].
 *
 * The right end carries a close X ([onDismiss]): the marks are a shortcut, and a user who wants
 * the plain tool bar back should be able to say so without leaving the numeric page. The X lives
 * inside the strip's own slot and never scrolls with the marks, so it costs no extra height.
 */
class ReferencePunctuationStrip(
    context: Context,
    ink: Int,
    private val onCommit: (String) -> Unit,
    /**
     * The marks to show, in display order.
     *
     * The caller narrows the shipped inventory with `ReferencePunctuationCatalog.marksExcept`
     * so a mark the numeric page's own key caps already commit is not offered twice. Empty
     * falls back to the full inventory: a blank strip would read as a rendering bug.
     */
    marks: List<String> = ReferencePunctuationCatalog.MARKS,
    /**
     * Tapped on the right-end X.
     *
     * The strip does not hide itself: hiding is a page-level decision (the caller owns the
     * bar's slot and knows when the numeric page ends), so it just reports the tap.
     */
    private val onDismiss: () -> Unit = {},
) : FrameLayout(context) {

    private val shownMarks: MutableList<String> = marks.ifEmpty { ReferencePunctuationCatalog.MARKS }.toMutableList()

    private fun dp(value: Int): Int = context.dp(value)

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    /** Kept so [applyInk] recolours in place instead of rebuilding the row. */
    private val cells = mutableListOf<TextView>()

    /** 最近一次 [applyInk] 的墨色：重建格子（[applyMarks]）时按它给新格子着色。 */
    private var currentInk: Int = ink

    /**
     * One width for every cell: the widest mark at [TEXT_SIZE_SP] plus both side paddings,
     * clamped into the tap-friendly band. Recomputed when the page hands a new mark list
     * ([applyMarks]); the list is otherwise fixed for the lifetime of a strip.
     */
    private var cellWidth = computeCellWidth()

    /** The X's slot: also its tap width, so the icon never decides how reachable it is. */
    private val closeWidth = dp(CLOSE_SLOT_DP)

    /**
     * The mark row.
     *
     * Its right padding reserves the X's slot, so the last mark can still be scrolled left of
     * the X instead of hiding underneath it. The X itself sits outside this scroll view.
     */
    private val scroller = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isFillViewport = true
        isHorizontalFadingEdgeEnabled = false
        clipToPadding = true
        contentDescription = "常用标点，左右滑动查看更多"
        setPadding(dp(EDGE_PADDING_DP), 0, dp(EDGE_PADDING_DP) + closeWidth, 0)
    }

    private val closeButton = CloseXView(context).apply {
        contentDescription = CLOSE_CONTENT_DESCRIPTION
        isClickable = true
        // A focusable child makes the scroll view jump to it on the first layout pass,
        // which opened this bar scrolled to its last page. Taps do not need focus.
        isFocusable = false
        setOnClickListener { onDismiss() }
    }

    private fun computeCellWidth(): Int {
        val paint = Paint().apply { textSize = TEXT_SIZE_SP * context.resources.displayMetrics.scaledDensity }
        val widest = shownMarks.maxOfOrNull { paint.measureText(it) }?.toInt() ?: 0
        return ReferencePunctuationCatalog.cellWidthPx(
            widestMarkPx = widest,
            horizontalPaddingPx = dp(SIDE_PADDING_DP),
            minPx = dp(MIN_CELL_DP),
            maxPx = dp(MAX_CELL_DP),
        )
    }

    init {
        buildCells()
        scroller.addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(
            scroller,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        // Last child wins the touch, so the X sits above the row it overlaps.
        addView(
            closeButton,
            FrameLayout.LayoutParams(closeWidth, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.END
            },
        )
        applyInk(ink)
    }

    /** 按 [shownMarks] 重建格子行；宽高与空隙沿用同一套，不改变条的高度。 */
    private fun buildCells() {
        cells.clear()
        row.removeAllViews()
        for (mark in shownMarks) {
            val cell = TextView(context).apply {
                text = mark
                textSize = TEXT_SIZE_SP
                gravity = Gravity.CENTER
                includeFontPadding = false
                setSingleLine(true)
                contentDescription = "标点$mark"
                isClickable = true
                // Same reason as the X above: no focus, no first-layout jump to the last mark.
                isFocusable = false
                setOnClickListener { onCommit(mark) }
            }
            cells.add(cell)
            // Long press is deliberately unbound: the strip is a commit surface, and holding a
            // mark must not open the variant popup the symbol panel offers.
            row.addView(cell, LinearLayout.LayoutParams(cellWidth, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    /**
     * 换一页时换一份标点清单。
     *
     * 数字页与符号页底部键帽能直接打的字符不同（符号页本身就有 `。，、？！.`），条上的
     * **差集**因此要跟着页走：同一份清单会让某一页出现「顶上和键上重复」或「键上有、
     * 条上却没有入口」。清单没变时直接返回，不重建视图。
     */
    fun applyMarks(marks: List<String>) {
        val next = marks.ifEmpty { ReferencePunctuationCatalog.MARKS }
        if (next == shownMarks) return
        shownMarks.clear()
        shownMarks.addAll(next)
        cellWidth = computeCellWidth()
        buildCells()
        applyInk(currentInk)
        resetScroll()
    }

    /** Recolours text, X and ripple of every cell; the row itself is never rebuilt. */
    fun applyInk(color: Int) {
        currentInk = color
        val ripple = ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, RIPPLE_ALPHA))
        for (cell in cells) {
            cell.setTextColor(color)
            cell.background = RippleDrawable(ripple, ColorDrawable(Color.TRANSPARENT), null)
        }
        closeButton.ink = color
        closeButton.background = RippleDrawable(ripple, ColorDrawable(Color.TRANSPARENT), null)
    }

    /** Back to the most-used marks; called whenever the strip becomes the visible bar. */
    fun resetScroll() {
        scroller.scrollTo(0, 0)
    }

    /**
     * The X itself.
     *
     * Drawn as two strokes rather than a `✕` glyph: the code point is missing from some device
     * fonts, which would render a tofu box on the one control that must always be recognisable.
     * The touch slot is the parent's business (44 dp wide, bar height tall); this only fills the
     * middle of it.
     */
    private class CloseXView(context: Context) : View(context) {
        var ink: Int = Color.BLACK
            set(value) {
                field = value
                invalidate()
            }

        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 1.9f * resources.displayMetrics.density
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val radius = minOf(width, height) * 0.17f
            if (radius <= 0f) return
            line.color = ink
            val cx = width / 2f
            val cy = height / 2f
            canvas.drawLine(cx - radius, cy - radius, cx + radius, cy + radius, line)
            canvas.drawLine(cx + radius, cy - radius, cx - radius, cy + radius, line)
        }
    }

    private companion object {
        const val TEXT_SIZE_SP = 20f
        const val SIDE_PADDING_DP = 10
        const val MIN_CELL_DP = 36
        const val MAX_CELL_DP = 56
        const val EDGE_PADDING_DP = 4
        const val RIPPLE_ALPHA = 24

        /** The X's slot width; also its tap width. */
        const val CLOSE_SLOT_DP = 44

        const val CLOSE_CONTENT_DESCRIPTION = "隐藏标点条"
    }
}
