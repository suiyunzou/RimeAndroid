/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.candidates.unrolled

/**
 * 展开候选窗（[com.liyu.ime.candidates.unrolled.window.FlexboxUnrolledCandidateWindow]）的条目间距规则。
 *
 * 条目按自然宽度左对齐排列，相邻两枚之间只剩各自的左右内边距；主题把
 * `candidate_padding` 调小（缺省是 0）时条目会粘在一起。这里补的格间距把正文间距
 * 抬到与竖屏紧凑候选条同一档，展开窗与横条的观感才对得上。
 */
object UnrolledCandidateSpacing {
    /** 相邻候选正文之间的间距下限（dp）：竖屏紧凑候选条是 2 × 8 dp。 */
    const val MIN_ITEM_GAP_DP = 16

    /**
     * 在候选自身内边距之外还要补的格间距（dp）。
     *
     * @param candidatePaddingDp 主题 `candidate_padding`（dp），候选左右各占一份。
     * @return 补足到 [MIN_ITEM_GAP_DP] 所需的值；内边距已经够宽时为 0，不再叠加。
     */
    fun extraGapDp(candidatePaddingDp: Int): Int =
        (MIN_ITEM_GAP_DP - 2 * clampedPadding(candidatePaddingDp)).coerceAtLeast(0)

    /** 负值内边距不参与计算（主题解析异常时按 0 处理）。 */
    private fun clampedPadding(candidatePaddingDp: Int): Int =
        candidatePaddingDp.coerceAtLeast(0)
}
