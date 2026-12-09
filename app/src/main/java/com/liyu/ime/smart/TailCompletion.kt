// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.io.Reader

/** Plans bounded suffix-only queries. The caller's normal candidate stream is never changed. */
object TailCompletion {
    const val SCHEMA = "rime_ice"
    const val PAUSE_MS = 55L
    private const val MAX_TRIALS = 2
    private const val MIN_FREQUENCY = 1_500
    private const val ONE_LETTER_MIN_FREQUENCY = 10_000
    private val inputPattern = Regex("[a-z]{4,24}")
    // Syllables in the preedit are separated by an apostrophe (a space is also accepted
    // so older schemas that still use the space delimiter keep working).
    private val preeditPattern = Regex("[a-z' ]+")
    private val separators = Regex("[' ]")
    // 音节表与可达性判定和 `EnglishWordCandidates` 共用一份（见 `PinyinSyllables`）。
    private val syllables: Set<String> = PinyinSyllables.SYLLABLES
    private val extensions = buildMap<String, List<String>> {
        for (syllable in syllables) {
            for (missing in 1..3) {
                val size = syllable.length - missing
                if (size >= 1 && (missing <= 2 || size == 1)) {
                    val tail = syllable.take(size)
                    put(tail, get(tail).orEmpty() + syllable)
                }
            }
        }
    }

    data class Trial(val spelling: String, val syllable: String)
    data class Suggestion(val text: String, val input: String, val spelling: String)

    fun isInputEligible(input: String, preedit: String?, caret: Int): Boolean {
        if (caret != input.length || !inputPattern.matches(input)) return false
        // librime's soft_cursor option decorates the preedit, not the raw spelling.
        val spelling = preedit?.removeSuffix("\u2038") ?: return false
        return preeditPattern.matches(spelling) && spelling.replace(separators, "") == input
    }

    // The bundled public glide table supplies only a prior for which spellings to query.
    // Actual output and its reading come from the active Rime schema.
    @JvmStatic
    fun readPrior(reader: Reader): Map<String, Int> = reader.buffered().useLines { lines ->
        buildMap {
            for (line in lines) {
                val fields = line.split('\t', limit = 3)
                val score = fields.getOrNull(2)?.toIntOrNull() ?: continue
                if (score < MIN_FREQUENCY || fields[0].length < 2) continue
                put(fields[1], maxOf(get(fields[1]) ?: 0, score))
            }
        }
    }

    fun trials(input: String, prior: Map<String, Int>): List<Trial> {
        // A complete single syllable is not a useful signal for a missing tail.
        if (!inputPattern.matches(input) || input in syllables) return emptyList()
        val reachable = BooleanArray(input.length + 1)
        reachable[0] = true
        for (start in input.indices) {
            if (!reachable[start]) continue
            for (end in (start + 1)..minOf(input.length, start + 6)) {
                if (input.substring(start, end) in syllables) reachable[end] = true
            }
        }
        return ((input.length - 5).coerceAtLeast(2)..input.length - 1)
            .filter { reachable[it] }
            .flatMap { start ->
                val threshold = if (start == input.lastIndex) ONE_LETTER_MIN_FREQUENCY else MIN_FREQUENCY
                val head = input.take(start)
                extensions[input.substring(start)].orEmpty().mapNotNull { syllable ->
                    val spelling = head + syllable
                    if ((prior[spelling] ?: 0) >= threshold) Trial(spelling, syllable) else null
                }
            }
            .sortedWith(
                compareByDescending<Trial> { prior[it.spelling] ?: 0 }
                    .thenBy { it.spelling.length }
                    .thenByDescending { it.syllable.length }
                    .thenBy { it.spelling },
            )
            .distinctBy { it.spelling }
            .take(MAX_TRIALS)
    }

    @JvmStatic
    fun find(
        input: String,
        preedit: String?,
        caret: Int,
        prior: Map<String, Int>,
        primary: Array<String>,
        traditional: Boolean,
    ): Suggestion? {
        if (!isInputEligible(input, preedit, caret)) return null
        if (primary.any { it.equals(input, ignoreCase = true) }) return null
        val trials = trials(input, prior)
        if (trials.isEmpty()) return null
        return TailCompletionNative.withQuietSession {
            for (trial in trials) {
                val text = TailCompletionNative.query(trial.spelling, trial.syllable, traditional) ?: continue
                if (text in primary) continue
                if (text.length >= 2 && text.all { it in '\u3400'..'\u9fff' }) {
                    return@withQuietSession Suggestion(text, input, trial.spelling)
                }
            }
            null
        }
    }
}
