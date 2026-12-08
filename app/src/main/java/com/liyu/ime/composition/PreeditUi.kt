/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.composition

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.text.buildSpannedString
import androidx.core.graphics.ColorUtils
import com.liyu.ime.R
import com.osfans.trime.core.CompositionProto
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.smart.CorrectionPresentation
import com.liyu.ime.smart.CorrectionStyle
import com.liyu.ime.smart.CorrectionStyleSpans
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.view
import splitties.dimensions.dp

open class PreeditUi(
    final override val ctx: Context,
    private val scope: ThemeScope,
    private val setupPreeditView: (TextView.() -> Unit)? = null,
    private val onMoveCursor: ((Int) -> Unit)? = null,
    private val fillAvailableWidth: Boolean = true,
) : Ui {
    private val theme: Theme
        get() = scope.theme

    // Read at use time so a scheme switch re-renders with the new colors.
    private val textColor: Int get() = scope.colors.textColor
    private val highlightTextColor: Int get() = scope.colors.hilitedTextColor

    // The caret is a translucent cell of the composition color: it reads as an insertion point
    // on light and dark schemes and never competes with the highlighted segment's own color.
    private val caretColor: Int
        get() = ColorUtils.setAlphaComponent(highlightTextColor, CARET_CELL_ALPHA)

    val preedit =
        view(::PreeditTextView) {
            setTextColor(textColor)
            textSize = theme.preedit.foreground.fontSize
            includeFontPadding = false
            if (theme.isIosStyle) {
                isSingleLine = true
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            typeface = theme.fonts.text
            setupPreeditView?.invoke(this)
            onMoveCursor = this@PreeditUi.onMoveCursor
        }

    private val tailSuggestion = TextView(ctx).apply {
        visibility = View.GONE
        includeFontPadding = false
        gravity = Gravity.CENTER
        textSize = 12f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = ctx.dp(160)
        setPadding(ctx.dp(7), 0, ctx.dp(7), 0)
        isFocusable = true
        refreshTailColors(this)
    }

    override val root =
        object : LinearLayout(ctx) {
            override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = false

            init {
                id = View.generateViewId()
                orientation = HORIZONTAL
                if (theme.isIosStyle && fillAvailableWidth) {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(preedit, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
                } else add(preedit, lParams())
                addView(tailSuggestion, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
            }
        }

    fun showTailSuggestion(text: String?, action: (() -> Unit)?) = tailSuggestion.run {
        if (text == null || action == null) {
            visibility = View.GONE
            setOnClickListener(null)
            this.text = ""
        } else {
            this.text = ctx.getString(R.string.tail_completion_suggestion, text)
            setOnClickListener { action() }
            visibility = View.VISIBLE
        }
    }

    private fun refreshTailColors(view: TextView) {
        view.setTextColor(highlightTextColor)
        view.background = GradientDrawable().apply {
            cornerRadius = ctx.dp(5).toFloat()
            setColor(ColorUtils.setAlphaComponent(highlightTextColor, 25))
        }
    }

    private fun CompositionProto.toSpannedString() = buildSpannedString {
        if (!preedit.isNullOrEmpty()) {
            append(preedit)
            setSpan(ForegroundColorSpan(highlightTextColor), selStart, selEnd, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
        }
    }

    /**
     * Marks the insertion point when the composition caret is inside the text.
     *
     * The marker is a zero-size-for-layout span: it changes no character, so the string content,
     * its length, the measured width, line height, copying and every existing offset assumption
     * stay exactly as they are. Positions without a marker (tail caret, leading caret, empty or
     * out-of-range values) return the original [Spanned] instance unchanged.
     */
    private fun Spanned.withCaretMarker(cursorPos: Int): CharSequence {
        val start = PreeditOffsets.caretPosToDisplayOffset(this, cursorPos)
        if (start < 0) return this
        val end = start + Character.charCount(Character.codePointAt(this, start))
        return SpannableString(this).apply {
            setSpan(PreeditCaretSpan(caretColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    var visible = false
        private set

    /** Re-applies the text color after a scheme switch. */
    fun refreshColors() {
        preedit.setTextColor(textColor)
        refreshTailColors(tailSuggestion)
    }

    private fun updateTextView(
        str: CharSequence,
        visible: Boolean,
    ) = preedit.run {
        text = str
        visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun updateTypingPreview(text: String) {
        preedit.followTypingEnd = true
        // Projected letters have no native byte offset until the queue acknowledges them.
        preedit.setCursorInteractionEnabled(false)
        visible = true
        preedit.displayOffsetToByteCaret = null
        updateTextView(text, true)
        // Follow the accepted input at the tail instead of clipping the newest letters.
        if (!preedit.compactPinyinLine) preedit.bringPointIntoView(text.length)
    }

    fun update(composition: CompositionProto, correction: CorrectionPresentation.Hint? = null) {
        preedit.followTypingEnd = false
        preedit.setCursorInteractionEnabled(true)
        preedit.displayOffsetToByteCaret = null
        val plan = correction?.takeIf { CorrectionStyle.matchesPreedit(it.original, composition.preedit.orEmpty()) }
            ?.let { CorrectionStyle.plan(it.original, it.corrected, CorrectionStyleSpans.selected(ctx)) }
        if (plan != null && composition.length > 0) {
            visible = true
            preedit.displayOffsetToByteCaret = { offset -> plan.byteOffset(offset, correction!!.original) }
            updateTextView(CorrectionStyleSpans.render(plan), true)
            return
        }
        val string = composition.toSpannedString()
        val hasPreedit = composition.length > 0
        visible = hasPreedit
        if (!visible) {
            updateTextView("", false)
            return
        }
        // A tail caret keeps the previous output byte for byte; only a caret inside the text
        // adds the marker, and the text itself is never rebuilt or re-measured.
        updateTextView(string.withCaretMarker(composition.cursorPos), true)
    }
}

/** Alpha of the caret cell behind the insertion point: strong enough to read at a glance. */
private const val CARET_CELL_ALPHA = 0x80

/**
 * `‸` U+2038, the glyph librime inserts at the caret when the `soft_cursor` option is on
 * (`Context::GetSoftCursor`). The keyboard turns that option on by default, so a preedit usually
 * carries this glyph exactly at `cursorPos`.
 */
private const val SOFT_CURSOR_CODE_POINT = 0x2038

/**
 * The single conversion point for the three offset units a preedit crosses.
 *
 * - librime reports and accepts its own caret (`get_caret_pos` / `set_caret_pos`, and therefore
 *   `PinyinComposingScrubber` and its callers) as a UTF-8 **byte** offset.
 * - [CompositionProto.cursorPos], `length`, `selStart` and `selEnd` reach Kotlin as UTF-8
 *   **code point** counts: the native bridge already ran `utf8::unchecked::distance` on the byte
 *   offsets (`app/src/main/jni/librime_jni/helper-types.h:92-95`). That is also why `selStart` /
 *   `selEnd` can be used directly as span indices.
 * - Kotlin `CharSequence` indices are **UTF-16** code units. Code points and UTF-16 units only
 *   agree while the text stays in the BMP, so neither direction is assumed implicitly.
 */
internal object PreeditOffsets {
    /** UTF-16 display offset -> UTF-8 byte caret, the unit `setRimeCaretPos` expects. */
    fun displayOffsetToByteOffset(
        text: CharSequence,
        displayOffset: Int,
    ): Int {
        val offset = displayOffset.coerceIn(0, text.length)
        return text.substring(0, offset).toByteArray(Charsets.UTF_8).size
    }

    /** UTF-8 byte caret -> UTF-16 display offset. A byte inside a code point snaps to its start. */
    fun byteOffsetToDisplayOffset(
        text: CharSequence,
        byteOffset: Int,
    ): Int {
        val limit = byteOffset.coerceAtLeast(0)
        var offset = 0
        var bytes = 0
        while (offset < text.length) {
            val next = offset + Character.charCount(Character.codePointAt(text, offset))
            // Same encoder as displayOffsetToByteOffset, so both directions stay consistent.
            val width = text.subSequence(offset, next).toString().toByteArray(Charsets.UTF_8).size
            if (bytes + width > limit) break
            bytes += width
            offset = next
        }
        return offset
    }

    /**
     * [CompositionProto.cursorPos] (UTF-8 code points) -> UTF-16 display offset for the caret
     * marker.
     *
     * Returns -1 when this composition has no marker to draw: a leading caret (`0`, which librime
     * also uses as its untouched default), a caret at the tail, a negative value or one beyond the
     * text all keep the plain output. Callers must check the result before indexing.
     *
     * The tail is measured on the displayed text, not on the raw offset: with the `soft_cursor`
     * option on, librime inserts its own `‸` at the caret, so a caret right before an `‸` that ends
     * the text *is* the tail and must stay exactly as it renders today.
     */
    fun caretPosToDisplayOffset(
        text: CharSequence,
        caretPos: Int,
    ): Int {
        // A visible caret needs a character on both sides, so the shortest text is two units.
        if (caretPos <= 0 || text.length < 2) return -1
        // Compare in code points: caretPos is not a UTF-16 index when the preedit has astral chars.
        if (caretPos >= Character.codePointCount(text, 0, text.length)) return -1
        val start = Character.offsetByCodePoints(text, 0, caretPos).coerceIn(1, text.length - 1)
        if (start + 1 == text.length && Character.codePointAt(text, start) == SOFT_CURSOR_CODE_POINT) {
            return -1
        }
        return start
    }
}

/** Paints the insertion point as a background cell: no glyph, metric or length change. */
private class PreeditCaretSpan(
    private val color: Int,
) : CharacterStyle() {
    override fun updateDrawState(tp: TextPaint) {
        tp.bgColor = color
    }
}
