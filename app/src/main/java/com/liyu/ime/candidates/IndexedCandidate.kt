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
    /**
     * 点选时**先把整段组合从引擎里清掉**再写入 [directCommit]，而不是像符号行那样
     * 提交引擎当前候选（`commitPanelText` 的 prepare 会先 `commitComposition`）。
     *
     * 英文词与中英混排行必须这样上屏：它们要替换整串拼音，若先提交高亮的中文候选，
     * 就会在英文词前面多出半截汉字。见 `EnglishWordCandidates`。
     */
    val dropsComposition: Boolean = false,
    /**
     * 呈现层级（见 [CandidateLayering]）。只在显示列表上有效，不参与点选与分页；
     * 默认 [CandidateLayer.EXACT] 表示「没有纠错信号，按完全匹配对待」。
     */
    val layer: CandidateLayer = CandidateLayer.EXACT,
    /**
     * 候选覆盖的音节跨度（见 [CandidateLayering]）。比 [layer] 更外层：整跨度的行全部
     * 排在部分跨度的行之前。默认 [CandidateSpan.FULL]，即「拿不到拼写就不判」，所以
     * 手工构造的行（合成行、测试夹具）行为与引入跨度之前一样。
     */
    val span: CandidateSpan = CandidateSpan.FULL,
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

        /** 本地候选，点选时整段替换组合（英文词 / 中英混排 / 大小写归一）。 */
        fun replacing(text: String): IndexedCandidate = IndexedCandidate(
            index = SYNTHETIC_INDEX,
            candidate = CandidateProto(text, "", ""),
            context = null,
            directCommit = text,
            dropsComposition = true,
        )
    }
}

/**
 * 本地候选的点选绑定：要上屏的文字，以及是否**整段替换**当前组合。
 *
 * 与 [CandidateTouchFrame] 的按住保护一起使用：手指按下时绑定的就是这一枚，列表在
 * 中途刷新也不会把上屏内容换成用户没看到的那一条。
 */
data class LocalCommit(
    val text: String,
    val dropsComposition: Boolean,
) {
    companion object {
        fun of(item: IndexedCandidate): LocalCommit? =
            item.directCommit?.let { LocalCommit(it, item.dropsComposition) }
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
