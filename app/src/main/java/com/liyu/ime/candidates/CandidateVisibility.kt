// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.liyu.ime.smart.CandidateSourceClassifier
import com.osfans.trime.core.CandidateProto

/**
 * 「中英文混输」（`SmartInputPrefs.mixedInput`）的候选可见性判定。
 *
 * 开关打开（默认）时不做任何额外过滤，显示仍交给 [CandidatePolicy] 按当前输入状态
 * 自己判；关掉之后，纯 ASCII 且含字母的候选（[CandidateSourceClassifier.Source.ENGLISH]，
 * 例如 `work`、`Wi-Fi`、`AK47`、`C++`）一律不进显示列表。含汉字或其它非 ASCII 字符的行
 * （`中文abc`）不算纯英文，保持原样；纯数字与纯符号也没有字母，同样保留。
 *
 * 判定只作用于**显示**：调用方把它作为
 * [CandidateDeduplicator.collect] 的可选过滤器，被丢掉的行不会让后续行的
 * [IndexedCandidate.index]（仍是引擎下标 `start + 序号`）前移，分页游标也不变，
 * 所以点选与展开窗仍然按引擎下标提交。
 *
 * 唯一例外是**引擎当前高亮的那一行**：空格提交的就是它，把它藏起来会让「看到什么」
 * 和「空格上屏什么」对不上，所以 [filter] 允许调用方传入高亮下标并要求豁免。
 */
object CandidateVisibility {
    /**
     * 这条候选在当前混输设置下是否可见（不看高亮，纯文本判定）。
     *
     * @param mixedEnabled 中英文混输开关；为真时不过滤（保持改造前的显示行为）。
     */
    fun keep(candidate: CandidateProto, mixedEnabled: Boolean): Boolean =
        mixedEnabled || CandidateSourceClassifier.classify(candidate) != CandidateSourceClassifier.Source.ENGLISH

    /**
     * 传给 [CandidateDeduplicator.collect] 的过滤器（第二个参数是引擎下标）。
     *
     * 混输打开时返回 `null`：走原来的收集路径，不做任何额外判断。关闭时只丢纯英文行，
     * 但**豁免** [highlighted] 指定的那一行（引擎当前高亮、空格会提交的行）：否则会
     * 出现「候选条上看不见它、按空格却上屏了」。
     *
     * @param highlighted 引擎当前高亮的候选下标；`-1` 表示未知或没有高亮。
     */
    fun filter(mixedEnabled: Boolean, highlighted: Int = -1): ((CandidateProto, Int) -> Boolean)? =
        if (mixedEnabled) {
            null
        } else {
            { candidate, index -> index == highlighted || keep(candidate, mixedEnabled = false) }
        }
}
