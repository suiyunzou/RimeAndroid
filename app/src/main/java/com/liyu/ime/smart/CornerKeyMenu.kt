// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import com.liyu.ime.R
import com.liyu.data.theme.ColorManager
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The bottom-right function key's long-press menu. The solid list is positioned
 * above the key when there is enough room. Choosing a row rebinds the key and
 * tapping elsewhere on the keyboard closes the list.
 *
 * The menu is a child of the keyboard's own FrameLayout, never a PopupWindow: a
 * popup opens in a *separate* window that the IME window's touchable region sits
 * above, so on a real device those taps never reach it. Living inside the IME
 * window means the card is simply the topmost child and no dispatch is involved
 * in making it touchable.
 *
 * The card is one canvas rather than a view per row.
 */
object CornerKeyMenu {
    /** One function per row. */
    private const val ROW_DP = 42

    /** Card inset: side padding, plus the room a selection fill needs. */
    private const val PAD_DP = 6

    private const val MIN_WIDTH_DP = 120
    private const val MAX_WIDTH_DP = 160
    private const val CORNER_DP = 20

    /** Air between the card and the key it belongs to. */
    private const val GAP_DP = 8

    /** The list never grows past this; beyond it the card scrolls. */
    private const val MAX_HEIGHT_DP = 264

    private const val CHECK = "✓"

    private var current: Session? = null

    /** The rebindable choices: the offline voice input plus the space-wheel functions. */
    fun options(prefs: SmartInputPrefs): List<String> = listOf("voice") + prefs.wheelSlots

    /**
     * Shows the list above [anchor] and calls [onSelect] once, after closing.
     * Returns false when the anchor has no keyboard host or the menu cannot open.
     */
    fun show(anchor: View, onSelect: (String) -> Unit): Boolean {
        if (!anchor.isAttachedToWindow) return false
        dismiss()
        val context = anchor.context
        val density = anchor.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()

        // The keyboard's FrameLayout (R.id.keyboard_view) wraps every KeyboardView
        // and is inside the IME window, unlike a PopupWindow. Adding to the
        // KeyboardView itself is unsafe: it indexes its children by key position.
        val host = generateSequence(anchor.parent) { it.parent }.filterIsInstance<View>()
            .firstOrNull { it.id == R.id.keyboard_view } as? FrameLayout
            ?: generateSequence(anchor.parent) { it.parent }.filterIsInstance<FrameLayout>()
                .firstOrNull { it.javaClass.simpleName == "KeyboardView" }
                ?.let { it.parent as? FrameLayout }
            ?: return false

        val palette = Palette.from(context, density)
        val choices = options(SmartInputPrefs(context)).distinct()
        if (choices.isEmpty()) return false
        val rows = choices.map { id ->
            Row(id, if (id == "voice") "语音" else SmartInputPrefs.LABELS[id] ?: id, checked = id == palette.cornerAction)
        }

        // Measure the card against the host, not the screen: the two differ on
        // pad-keeping IMEs and the card must never leave the host it lives in.
        val widest = rows.maxOfOrNull { palette.rowPaint.measureText(it.label) } ?: 0f
        val rowHeight = dp(ROW_DP)
        val pad = dp(PAD_DP)
        val hostWidth = host.width.takeIf { it > 0 } ?: host.resources.displayMetrics.widthPixels
        val hostHeight = host.height.takeIf { it > 0 } ?: rowHeight * (rows.size + 1)
        val cardWidth = (widest + pad * 4).roundToInt()
            .coerceIn(dp(MIN_WIDTH_DP), dp(MAX_WIDTH_DP))
            .coerceAtMost(max(hostWidth, rowHeight + pad) - pad)
        val fullHeight = rows.size * rowHeight + pad
        val anchorLocation = IntArray(2).also { anchor.getLocationInWindow(it) }
        val hostLocation = IntArray(2).also { host.getLocationInWindow(it) }
        // Anchor in host coordinates: the card is positioned as a host child.
        val anchorLeft = (anchorLocation[0] - hostLocation[0]).toFloat()
        val anchorTop = (anchorLocation[1] - hostLocation[1]).toFloat()
        val anchorBottom = anchorTop + anchor.height
        val roomAbove = (anchorTop - dp(GAP_DP)).coerceAtLeast(0f)
        val roomBelow = (hostHeight - anchorBottom - dp(GAP_DP)).coerceAtLeast(0f)
        // Above the key, unless it cannot fit there and there is more room below;
        // either way the card stays inside the host.
        val above = fullHeight <= roomAbove || roomAbove >= roomBelow
        val room = if (above) roomAbove else roomBelow
        val cardHeight = min(fullHeight, min(dp(MAX_HEIGHT_DP), max(room.roundToInt(), rowHeight + pad)))
        val scrollable = cardHeight < fullHeight
        val x = (anchorLeft + anchor.width / 2f - cardWidth / 2f).roundToInt()
            .coerceIn(pad, max(pad, hostWidth - cardWidth - pad))
        val y = (if (above) anchorTop - dp(GAP_DP) - cardHeight else anchorBottom + dp(GAP_DP)).roundToInt()
            .coerceIn(0, max(0, hostHeight - cardHeight))

        return Session(context, host, rows, palette, cardWidth, cardHeight, fullHeight, x, y, scrollable, onSelect).open()
    }

