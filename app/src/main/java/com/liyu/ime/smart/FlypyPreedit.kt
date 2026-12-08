// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.osfans.trime.core.CompositionProto

/** A presentation choice only: native candidates, raw input and commit text are untouched. */
object FlypyPreedit {
    fun encoded(composition: CompositionProto, input: String, caret: Int): CompositionProto =
        if (composition.length <= 0) composition else composition.copy(
            length = input.length,
            cursorPos = caret.coerceIn(0, input.length),
            selStart = 0,
            selEnd = 0,
            preedit = input,
        )

    /** Convert a displayed UTF-8 caret to the two-key input; null means an unsafe/unknown display. */
    fun rawCaret(display: String, input: String, displayByteCaret: Int): Int? {
        if (input.any { it !in 'a'..'z' && it != '\'' && it != ' ' }) return null
        if (display == input) return displayByteCaret.coerceIn(0, input.length)
        val displayBytes = display.toByteArray(Charsets.UTF_8)
        val offset = displayBytes.copyOfRange(0, displayByteCaret.coerceIn(0, displayBytes.size))
            .toString(Charsets.UTF_8).length.coerceAtMost(display.length)
        if (offset == 0) return 0
        if (offset == display.length) return input.length
        val mapping = IntArray(display.length + 1)
        var shown = 0
        var raw = 0
        while (shown < display.length) {
            val start = shown
            val ch = display[shown]
            if (ch == ' ' || ch == '\'' || ch == '’') {
                while (raw < input.length && (input[raw] == '\'' || input[raw] == ' ')) raw++
                mapping[++shown] = raw
                continue
            }
            if (raw >= input.length || input[raw] !in 'a'..'z') return null
            if (ch in 'a'..'z' || ch == 'ü' || ch in 'ā'..'ǜ') {
                while (shown < display.length && (display[shown] in 'a'..'z' || display[shown] == 'ü' || display[shown] in 'ā'..'ǜ')) shown++
                val token = display.substring(start, shown)
                // The schema inserts a separator between syllables. A lone unfinished
                // initial consumes one key; a full syllable, including a/e/o, consumes two.
                val full = FlypyLayout.encodeSyllable(token) != null
                val available = input.drop(raw).takeWhile { it in 'a'..'z' }.length
                val consumed = if (full && available >= 2) 2 else token.length.coerceAtMost(available)
                if (consumed !in 1..2) return null
                for (position in start + 1 until shown) mapping[position] = raw + 1
                raw += consumed
                mapping[shown] = raw
            } else {
                // Confirmed Han characters each occupy one two-key syllable. Other
                // replacement text (for example an emoji phrase) has no safe local mapping.
                val point = display.codePointAt(shown)
                val han = point in 0x3400..0x9FFF || point in 0xF900..0xFAFF || point in 0x20000..0x323AF
                if (!han || raw + 2 > input.length) return null
                shown += Character.charCount(point)
                for (position in start + 1 until shown) mapping[position] = raw
                raw += 2
                mapping[shown] = raw
            }
        }
        while (raw < input.length && (input[raw] == '\'' || input[raw] == ' ')) raw++
        return mapping[offset].takeIf { raw == input.length }
    }
}
