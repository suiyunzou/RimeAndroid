// SPDX-FileCopyrightText: 2015 - 2025 Rime community
// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates.unrolled

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.liyu.core.CandidateContext
import com.liyu.daemon.RimeSession
import com.liyu.ime.candidates.CandidateDeduplicator
import com.liyu.ime.candidates.CandidateGlyphs
import com.liyu.ime.candidates.CandidatePolicy
import com.liyu.ime.candidates.CorrectionFeedbackScores
import com.liyu.ime.candidates.IndexedCandidate
import com.osfans.trime.core.CandidateProto

/**
 * 展开窗的候选分页源。
 *
 * 与横条共用同一套显示策略（[CandidatePolicy]）：先按引擎下标去重收集，再应用
 * 规则过滤与生僻后置。被过滤的行不进入页面，但保留引擎下标语义——本列表从
 * `offset` 起向前翻页，`index` 始终是 `startIndex + 序号`，所以过滤不会让后续行
 * 的下标前移，点选仍能正确提交。
 *
 * [keep] 是收集阶段的可选可见性过滤器（「中英文混输」关闭时由横条传入同一份，
 * 见 [com.liyu.ime.candidates.CandidateVisibility]）；第二个参数是该候选的引擎下标，
 * 用来豁免 [highlightedIndex] 那一行。`null` 保持原来的收集行为。
 *
 * 候选窗分页模式（常显）不走这里，那条路径的 index 是页内下标，不在策略范围内。
 */
class CandidatesPagingSource(
    val rime: RimeSession,
    val total: Int,
    val offset: Int,
    precedingTexts: Set<String> = emptySet(),
    private val expected: CandidateContext,
    private val canLoad: () -> Boolean,
    private val rules: CandidatePolicy.Rules = CandidatePolicy.Rules.NONE,
    private val glyphs: CandidateGlyphs = CandidateGlyphs.EMPTY,
    private val highlightedIndex: Int = -1,
    private val scores: CorrectionFeedbackScores = CorrectionFeedbackScores.EMPTY,
    private val keep: ((CandidateProto, Int) -> Boolean)? = null,
) : PagingSource<Int, IndexedCandidate>() {
    private val seen = precedingTexts.toMutableSet()
    private val completedPages = HashMap<Int, LoadResult.Page<Int, IndexedCandidate>>()

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, IndexedCandidate> {
        if (!canLoad()) return LoadResult.Page(emptyList(), null, null)
        val startIndex = params.key ?: offset
        completedPages[startIndex]?.let { return it }
        val candidates = rime.runOnReady { getCandidatesIfCurrent(startIndex, params.loadSize, expected) }
            ?: return LoadResult.Page(emptyList(), null, null)
        if (!canLoad()) return LoadResult.Page(emptyList(), null, null)
        val nextIndex = startIndex + candidates.size
        val next = if (candidates.size < params.loadSize || (total >= 0 && nextIndex >= total)) null else nextIndex
        // Engine indices survive both deduplication and the display policy: the strip
        // and this list address candidates by `startIndex + offset`, never by position.
        val collected = CandidateDeduplicator.collect(candidates, startIndex, seen, expected, keep)
        val visible = CandidatePolicy.apply(collected, rules, glyphs, highlightedIndex, scores)
        return LoadResult.Page(visible, null, next).also {
            completedPages[startIndex] = it
        }
    }

    override fun getRefreshKey(state: PagingState<Int, IndexedCandidate>) = null
}
