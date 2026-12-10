// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.liyu.ime.smart.CorrectionPresentation

/**
 * 候选的呈现层级。契约见 `docs/specs/candidate-layering.md`。
 *
 * 三层只表达「这条候选离用户打出的字母有多远」，不是一个分数：
 *
 * * [EXACT]（L0）完全匹配：没有纠错的词典/短语/符号/英文行。拿不到纠错信号的行**一律**
 *   算这一层——判错方向的代价比不判大得多。
 * * [LIGHT]（L1）轻纠错：读音可解释的单点替换（同长度、只差一个字母，正是邻键
 *   `cost 1` 的那一类）。
 * * [HEAVY]（L2）重纠错：多字母改写、增删字母、以及句法通道的产物（`⁣local:sentence`、
 *   读音与输入完全一致的重切分行）。
 */
enum class CandidateLayer(
    /** 排序键：层内相对顺序不变，层间只用这个序号。 */
    val rank: Int,
) {
    EXACT(0),
    LIGHT(1),
    HEAVY(2),
}

/**
 * 把引擎菜单**分层呈现**：L0 全部在前 → L1 → L2，层内保持引擎给出的顺序。
 *
 * 这是「同文的核心承诺」的落地方式，三条硬约束：
 *
 * 1. **不发明全局分数。** 只用引擎菜单自带的顺序与 `⁣local:` 纠错协议
 *    （`CorrectionPresentation.parse`）。`CandidateProto` 没有分数、没有跨度、没有类型名，
 *    审计已确认 App 侧拿不到权重（`CandidateProto` 只有 text/comment/label），也没有
 *    「gauss/高斯空间」这种打分器（main 上 `gauss` 零命中，线性特征打分器
 *    `liyu_correction_ranker` 未挂载）。所以排序键只能是 `(层号, 引擎顺序)`。
 * 2. **层内不改序。** 稳定分区，稳定排序同义：同层内相对顺序与引擎返回顺序逐项相同，
 *    不同 translator 的相对先后因此不被前端改写。
 * 3. **宁可不判。** 没有 `⁣local:` 头的行（词典、短语、英文、符号、以及句法通道原样
 *    透传的行）全部算 L0。前端**看不出**句法产物与词典词的差别，把它们猜成 L2 会把
 *    正常候选打到后面，代价远大于漏判。
 * 4. **反馈学习只在层内。** 纠错反馈学习（[CorrectionFeedback]）给出的分数只调整 L1/L2
 *    的层内顺序与可见性；它**不是**全局分数，永远不会与 L0 比较，所以「纠错候选跑到
 *    完全匹配前面」在结构上不可能发生（拼接顺序是 `exact + light + heavy`）。
 *
 * 分层只在**显示列表**上进行：不改 [IndexedCandidate.index]（仍是引擎下标）、不去重、
 * 不改分页游标，所以点选、空格提交与展开窗的分页语义都不变。
 */
object CandidateLayering {
    /** L1 行的显示后缀：让用户看得出「这条是修出来的」。 */
    const val LIGHT_TAG = "[纠错]"

    /** L2 行的显示后缀：重改写/句法产物。 */
    const val HEAVY_TAG = "[纠错·重]"

    /** 某一层对应的显示后缀；[CandidateLayer.EXACT] 没有后缀。 */
    fun tagOf(layer: CandidateLayer): String? = when (layer) {
        CandidateLayer.EXACT -> null
        CandidateLayer.LIGHT -> LIGHT_TAG
        CandidateLayer.HEAVY -> HEAVY_TAG
    }

    /**
     * 判一条候选的层。
     *
     * 只看 comment 里的纠错协议（`⁣local:correction|原输入|候选读音` 或
     * `⁣local:sentence|...`）：
     *
     * - 没有协议头 → [CandidateLayer.EXACT]；
     * - `sentence` → [CandidateLayer.HEAVY]（句法/整句产物）；
     * - 读音折成字母后与输入**完全一样** → [CandidateLayer.HEAVY]：字母没变却换了字，
     *   只能是重新切分（`enen` → `e|ne|en`），这一层正是长度混排的来源；
     * - 同长度、只差一个字母 → [CandidateLayer.LIGHT]：邻键/单键替换（`cost 1`），
     *   读音仍可解释；
     * - 其余（增删字母、多处改写、长度不同）→ [CandidateLayer.HEAVY]。
     */
    fun classify(comment: String): CandidateLayer {
        val hint = CorrectionPresentation.parse(comment) ?: return CandidateLayer.EXACT
        if (hint.sentence) return CandidateLayer.HEAVY
        val original = hint.original.filter { it in 'a'..'z' }
        val corrected = CorrectionPresentation.foldPinyin(hint.corrected).filter { it in 'a'..'z' }
        if (original == corrected) return CandidateLayer.HEAVY
        if (original.length == corrected.length &&
            original.indices.count { original[it] != corrected[it] } == 1
        ) {
            return CandidateLayer.LIGHT
        }
        return CandidateLayer.HEAVY
    }

