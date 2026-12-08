// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.osfans.trime.core.ContextProto

/** Owned by the IME's serial editor queue, never by asynchronous candidate callbacks. */
class T9InputState {
    private data class Locked(var digits: String, var current: String)

    /** 一次改拼的撤回凭据：改已确定音节只换回拼法，改剩余数字则要把那几节放回去。 */
    private sealed interface Undo {
        data class Spelling(val index: Int, val previous: String) : Undo
        data class Segments(val lockedBefore: Int, val digits: String) : Undo
    }

    private val locked = mutableListOf<Locked>()
    private val undos = ArrayDeque<Undo>()
    var pending: String = ""
        private set
    private var submitted = ""
    private var protectedPrefix = ""
    val lockedLabel: String get() = locked.joinToString("'") { it.current }
    val choices: List<T9PinyinEngine.Choice> get() = T9PinyinEngine.leadingChoices(pending)

    /**
     * 送进 Rime 的拼音串。
     *
     * 没选定的部分保持裸字母（不插分隔符），引擎才能自己试出别的切分；只有已经确定的
     * 音节之间才用 `'` 隔开。
     */
    val spelling: String
        get() {
            val settled = locked.joinToString("'") { it.current }
            val undecided = T9PinyinEngine.spell(pending)
            return protectedPrefix + listOf(settled, undecided).filter { it.isNotEmpty() }.joinToString("'")
        }

    /**
     * 整串的音节切分：已确定的在前，剩余数字按同一套算法切。
     *
     * 改拼要能定位到「还没显式确定、但界面上就是一个音节」的那一段，所以这里返回全量。
     */
    fun syllables(): List<T9Syllable> =
        locked.map { T9Syllable(it.digits, it.current) } +
            T9PinyinEngine.segment(pending).map { T9Syllable(it.digits, it.spelling) }

    /**
     * 把第 [index] 个音节改成同一数字串下的另一种拼法。
     *
     * 同一数字码 ⇒ 字母个数相同，所以改拼不改变输入长度，只换这一个音节。目标是剩余数字里
     * 的一段时，它前面的音节按默认拼法定下来，剩下的数字继续留在未确定区。
     */
    fun retarget(index: Int, spelling: String): Boolean {
        if (index < locked.size) {
            val entry = locked[index]
            if (!allowed(entry.digits, spelling, entry.current)) return false
            undos.addLast(Undo.Spelling(index, entry.current))
            entry.current = spelling
            return true
        }
        val segments = T9PinyinEngine.segment(pending)
        val target = segments.getOrNull(index - locked.size) ?: return false
        if (!allowed(target.digits, spelling, target.spelling)) return false
        val before = segments.take(index - locked.size)
        undos.addLast(Undo.Segments(locked.size, (before + target).joinToString("") { it.digits }))
        before.forEach { locked.add(Locked(it.digits, it.spelling)) }
        locked.add(Locked(target.digits, spelling))
        pending = pending.drop(before.sumOf { it.digits.length } + target.digits.length)
        return true
    }

    private fun allowed(digits: String, spelling: String, current: String): Boolean =
        spelling != current && spelling in T9PinyinEngine.candidates(digits)

    /**
     * 退格专用：先撤回最近一次改拼，返回 true 表示吃掉了这一拍、不该再删字母。
     *
     * 撤回只动这一次改拼碰到的那几节，之后又敲进来的数字原样留在未确定区。
     */
    fun undoRetarget(): Boolean {
        val undo = undos.removeLastOrNull() ?: return false
        when (undo) {
            is Undo.Spelling -> {
                val entry = locked.getOrNull(undo.index) ?: return false
                entry.current = undo.previous
            }
            is Undo.Segments -> {
                if (locked.size <= undo.lockedBefore) return false
                locked.subList(undo.lockedBefore, locked.size).clear()
                pending = undo.digits + pending
            }
        }
        return true
    }

    /** 这一节可选的拼法（同数字码，长度必然相同）；不改动状态。 */
    fun alternatives(index: Int): List<String> {
        val entry = syllables().getOrNull(index) ?: return emptyList()
        return T9PinyinEngine.candidates(entry.digits).filter { it != entry.spelling }
    }

