// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.core

import com.osfans.trime.core.CompositionProto

/**
 * The reference keyboard separates Pinyin syllables with an apostrophe (`'`) instead of a
 * space: `gu'an` rather than `gu an`. Rime still spells with the space, so the separator is
 * rewritten where a composition enters the framework, at
 * [RimeMessage.CompositionMessage] construction.
 *
 * Only a *single* space between two ASCII letters is rewritten. Spaces elsewhere — the
 * `‸` soft-cursor tip, ASCII-mode typing, English words — stay untouched.
 */
object PinyinSeparator {
    const val APOSTROPHE: Char = '\''

    /** Rewrites syllable spaces to apostrophes in [text]. */
    fun apply(text: String): String {
        if (text.length < 3 || ' ' !in text) return text
        val out = StringBuilder(text.length)
        var changed = false
        for (index in text.indices) {
            val char = text[index]
            val replaceable = char == ' ' &&
                index > 0 && index < text.lastIndex &&
                text[index - 1] in 'a'..'z' &&
                text[index + 1] in 'a'..'z' &&
                (index < 2 || text[index - 2] != ' ')
            if (replaceable) {
                out.append(APOSTROPHE)
                changed = true
            } else {
                out.append(char)
            }
        }
        return if (changed) out.toString() else text
    }

    /** Applies [apply] to the preedit and the commit preview of a composition. */
    fun applyTo(composition: CompositionProto): CompositionProto {
        val preedit = composition.preedit
        val preview = composition.commitTextPreview
        val newPreedit = preedit?.let(::apply)
        val newPreview = preview?.let(::apply)
        if (newPreedit == preedit && newPreview == preview) return composition
        return composition.copy(preedit = newPreedit, commitTextPreview = newPreview)
    }
}