    fun dismiss() {
        current?.close()
    }

    /** One function. [pressed] and [checked] are the only per-frame state. */
    private class Row(val id: String, val label: String, val checked: Boolean) {
        var pressed = false
    }

    /**
     * One open menu: the full-size transparent catcher that dismisses the menu
     * when tapped, and the card above it. Both are host children and are
     * removed together, which is also what makes detach clean.
     */
    private class Session(
        context: Context,
        private val host: FrameLayout,
        private val rows: List<Row>,
        private val palette: Palette,
        private val cardWidth: Int,
        private val cardHeight: Int,
        private val fullHeight: Int,
        private val x: Int,
        private val y: Int,
        private val scrollable: Boolean,
        private val onSelect: (String) -> Unit,
    ) {
        private val card = Card(context, rows, palette, cardWidth, cardHeight, fullHeight, scrollable)

        /** Consume the whole outside tap, so closing the menu cannot also type a key. */
        private val catcher = View(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isFocusable = false
            setOnClickListener { close() }
        }

        private val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = close()
        }

        private var released = false

        fun open(): Boolean {
            if (!host.isAttachedToWindow) return false
            return runCatching {
                bindCard()
                host.addView(
                    catcher,
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
                )
                host.addView(
                    card,
                    FrameLayout.LayoutParams(cardWidth, cardHeight).apply {
                        leftMargin = x
                        topMargin = y
                    },
                )
                host.addOnAttachStateChangeListener(detach)
                current = this
                true
            }.getOrElse {
                close()
                false
            }
        }

        /** Rows are hit-tested on the single canvas; a drag becomes a scroll. */
        private fun bindCard() {
            var pressRow = -1
            var pressY = 0f
            var downOffset = 0
            var dragging = false
            val slop = android.view.ViewConfiguration.get(card.context).scaledTouchSlop
            card.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pressY = event.y
                        downOffset = card.scrollOffset
                        pressRow = card.rowAt(event.y)
                        dragging = false
                        rows.forEachIndexed { index, row -> row.pressed = index == pressRow }
                        card.invalidate()
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        if (!dragging && kotlin.math.abs(event.y - pressY) > slop) {
                            dragging = true
                            rows.forEach { it.pressed = false }
                            card.invalidate()
                        }
                        if (dragging && scrollable) {
                            // Drag up moves the list forward, as a real scroll would.
                            card.scrollOffset = (downOffset + (pressY - event.y).roundToInt())
                                .coerceIn(0, max(0, fullHeight - cardHeight))
                            card.invalidate()
                        }
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        val releasedIndex = if (event.x >= 0 && event.x < card.width) card.rowAt(event.y) else -1
                        rows.forEach { it.pressed = false }
                        card.invalidate()
                        val row = rows.getOrNull(pressRow)
                        pressRow = -1
                        if (!dragging && row != null && releasedIndex == rows.indexOf(row)) {
                            close()
                            onSelect(row.id)
                        }
                        dragging = false
                        true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        rows.forEach { it.pressed = false }
                        card.invalidate()
                        pressRow = -1
                        dragging = false
                        true
                    }

