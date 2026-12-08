// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.core

data class TypingToken(val editorSession: Long, val generation: Long, val sequence: Long)

data class ConfirmedInput(
    val raw: String,
    val caret: Int,
    val schema: String,
    val ascii: Boolean,
    val preedit: String? = null,
) {
    internal val canAppendPinyin: Boolean
        get() = schema == "wanxiang" && !ascii && caret == raw.length &&
            raw.all { it in 'a'..'z' || it == '\'' }

    internal val previewSpelling: String
        get() {
            val spelling = preedit?.removeSuffix("\u2038") ?: return raw
            // Preserve genuine syllable breaks without replacing any letter the user typed.
            return spelling.takeIf {
                it.replace(" ", "").replace('’', '\'').replace('ü', 'v') == raw
            } ?: raw
        }

    /** A selected native segment can still occupy part of raw. Never paint that part as pinyin. */
    internal fun isUnconverted(preedit: String?, selectionStart: Int): Boolean {
        if (!canAppendPinyin) return false
        if (raw.isEmpty()) return true
        if (selectionStart != 0 || preedit.isNullOrEmpty()) return false
        val spelling = preedit.removeSuffix("\u2038")
        // Native correction can change the current segment's spelling. Earlier
        // confirmed text is protected by selStart, including alphabetic words.
        return spelling.any { it in 'a'..'z' || it == 'ü' } &&
            spelling.all { it in 'a'..'z' || it in "ü '’" }
    }
}

/** Call under the same lock used to submit editor jobs. This state never sends a key. */
internal class TypingPreview {
    private data class Letter(val token: TypingToken, val value: Char)

    private val pending = ArrayDeque<Letter>()
    // A display generation can end while its native letter jobs are still pending.
    private val unconfirmed = HashSet<TypingToken>()
    private var editor = 0L
    private var generation = 0L
    private var sequence = 0L
    private var waiting: TypingToken? = null
    private var confirmed: ConfirmedInput? = null
    private var invalidUntilDrained = false

    val isCandidateRefreshing get() = unconfirmed.isNotEmpty()

    fun reset(session: Long) {
        editor = session
        unconfirmed.clear()
        advanceGeneration()
    }

    private fun advanceGeneration() {
        generation++
        waiting = null
        confirmed = null
        invalidUntilDrained = false
        pending.clear()
    }

    fun barrier(session: Long): TypingToken {
        if (session == editor) advanceGeneration() else reset(session)
        return token().also { waiting = it }
    }

    /** A letter behind a barrier can be tracked, but cannot be displayed before its baseline. */
    fun accept(session: Long, letter: Char): TypingToken? {
        if (session != editor || letter !in 'a'..'z' || invalidUntilDrained ||
            (waiting == null && confirmed?.canAppendPinyin != true)) return null
        return token().also {
            pending.addLast(Letter(it, letter))
            unconfirmed.add(it)
        }
    }

    /** Only the head of the current generation can supply a new display baseline. */
    fun confirm(token: TypingToken, input: ConfirmedInput?): Boolean {
        if (token.editorSession != editor) return false
        if (token.generation != generation) {
            unconfirmed.remove(token)
            return false
        }
        if (token == waiting) {
            waiting = null
        } else {
            if (pending.firstOrNull()?.token != token || waiting != null) return false
            pending.removeFirst()
            unconfirmed.remove(token)
        }
        if (pending.isEmpty()) invalidUntilDrained = false
        confirmed = input.takeUnless { invalidUntilDrained }
        return true
    }

    /** A cancelled LAZY job has no in-engine acknowledgement and can finish out of order. */
    fun abandon(token: TypingToken): Boolean {
        if (token.editorSession != editor) return false
        if (token.generation != generation) {
            unconfirmed.remove(token)
            return false
        }
        if (token == waiting) {
            waiting = null
        } else if (!pending.removeAll { it.token == token }) {
            return false
        }
        unconfirmed.remove(token)
        confirmed = null
        invalidUntilDrained = pending.isNotEmpty()
        return true
    }

    fun text(): String? {
        val base = confirmed?.takeIf { it.canAppendPinyin } ?: return null
        if (pending.isEmpty()) return null
        val spelling = base.previewSpelling
        return buildString(spelling.length + pending.size) {
            append(spelling)
            pending.forEach { append(it.value) }
        }
    }

    private fun token() = TypingToken(editor, generation, ++sequence)
}
