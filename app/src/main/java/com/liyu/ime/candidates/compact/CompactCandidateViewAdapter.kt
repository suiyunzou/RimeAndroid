// SPDX-FileCopyrightText: 2015 - 2025 Rime community
// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates.compact

import android.content.Context
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.chad.library.adapter4.BaseQuickAdapter
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.candidates.CandidateItemUi
import com.liyu.ime.candidates.CandidateLayering
import com.liyu.ime.candidates.CandidatePresentation
import com.liyu.ime.candidates.CandidateViewHolder
import com.liyu.ime.candidates.IndexedCandidate
import com.liyu.ime.keyboard.LandscapeShapeState
import splitties.dimensions.dp

class CompactCandidateViewAdapter(val scope: ThemeScope) : BaseQuickAdapter<IndexedCandidate, CandidateViewHolder>() {
    // Hash-based stable IDs collided for repeated dictionary entries.
    var total: Int = -1
        private set
    var highlightedIdx: Int = -1
        private set

    /**
     * Whether the correction/sentence group may use the accent color.
     *
     * The adapter is the only place that sees the whole response, so it decides
     * once per update: the accent is enabled only when the emphasis rows form a
     * single contiguous run. The input is the exact list that will be displayed,
     * so the decision follows the emoji floor applied by
     * [com.liyu.ime.candidates.CandidateOrdering] and the local symbol rows.
     */
    private var allowAccent: Boolean = false

    fun updateCandidates(data: List<IndexedCandidate>, total: Int, highlightedIndex: Int) {
        this.total = total
        highlightedIdx = highlightedIndex
        allowAccent = CandidatePresentation.accentRunIsContiguous(
            data.map { CandidatePresentation.classify(it.candidate) },
        )
        submitList(data, null)
    }

    override fun onCreateViewHolder(context: Context, parent: ViewGroup, viewType: Int): CandidateViewHolder =
        CandidateViewHolder(CandidateItemUi(context, scope, compact = true)).also {
            it.ui.root.minimumWidth = context.dp(40)
            it.ui.root.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

    override fun onBindViewHolder(holder: CandidateViewHolder, position: Int, item: IndexedCandidate?) {
        item ?: return
        // Local rows use index -1, which must never inherit the "no highlight" -1.
        val highlighted = item.index >= 0 && item.index == highlightedIdx
        val pillRow = LandscapeShapeState.landscapeCandidateRow
        holder.ui.update(
            item.candidate,
            highlighted,
            allowAccent,
            firstInRow = position == 0,
            correctionTag = CandidateLayering.tagOf(item.layer),
        )
        holder.bind(item)
        // 横屏「整行候选行」的候选间距（微信同机实测 27.7 dp）：每枚候选自己是 11.4 dp
        // 左右内边距，两侧相加 22.8 dp，这里补 4.9 dp 的格间距。竖屏（pillRow = false）
        // 完全不碰 layoutParams：原布局参数一个字段都不改。
        if (pillRow) {
            val params = holder.itemView.layoutParams
            if (params is RecyclerView.LayoutParams) {
                val margin = holder.itemView.context.dp(PILL_GAP_DP)
                if (params.rightMargin != margin) {
                    params.rightMargin = margin
                    holder.itemView.layoutParams = params
                }
            }
        }
    }

    private companion object {
        /** 横屏整行候选行的相邻格补距（dp）：27.7 − 2 × 11.4 = 4.9。 */
        const val PILL_GAP_DP = 5
    }
}