    /**
     * 稳定分层：`L0 ++ L1 ++ L2`，每层内部保持入参顺序，并给纠错行打上层号后缀。
     *
     * 全都在 L0 时原样返回入参（不复制列表）：绝大多数输入没有纠错行，这条快路径让
     * 分层对菜单顺序零影响。
     *
     * @param scores 纠错反馈学习给出的分数快照（[CorrectionFeedbackScores]）。**只用于
     *   L1/L2 层内**：分数高的提前、`score <= `[CorrectionFeedback.HIDE_SCORE] 的不再显示；
     *   L0 一行不动，层间顺序（L0 全部在前）与分数无关。空快照等价于没有这个功能。
     * @param protectedIndex 引擎当前高亮行（空格提交的那一行）的引擎下标，`-1` 表示未知。
     *   该行**永不隐藏**，否则会出现「看不见却会被空格提交」的行。
     */
    fun apply(
        items: List<IndexedCandidate>,
        scores: CorrectionFeedbackScores = CorrectionFeedbackScores.EMPTY,
        protectedIndex: Int = -1,
    ): List<IndexedCandidate> {
        if (items.isEmpty()) return items
        val layers = Array(items.size) { classify(items[it].candidate.comment) }
        if (layers.all { it == CandidateLayer.EXACT }) return items
        val exact = ArrayList<IndexedCandidate>(items.size)
        val lightRows = ArrayList<IndexedCandidate>(2)
        val heavyRows = ArrayList<IndexedCandidate>(2)
        for (position in items.indices) {
            val item = items[position]
            when (layers[position]) {
                CandidateLayer.EXACT -> exact += item
                CandidateLayer.LIGHT -> lightRows += item.copy(layer = CandidateLayer.LIGHT)
                CandidateLayer.HEAVY -> heavyRows += item.copy(layer = CandidateLayer.HEAVY)
            }
        }
        if (scores.isEmpty) {
            val plain = ArrayList<IndexedCandidate>(items.size)
            plain += exact
            plain += lightRows
            plain += heavyRows
            return plain
        }
        var light = adjustWithinLayer(lightRows, scores, protectedIndex, hide = true)
        var heavy = adjustWithinLayer(heavyRows, scores, protectedIndex, hide = true)
        // 没有任何 L0 行时（整屏都是纠错行），隐藏可能把候选栏清空；这时整体退回
        // 「只重排、不隐藏」（与 CandidatePolicy 里「整屏被过滤时退回上一步」同一取舍）。
        if (exact.isEmpty() && light.isEmpty() && heavy.isEmpty()) {
            light = adjustWithinLayer(lightRows, scores, protectedIndex, hide = false)
            heavy = adjustWithinLayer(heavyRows, scores, protectedIndex, hide = false)
        }
        val out = ArrayList<IndexedCandidate>(items.size)
        out += exact
        out += light
        out += heavy
        return out
    }

    /**
     * **层内**按分数重排（并可隐藏低分），不跨层。
     *
     * 三条不变式：
     * 1. 入参必须是**同一层**的连续片段；返回的仍是这一层的行，所以 `L0 ++ L1 ++ L2`
     *    的拼接顺序不可能被改写——纠错行再高分也进不到 L0 前面。
     * 2. 分数相同的行保持入参顺序（稳定排序）。没有记忆的行分数为 0，一堆 0 分行的
     *    相对顺序与改动前逐项相同，因此「第一次听说这件事」的用户看到的顺序没变。
     * 3. 隐藏只发生在这一层；引擎高亮行豁免。
     */
    private fun adjustWithinLayer(
        items: List<IndexedCandidate>,
        scores: CorrectionFeedbackScores,
        protectedIndex: Int,
        hide: Boolean,
    ): List<IndexedCandidate> {
        if (items.isEmpty()) return items
        if (!hide && items.size < 2) return items
        val kept = ArrayList<IndexedCandidate>(items.size)
        val values = ArrayList<Double>(items.size)
        for (item in items) {
            val score = scores.scoreOf(item)
            if (hide && score <= CorrectionFeedback.HIDE_SCORE &&
                !(protectedIndex >= 0 && item.index == protectedIndex)
            ) {
                continue
            }
            kept += item
            values += score
        }
        if (kept.size < 2) return kept
        // 分数全一样时不必重排：直接返回过滤后的列表（仍然稳定、也省一次排序）。
        val first = values[0]
        if (values.all { it == first }) return kept
        // 稳定排序（Kotlin 的 sortedWith 走 java.util.List.sort，Timsort 保序）。
        return kept.indices
            .sortedWith(compareByDescending<Int> { values[it] })
            .map { kept[it] }
    }
}
