// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.osfans.trime.core.CandidateProto
import com.liyu.ime.smart.CandidateSourceClassifier

/**
 * 「忘记」能力分族：决定长按菜单里到底该不该有删除项。
 *
 * 背景：`librime` 的 `Context::DeleteCandidate` 只把候选标记成选中、然后发
 * `delete_notifier`，**永远返回 true**，真正删不删由 `Memory::OnDeleteEntry`
 * 决定——它只在候选是 `Phrase` 且对该记忆组件可解时才动手（`gear/memory.cc:141`）。
 * 数字联想行（引擎侧 `SimpleCandidate`）与纠错/整句行（过滤器产出的本地候选）
 * 都走不到那一步，于是旧菜单「点了没反应」。所以菜单必须按族门控：
 * 只有**确实删得动**的行才给删除项。
 *
 * 判据只用宿主拿得到的信息（文本、注释、引擎下标、记忆 key），不依赖 JNI 暴露
 * `Candidate::type()`：
 *
 * | 族 | 判据 | 菜单 |
 * | --- | --- | --- |
 * | [Family.NumberMemory] | 数字联想行，带 [IndexedCandidate.forgetKey] | 忘记该号码 + 管理页 |
 * | [Family.WordAssociation] | 词联想行，带 `forgetKey` 且 [IndexedCandidate.forgetFamily] 指向本族 | 忘记该联想 |
 * | [Family.UserWord] | 引擎返回、来源不是纠错/整句/表情、且不是纯标点 | 忘记该词 |
 * | [Family.None] | 其余（符号行、纠错行、表情、标点、纯联想续写） | 不显示 |
 *
 * 这是「宁可不显示」的保守门控：判错的后果是用户少一个入口，而不是点了没反应。
 */
object CandidateForgetting {
    enum class Family {
        None,
        UserWord,
        NumberMemory,
        WordAssociation,
    }

    /**
     * @param engineIndexed 该行是否来自引擎（`index >= 0`）。宿主合成的行
     *   （符号、当前时间）没有引擎下标，也没有可删的存储。
     * @param forgetKey 联想行携带的存储 key；非空即为某一种「可按 key 删除」的族。
     * @param forgetFamily 该 key 属于哪一份存储：默认按数字记忆处理，词联想行显式声明。
     */
    fun familyOf(
        text: String,
        comment: String,
        engineIndexed: Boolean,
        forgetKey: String? = null,
        forgetFamily: Family = Family.NumberMemory,
    ): Family {
        if (forgetKey != null && forgetKey.isNotEmpty()) {
            return if (forgetFamily == Family.WordAssociation) Family.WordAssociation else Family.NumberMemory
        }
        if (!engineIndexed) return Family.None
        // 引擎行：用现有的来源分类器判定，它已经把纠错/整句/表情从词库里摘出来了。
        val source = CandidateSourceClassifier.classify(CandidateProto(text, comment, ""))
        return when (source) {
            CandidateSourceClassifier.Source.SENTENCE,
            CandidateSourceClassifier.Source.MISSING_LETTER,
            CandidateSourceClassifier.Source.CORRECTION,
            CandidateSourceClassifier.Source.EMOJI -> Family.None
            else -> if (isPunctuationOnly(text)) Family.None else Family.UserWord
        }
    }

    /**
     * 纯标点候选（`，`、`……`、`——`、`【】`）。
     *
     * 标点由 `punct_translator` 产出，不在任何用户词库里，删除没有落点。
     */
    fun isPunctuationOnly(text: String): Boolean {
        if (text.isEmpty()) return false
        var sawMark = false
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            index += Character.charCount(codePoint)
            when {
                Character.isLetterOrDigit(codePoint) -> return false
                codePoint == IDEOGRAPHIC_ZERO -> return false
                CJK_RANGES.any { range -> codePoint in range } -> return false
                Character.isWhitespace(codePoint) -> Unit
                isPunctuationCodePoint(codePoint) -> sawMark = true
                else -> return false
            }
        }
        return sawMark
    }

    private fun isPunctuationCodePoint(codePoint: Int): Boolean = when {
        codePoint == MIDDLE_DOT -> true
        codePoint in 0x0021..0x002F -> true
        codePoint in 0x003A..0x0040 -> true
        codePoint in 0x005B..0x0060 -> true
        codePoint in 0x007B..0x007E -> true
        codePoint in 0x2010..0x2027 -> true
        codePoint in 0x2030..0x205E -> true
        codePoint in 0x3001..0x303F -> true
        codePoint in 0xFE10..0xFE19 -> true
        codePoint in 0xFE30..0xFE6B -> true
        codePoint in 0xFF01..0xFF0F -> true
        codePoint in 0xFF1A..0xFF20 -> true
        codePoint in 0xFF3B..0xFF40 -> true
        codePoint in 0xFF5B..0xFF65 -> true
        else -> false
    }

    private val CJK_RANGES = listOf(
        0x3400..0x4DBF,
        0x4E00..0x9FFF,
        0xF900..0xFAFF,
        0x20000..0x2FA1F,
        0x30000..0x3134F,
    )

    private const val IDEOGRAPHIC_ZERO = 0x3007
    private const val MIDDLE_DOT = 0x00B7
}