    fun synchronize(context: ContextProto) {
        val prefixSize = T9ConfirmedPrefix.length(context)
        val prefix = context.input.take(prefixSize)
        if (prefix.isNotEmpty() && (context.input != submitted || prefix != protectedPrefix)) {
            clear()
            protectedPrefix = prefix
            pending = context.input.drop(prefixSize).filter { it in 'a'..'z' }.let(T9PinyinEngine::encode)
            submitted = context.input
        } else if (prefix.isEmpty()) {
            if (protectedPrefix.isNotEmpty()) clear()
            synchronize(context.input)
        }
    }

    /** A candidate tap may commit all or part of the input outside this window. */
    fun synchronize(raw: String) {
        if (raw == submitted) return
        clear()
        if (raw.isNotEmpty()) {
            // Preserve the engine's remaining spelling verbatim after partial candidate selection.
            val letters = raw.filter { it.lowercaseChar() in 'a'..'z' }.lowercase()
            if (letters.isNotEmpty()) locked.add(Locked(T9PinyinEngine.encode(letters), letters))
        }
        submitted = raw
    }

    fun markSubmitted(raw: String) { submitted = raw }

    fun append(digit: Char): Boolean {
        if (digit !in '2'..'9' || pending.length + protectedPrefix.length + locked.sumOf { it.digits.length } >= 48) return false
        pending += digit
        return true
    }

    fun lock(choice: T9PinyinEngine.Choice): Boolean {
        if (choice !in choices) return false
        locked.add(Locked(pending.take(choice.consumed), choice.spelling))
        pending = pending.drop(choice.consumed)
        return true
    }

    fun unlock(): Boolean {
        val last = locked.removeLastOrNull() ?: return false
        pending = last.digits + pending
        return true
    }

    fun backspace(): Boolean {
        if (pending.isEmpty() && !unlock()) return false
        pending = pending.dropLast(1)
        return true
    }

    fun clear() {
        pending = ""
        locked.clear()
        undos.clear()
        submitted = ""
        protectedPrefix = ""
    }
}

/** 已确定的一个音节：数字码与当前拼法。 */
data class T9Syllable(val digits: String, val spelling: String)

/**
 * 把拼音行上的字母位置换算成音节的序号。
 *
 * 拖动改拼时，手指落在第 k 个拼音字母上，就要知道这是第几个音节。纯函数，便于单测。
 */
object T9SyllableLocator {
    /** 拼音行第 [letter] 个字母落在第几个音节；越界或没有音节返回 -1。 */
    fun syllableAtLetter(syllables: List<T9Syllable>, letter: Int): Int {
        if (letter < 0) return -1
        var consumed = 0
        syllables.forEachIndexed { index, syllable ->
            consumed += T9PinyinEngine.letterCount(syllable.spelling)
            if (letter < consumed) return index
        }
        return if (syllables.isEmpty()) -1 else syllables.lastIndex
    }

    /**
     * 拼音行总字母数里，前面的 [settled] 个属于已确定部分时，坐标 [letter] 该落在哪一节。
     *
     * [letters] 是整行数出来的字母数，音节只覆盖它末尾的一段；多出来的就是已经上屏前的
     * 长拼音前缀。
     */
    fun syllableAtLineLetter(syllables: List<T9Syllable>, letter: Int, lineLetters: Int): Int {
        if (letter < 0 || syllables.isEmpty()) return -1
        val covers = syllables.sumOf { T9PinyinEngine.letterCount(it.spelling) }
        return syllableAtLetter(syllables, letter - (lineLetters - covers))
    }

    /**
     * 手指停在拼音行横向的 [fraction]（0=最左，1=最右）时选中哪一节。
     *
     * 按住空格左右拖时手指不在拼音行上，只能按整行比例换算；左端是第一节、右端是最后一节。
     */
    fun syllableAtFraction(syllables: List<T9Syllable>, fraction: Float): Int {
        if (syllables.isEmpty()) return -1
        val total = syllables.sumOf { T9PinyinEngine.letterCount(it.spelling) }
        if (total <= 0) return syllables.lastIndex
        val letter = (fraction.coerceIn(0f, 0.9999f) * total).toInt()
        return syllableAtLetter(syllables, letter)
    }
}
