// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.osfans.trime.core.ContextProto
import java.text.Normalizer

sealed interface T9InputEdit {
    data class Append(val digit: Char) : T9InputEdit
    data class Lock(val choice: T9PinyinEngine.Choice) : T9InputEdit
    /** 单音节改拼：只换第 [index] 个已确定音节的拼法，长度与位置都不变。 */
    data class Retarget(val index: Int, val spelling: String) : T9InputEdit
    /** 撤回最近一次改拼（退格先吃改拼）。 */
    data object UndoRetarget : T9InputEdit
    data object Unlock : T9InputEdit
    data object Backspace : T9InputEdit
    data object Refresh : T9InputEdit
}

data class T9EditResult(
    val choices: List<T9PinyinEngine.Choice>,
    val lockedLabel: String,
    val input: String,
    val accepted: Boolean = true,
    val preedit: String = "",
    /** 已确定的音节（左栏改拼用）；线程上只在编辑器队列里读，界面只拿这份快照。 */
    val syllables: List<T9Syllable> = emptyList(),
)

/** Never infer selected Han text from the raw spelling: it remains owned by librime. */
object T9ConfirmedPrefix {
    fun length(context: ContextProto): Int {
        val raw = context.input
        val display = context.composition.preedit.orEmpty().replace("‸", "")
        if (raw.isEmpty() || display.isEmpty()) return 0
        fun normalize(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace("u\u0308", "v").filter { it in 'a'..'z' }
        fun spellingChar(char: Char): Boolean = char in 'a'..'z' || char in 'A'..'Z' ||
            char in "āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüńňǹḿ'’ " || Character.getType(char) == Character.NON_SPACING_MARK.toInt()
        if (display.all(::spellingChar)) return 0
        val suffix = normalize(display.takeLastWhile(::spellingChar))
        val letters = raw.filter { it in 'a'..'z' }
        // Unknown projections are protected in full. Appending remains possible; no selected
        // character is silently replaced by a guessed spelling.
        if (suffix.isEmpty() || !letters.endsWith(suffix)) return raw.length
        var remaining = suffix.length
        var index = raw.length
        while (index > 0 && remaining > 0) if (raw[--index] in 'a'..'z') remaining--
        return index
    }
}
