// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * The punctuation text that a keycap corner shows.
 *
 * The corner cell is only 9-10dp wide, so a mark is shown exactly as the key commits it, with
 * one display-only fold:
 * - a two-character pair such as "“”" or "()" collapses to its opening half, so the small cell
 *   never shows only a closing half.
 *
 * A *single* mark is never rewritten. Each half of a pair now has its own key (`(` and `)` on
 * g/h, `"` and `'` on k/l), so folding a lone `)` into `(` would print the same glyph on two
 * different keys and make the caps lie about what they commit.
 *
 * There is deliberately no Chinese/ASCII rewriting here: a keycap that shows "." commits ".",
 * in every input mode. Full-width marks come from the symbol panel or the long-press variants.
 *
 * [display] is pure: no Android or Canvas state is touched.
 */
internal object KeycapPunctuation {
    /**
     * Closing half -> opening half, in every language: the cell shows the direction the
     * pair opens. ASCII quotes are their own opening half.
     */
    private val openingOf = mapOf(
        '”' to '“', '’' to '‘', '》' to '《', '〉' to '〈', '」' to '「', '』' to '『',
        '】' to '【', '〕' to '〔', '）' to '（', '］' to '［', '｝' to '｛',
        ')' to '(', ']' to '[', '}' to '{', '>' to '<',
        '"' to '"', '\'' to '\'',
    )

    private val closingOf = openingOf.entries.associate { (closing, opening) -> opening to closing }

    /** Marks that [KeyBindingHint] draws with its pen; every other mark uses the key font. */
    private const val handDrawn = "!?:;.,-+_/()\"'"

    /** What the keycap shows for [text]: the committed text, pairs folded to their opening half. */
    fun display(text: String): String {
        if (text.isEmpty()) return text
        // A single mark is its own keycap now: show the glyph it commits.
        if (text.length == 1) return text
        return pairedOpeningHalf(text) ?: text
    }

    /** True when the pen can draw this mark; non-ASCII marks must use the font glyph. */
    fun isHandDrawnMark(mark: Char): Boolean = mark in handDrawn

    /** A single non-ASCII mark: the key font owns it and the pen shapes never apply. */
    fun isFullwidthMark(text: String): Boolean = text.singleOrNull()?.let { it.code > 0x7E } == true

    private fun openingHalf(mark: Char): Char = openingOf[mark] ?: mark

    /** "“”" -> "“", "<>" -> "<"; anything that is not exactly one pair stays as it is. */
    private fun pairedOpeningHalf(text: String): String? {
        if (text.length != 2) return null
        // Two opening marks ("““") or a reversed pair ("」「") is not a pair.
        val paired = when {
            text[0] == text[1] && text[0] in "\"'" -> true
            else -> closingOf[openingHalf(text[0])] == text[1]
        }
        if (!paired) return null
        return openingHalf(text[0]).toString()
    }
}