                    else -> false
                }
            }
        }

        fun close() {
            if (released) return
            released = true
            if (current === this) current = null
            host.removeOnAttachStateChangeListener(detach)
            runCatching { host.removeView(catcher) }
            runCatching { host.removeView(card) }
        }
    }

    /** The whole card on one canvas: rows, selection fill, ✓ and hairline border. */
    private class Card(
        context: Context,
        private val rows: List<Row>,
        private val palette: Palette,
        private val cardWidth: Int,
        private val cardHeight: Int,
        private val fullHeight: Int,
        private val scrollable: Boolean,
    ) : View(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val hairline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = palette.density
        }
        private val bounds = RectF()

        /** First-visible-row offset, in pixels. */
        var scrollOffset: Int = 0

        init {
            setWillNotDraw(false)
            background = GradientDrawable().apply {
                setColor(palette.cardFill)
                cornerRadius = CORNER_DP * palette.density
            }
            clipToOutline = true
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "右下角功能"
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(cardWidth, cardHeight)
        }

        /** Row index under a card-local y, or -1. Accounts for the internal scroll. */
        fun rowAt(y: Float): Int {
            if (y < 0 || y >= height) return -1
            val content = y + scrollOffset.toFloat()
            if (content < palette.pad / 2f) return -1
            val index = ((content - palette.pad / 2f) / palette.rowHeight).toInt()
            return index.takeIf { it in rows.indices } ?: -1
        }

        override fun onDraw(canvas: Canvas) {
            val radius = CORNER_DP * palette.density
            val pad = palette.pad.toFloat()
            val inset = radius * .7f
            canvas.save()
            // The card scrolls internally: rows move while the surface and border stay put.
            canvas.translate(0f, -scrollOffset.toFloat())
            rows.forEachIndexed { index, row ->
                val top = pad / 2 + index * palette.rowHeight
                val baseline = top + palette.rowHeight / 2f - (palette.rowPaint.ascent() + palette.rowPaint.descent()) / 2f
                if (row.checked || row.pressed) {
                    bounds.set(pad, top + palette.density, width - pad, top + palette.rowHeight - palette.density)
                    fill.color = if (row.checked) palette.selectedFill else palette.pressedFill
                    canvas.drawRoundRect(bounds, inset, inset, fill)
                }
                palette.rowPaint.color = when {
                    row.checked -> palette.focusedText
                    row.pressed -> palette.pressedText
                    else -> palette.text
                }
                canvas.drawText(row.label, pad + 12 * palette.density, baseline, palette.rowPaint)
                if (row.checked) {
                    palette.checkPaint.color = palette.accent
                    canvas.drawText(
                        CHECK,
                        width - pad - 12 * palette.density - palette.checkPaint.measureText(CHECK),
                        baseline,
                        palette.checkPaint,
                    )
                }
                if (index > 0) {
                    hairline.color = palette.separator
                    val line = pad / 2 + index * palette.rowHeight
                    canvas.drawLine(pad + 12 * palette.density, line, width - pad - 12 * palette.density, line, hairline)
                }
            }
            canvas.restore()
            hairline.color = palette.stroke
            bounds.set(palette.density / 2, palette.density / 2, width - palette.density / 2, height - palette.density / 2)
            canvas.drawRoundRect(bounds, radius, radius, hairline)
            if (scrollable) drawFade(canvas)
        }

        /** Soft edges hint that the list continues past the card. */
        private fun drawFade(canvas: Canvas) {
            val band = 12 * palette.density
            val fade = Paint(Paint.ANTI_ALIAS_FLAG)
            if (scrollOffset > 0) {
                fade.shader = android.graphics.LinearGradient(
                    0f, 0f, 0f, band, palette.cardFill, Color.TRANSPARENT, Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, 0f, width.toFloat(), band, fade)
            }
            val bottom = (height - band).coerceAtLeast(0f)
            if (scrollOffset + height < fullHeight) {
                fade.shader = android.graphics.LinearGradient(
                    0f, bottom, 0f, height.toFloat(), Color.TRANSPARENT, palette.cardFill, Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, bottom, width.toFloat(), height.toFloat(), fade)
            }
        }
    }

    /** Colours, metrics and text paints for the list. */
    private class Palette private constructor(
        val cardFill: Int,
        val pressedFill: Int,
        val selectedFill: Int,
        val stroke: Int,
        val separator: Int,
        val text: Int,
        val pressedText: Int,
        val focusedText: Int,
        val accent: Int,
        val cornerAction: String,
        val rowHeight: Int,
        val pad: Int,
        val density: Float,
        val rowPaint: TextPaint,
        val checkPaint: TextPaint,
    ) {
        companion object {
            private const val KEYBOARD_BACK = "keyboard_back_color"
            private const val KEY_BACK = "key_back_color"
            private const val KEY_TEXT = "key_text_color"
            private const val HILITED_KEY_BACK = "hilited_key_back_color"

            fun from(context: Context, density: Float): Palette {
                fun dp(value: Int) = (value * density).roundToInt()
                fun typeface() = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                val keyboardBack = color(KEYBOARD_BACK, Color.rgb(209, 211, 217))
                val keyBack = color(KEY_BACK, keyboardBack)
                val dark = ColorUtils.calculateLuminance(keyboardBack) < .3
                val keyText = color(KEY_TEXT, if (dark) Color.WHITE else Color.BLACK)
                val hilitedBack = color(HILITED_KEY_BACK, ColorUtils.blendARGB(keyBack, keyText, .18f))
                val cardFill = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(keyBack, keyboardBack, if (dark) .35f else .28f), 255)
                val pressedFill = ColorUtils.compositeColors(ColorUtils.setAlphaComponent(hilitedBack, 120), cardFill)
                val selectedFill = ColorUtils.compositeColors(ColorUtils.setAlphaComponent(hilitedBack, 190), cardFill)
                val text = readableOn(keyText, cardFill)
                return Palette(
                    cardFill = cardFill,
                    pressedFill = pressedFill,
                    selectedFill = selectedFill,
                    stroke = ColorUtils.setAlphaComponent(text, 52),
                    separator = ColorUtils.setAlphaComponent(text, 26),
                    text = text,
                    pressedText = readableOn(keyText, pressedFill),
                    focusedText = readableOn(keyText, selectedFill),
                    accent = readableOn(ColorUtils.blendARGB(keyText, if (dark) Color.WHITE else Color.BLACK, .18f), selectedFill),
                    cornerAction = SmartInputPrefs(context).cornerAction,
                    rowHeight = dp(ROW_DP),
                    pad = dp(PAD_DP),
                    density = density,
                    rowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = 15f * density
                        typeface = typeface()
                        color = text
                    },
                    checkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = 15f * density
                        typeface = typeface()
                    },
                )
            }

            private fun readableOn(preferred: Int, surface: Int): Int = when {
                ColorUtils.calculateContrast(preferred, surface) >= 4.5 -> preferred
                ColorUtils.calculateContrast(Color.WHITE, surface) >= 4.5 -> Color.WHITE
                else -> Color.BLACK
            }

            /** Theme lookup that never throws: an unresolvable key keeps the fallback. */
            private fun color(key: String, fallback: Int): Int {
                val scope = runCatching { ColorManager.currentScope() }.getOrNull()
                return runCatching { scope?.color(key) }.getOrNull()
                    ?: runCatching { ColorManager.getColor(key) }.getOrNull()
                    ?: fallback
            }
        }
    }
}
