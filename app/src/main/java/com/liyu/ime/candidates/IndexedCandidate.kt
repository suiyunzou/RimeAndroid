// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.osfans.trime.core.CandidateProto
import com.liyu.core.CandidateContext

/** Keep engine indices when dictionaries produce the same visible text. */
data class IndexedCandidate(
    val index: Int,
    val candidate: CandidateProto,
    val context: CandidateContext? = null,
    /**
     * Locally produced candidate (symbol / current time / number association) that
     * is committed by text instead of the engine. Its [index] is [SYNTHETIC_INDEX]
     * and it never takes part in paging.
     */
    val directCommit: String? = null,
    /**
     * Memory key this row can be forgotten under, when the row is an association row.
     * Non-null means the long-press menu can delete **this** entry by key instead of
     * asking the engine to delete a candidate index that does not exist.
     * See [CandidateForgetting].
     */
    val forgetKey: String? = null,
    /**
     * Which store [forgetKey] names. Defaults to number memory so existing rows and
     * callers keep their behaviour; a word-association row sets
     * [CandidateForgetting.Family.WordAssociation].
     */
    val forgetFamily: CandidateForgetting.Family = CandidateForgetting.Family.NumberMemory,
) {
    val isSynthetic: Boolean get() = directCommit != null

    companion object {
        /** Marker for a candidate the engine never returned. */
        const val SYNTHETIC_INDEX = -1

        fun synthetic(text: String): IndexedCandidate = IndexedCandidate(
            index = SYNTHETIC_INDEX,
            candidate = CandidateProto(text, "", ""),
            context = null,
            directCommit = text,
        )
    }
}

object CandidateDeduplicator {
    /**
     * 按引擎顺序收集候选并去重。
     *
     * @param start 本批第一条候选的引擎下标；`index` 始终是 `start + 本批序号`。
     * @param seen 跨页去重集合；只登记**保留下来**的文本，被过滤的行不占用。
     * @param keep 可选的可见性过滤器（见 [CandidateVisibility]），第二个参数是该候选的
     *   引擎下标（与 [IndexedCandidate.index] 一致），供调用方豁免「引擎当前高亮」这类
     *   不能消失的行。`null` 表示不过滤，即改造前的行为。被丢掉的行只是不进入返回列表，
     *   后续行的 `index` 不前移，分页游标（`start` 与 `total`）也不受影响。
     */
    fun collect(
        candidates: Array<CandidateProto>,
        start: Int = 0,
        seen: MutableSet<String> = HashSet(),
        context: CandidateContext? = null,
        keep: ((CandidateProto, Int) -> Boolean)? = null,
    ): List<IndexedCandidate> =
        candidates.mapIndexedNotNull { offset, candidate ->
            val index = start + offset
            if (keep != null && !keep(candidate, index)) return@mapIndexedNotNull null
            if (seen.add(candidate.text)) IndexedCandidate(index, candidate, context) else null
        }
}
