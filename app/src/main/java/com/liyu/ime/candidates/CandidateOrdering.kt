// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

/**
 * 候选栏的受控重排。
 *
 * 与 [CandidatePresentation] 的「只分类不排序」相反，这里唯一允许的变动是
 * 表情候选的下限：一屏里文字类候选足够多时，表情不得占据最前面几位。
 * 其余场景一律原样返回，索引、去重、分页都不受影响。
 */
object CandidateOrdering {
    /** 文字类候选达到这个数量时，表情候选至少排在它后面。 */
    const val MIN_TEXT_BEFORE_EMOJI = 3

    /**
     * 把占据前 [minTextBeforeEmoji] 位的纯表情项，与之后第一个文字项交换。
     *
     * 只做必要的最小交换，其余相对顺序保持不变；文字类候选不足
     * [minTextBeforeEmoji] 个时返回原列表。本地合成候选（`index = -1`）按其
     * 文本参与文字计数，符号 / 时间候选天然算文字类。
     */
    fun applyEmojiFloor(
        items: List<IndexedCandidate>,
        minTextBeforeEmoji: Int = MIN_TEXT_BEFORE_EMOJI,
    ): List<IndexedCandidate> {
        if (minTextBeforeEmoji <= 0 || items.size <= minTextBeforeEmoji) return items
        val textCount = items.count { !isEmoji(it) }
        if (textCount < minTextBeforeEmoji) return items
        val result = items.toMutableList()
        var donor = minTextBeforeEmoji
        for (position in 0 until minTextBeforeEmoji) {
            if (!isEmoji(result[position])) continue
            while (donor < result.size && isEmoji(result[donor])) donor++
            if (donor >= result.size) break
            val emoji = result[position]
            result[position] = result[donor]
            result[donor] = emoji
            donor++
        }
        return result
    }

    private fun isEmoji(item: IndexedCandidate): Boolean =
        CandidatePresentation.isEmojiOnly(item.candidate.text)
}
