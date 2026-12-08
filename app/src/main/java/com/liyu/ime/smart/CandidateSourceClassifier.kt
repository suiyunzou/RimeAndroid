// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.ime.candidates.CandidatePresentation
import com.osfans.trime.core.CandidateProto

/**
 * 候选词来源分类器（用于候选栏角标透视与黑匣子数据集标注）。
 *
 * 在不破坏 JNI `CandidateProto(text, comment, label)` ABI 的前提下，
 * 通过候选 `comment` 携带的协议头、纠错前后拼写长度与编辑距离、文本字符特征，
 * 还原每个候选在引擎管线中的真实产出来源。
 */
object CandidateSourceClassifier {
    enum class Source(val tag: String, val badge: String) {
        /** `\u2063local:sentence|...` 整句提升 */
        SENTENCE("sentence", "整句"),

        /** `\u2063local:correction|...` 且 corrected 长度 > original 长度：漏字母插回修复 */
        MISSING_LETTER("missing_letter", "补字母"),

        /** `\u2063local:correction|...` 短串或局部邻键/换位/读音修复 */
        CORRECTION("correction", "纠错"),

        /** 携带声调拼写注释且无音节切分空格（来自 exact_main / 词典精确词条） */
        EXACT("exact", "精确"),

        /** 携带多音节拼写注释且与原输入存在模糊音差异（如 z/zh, c/ch, s/sh, n/ng） */
        FUZZY("fuzzy", "模糊"),

        /** 携带多音节空格拼写注释的脚本组合整句或前缀词（来自 pinyin_main / compatibility） */
        PINYIN("pinyin", "拼组"),

        /** 纯 Emoji 候选（来自 simplifier@emoji 或 emoji_pinyin） */
        EMOJI("emoji", "表情"),

        /** 纯英文/ASCII 候选（来自 english / learned_english / mixed_caps） */
        ENGLISH("english", "英文"),

        /** 无注释常规词库/用户词典或部分跨度前缀候选 */
        DICT("dict", "词库"),
    }

    fun classify(candidate: CandidateProto, rawInput: String = ""): Source {
        val hint = CorrectionPresentation.parse(candidate.comment)
        if (hint != null) {
            if (hint.sentence) return Source.SENTENCE
            val origLen = hint.original.count { it in 'a'..'z' }
            val corrLen = CorrectionPresentation.foldPinyin(hint.corrected).count { it in 'a'..'z' }
            return if (corrLen > origLen) Source.MISSING_LETTER else Source.CORRECTION
        }
        if (CandidatePresentation.isEmojiOnly(candidate.text)) {
            return Source.EMOJI
        }
        if (candidate.text.isNotEmpty() && candidate.text.all { it.code in 0x20..0x7E } &&
            candidate.text.any { it in 'a'..'z' || it in 'A'..'Z' }
        ) {
            return Source.ENGLISH
        }
        val rawComment = candidate.comment.trim()
        if (rawComment.isNotEmpty() && !rawComment.startsWith(CorrectionPresentation.PREFIX)) {
            val folded = CorrectionPresentation.foldPinyin(rawComment)
            val lettersOnly = folded.filter { it in 'a'..'z' }
            val cleanInput = rawInput.filter { it in 'a'..'z' || it in 'A'..'Z' }.lowercase()
            if (lettersOnly.isNotEmpty()) {
                if (cleanInput.isNotEmpty() && lettersOnly != cleanInput && !cleanInput.startsWith(lettersOnly)) {
                    return Source.FUZZY
                }
                return if (' ' in rawComment) Source.PINYIN else Source.EXACT
            }
        }
        return Source.DICT
    }

    /** 写入 JSONL 数据集的标准短标签（如 `missing_letter`, `correction`, `fuzzy`, `exact`）。 */
    fun tagOf(candidate: CandidateProto, rawInput: String = ""): String =
        classify(candidate, rawInput).tag

    /** 候选栏角标显示用的 2~3 字中文短标签（如 `补字母`, `纠错`, `模糊`, `精确`）。 */
    fun badgeOf(candidate: CandidateProto, rawInput: String = ""): String =
        classify(candidate, rawInput).badge
}
