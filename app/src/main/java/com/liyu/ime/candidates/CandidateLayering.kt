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
 * 候选**覆盖了多少个输入音节**。跨度是比层更外层的分组：一条部分跨度的行哪怕完全匹配，
 * 也不该把整跨度的纠错行挤下去（`shurfa` 的 `数/书/术` 对 `输入法`）。
 *
 * 判据只用 comment 里的**拼写**（与原生侧 `ExtractSpelling` 同一个来源），不新增字段、
 * 不问引擎要跨度：
 *
 * * [FULL] 整跨度：拼写的音节数 ≥ 输入音节数，或者**拿不到拼写**。拿不到就按整跨度，
 *   因为「宁可不判」——把正常候选打到后面比漏判一条部分跨度行代价大得多。
 * * [PARTIAL] 部分跨度：拼写的音节数 < 输入音节数（`shu` 之于 `shu'r'fa` 的 3 个音节）。
 *
 * 部分跨度只**降组**：不删除、不改字。组内仍按层与学习分数排，所以既有契约一条不改。
 */
enum class CandidateSpan(
    /** 排序键：整跨度全部在前，部分跨度在后。 */
    val rank: Int,
) {
    FULL(0),
    PARTIAL(1),
}

/**
 * 把引擎菜单**分层呈现**：`整跨度(L0 → L1 → L2) ++ 部分跨度(L0 → L1 → L2)`，组内保持
 * 引擎给出的顺序。
 *
 * 这是「同文的核心承诺」的落地方式，四条硬约束：
 *
 * 1. **不发明全局分数。** 只用引擎菜单自带的顺序、`⁣local:` 纠错协议
 *    （`CorrectionPresentation.parse`）与 comment 里的拼写。`CandidateProto` 没有分数、
 *    没有跨度、没有类型名，审计已确认 App 侧拿不到权重（`CandidateProto` 只有
 *    text/comment/label），也没有「gauss/高斯空间」这种打分器（main 上 `gauss` 零命中，
 *    线性特征打分器 `liyu_correction_ranker` 未挂载）。所以排序键只能是
 *    `(跨度, 层号, 引擎顺序)`。
 * 2. **层内不改序。** 稳定分区，稳定排序同义：同层内相对顺序与引擎返回顺序逐项相同，
 *    不同 translator 的相对先后因此不被前端改写。
 * 3. **宁可不判。** 没有 `⁣local:` 头的行（词典、短语、英文、符号、以及句法通道原样
 *    透传的行）全部算 L0；**拿不到拼写的行全部算整跨度**。前端**看不出**句法产物与
 *    词典词的差别，把它们猜成 L2、或者把没有拼写的行猜成部分跨度，都会把正常候选打到
 *    后面，代价远大于漏判。
 * 4. **反馈学习只在组内。** 纠错反馈学习（[CorrectionFeedback]）给出的分数只调整
 *    「同一跨度 × 同一层」内部的顺序与可见性；它**不是**全局分数，永远不会与别的组比较，
 *    所以「纠错候选跑到完全匹配前面」「部分跨度跑到整跨度前面」在结构上都不可能发生
 *    （拼接顺序是 `full-exact ++ full-light ++ full-heavy ++ partial-exact ++ ...`）。
 *
 * 分层只在**显示列表**上进行：不改 [IndexedCandidate.index]（仍是引擎下标）、不去重、
 * 不改分页游标，所以点选、空格提交与展开窗的分页语义都不变。
 */
object CandidateLayering {
    /** L1 行的显示后缀：让用户看得出「这条是修出来的」。 */
    const val LIGHT_TAG = "[纠错]"

    /** L2 行的显示后缀：重改写/句法产物。 */
    const val HEAVY_TAG = "[纠错·重]"

    /**
     * 整段 comment 被当成拼写的长度上限。
     *
     * 与协议头的上限同口径（`CorrectionPresentation.parse` 的 `corrected` 最多 160），
     * 取 80：一个音节最多 6 个字母，80 已经够 13 个音节的长句读音。超长的一律当作
     * 「不是拼写」，也就是**不判跨度**（按整跨度处理）。
     */
    private const val MAX_SPELLING_CHARS = 80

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
     * 从 comment 里取**拼写**（读音），拿不到就返回 `null`。
     *
     * 与原生侧 `ExtractSpelling` 同源，两个来源按固定优先级：
     *
     * 1. **纠错协议头的第三段**（`⁣local:correction|原输入|候选读音` 与
     *    `⁣local:sentence|...`）：[CorrectionPresentation.parse] 已经校验过字段合法。
     * 2. **整段 comment 本身就是拼写**：折掉声调后只由字母、空格、撇号组成（`shu`、
     *    `shū rù fǎ`、`ni hao`）。这是 `spelling_hints` 输出的形态。
     *
     * 其余一律 `null`（英文注释、空注释、带标点或汉字的注释）。**`null` 不是"部分跨度"**，
     * 调用方要按整跨度处理（见 [spanOf]）。
     */
    fun spellingOf(comment: String): String? {
        CorrectionPresentation.parse(comment)?.let { return it.corrected }
        val text = comment.trim()
        if (text.isEmpty() || text.length > MAX_SPELLING_CHARS) return null
        val folded = CorrectionPresentation.foldPinyin(text).lowercase()
        if (folded.isEmpty()) return null
        if (!folded.all { it in 'a'..'z' || it == ' ' || it == '\'' }) return null
        return text
    }

    /**
     * 拼写的音节数：`'`、空格（含其它空白）分隔的**非空段数**。
     *
     * `shu` → 1；`shū rù fǎ` → 3；`ni'hao'ma` → 3；空串 / 只有分隔符 → 0（调用方按
     * 「拿不到音节数」处理，不判跨度）。
     */
    fun syllableCount(spelling: String): Int {
        var count = 0
        var inSegment = false
        for (ch in spelling) {
            if (ch == '\'' || ch.isWhitespace()) {
                inSegment = false
            } else {
                if (!inSegment) count++
                inSegment = true
            }
        }
        return count
    }

    /**
     * 判一条候选的跨度。
     *
     * | 情形 | 结果 |
     * | --- | --- |
     * | 拿不到输入音节数（`inputSyllables <= 0`：英文直出、9 宫格、切不开的串…） | [CandidateSpan.FULL]（不判） |
     * | 拿不到拼写（[spellingOf] 返回 `null`） | [CandidateSpan.FULL]（宁可不判） |
     * | 拼写音节数 < 输入音节数 | [CandidateSpan.PARTIAL] |
     * | 拼写音节数 ≥ 输入音节数 | [CandidateSpan.FULL] |
     *
     * **拿不到拼写的一律按整跨度**：判错的代价是「正常候选被沉到后面」，比漏判一条部分
     * 跨度行大得多。
     */
    fun spanOf(comment: String, inputSyllables: Int): CandidateSpan {
        if (inputSyllables <= 0) return CandidateSpan.FULL
        val spelling = spellingOf(comment) ?: return CandidateSpan.FULL
        val syllables = syllableCount(spelling)
        if (syllables <= 0) return CandidateSpan.FULL
        return if (syllables < inputSyllables) CandidateSpan.PARTIAL else CandidateSpan.FULL
    }

    /**
     * 稳定分层：`整跨度(L0 ++ L1 ++ L2) ++ 部分跨度(L0 ++ L1 ++ L2)`，每组内部保持入参
     * 顺序，并给纠错行打上层号后缀。
     *
     * 全都在「整跨度 L0」时原样返回入参（不复制列表）：绝大多数输入没有纠错行也没有
     * 部分跨度行，这条快路径让分层对菜单顺序零影响。
     *
     * @param scores 纠错反馈学习给出的分数快照（[CorrectionFeedbackScores]）。**只用于
     *   同一跨度 × 同一层内部**：分数高的提前、`score <= `[CorrectionFeedback.HIDE_SCORE]
     *   的纠错行不再显示；L0 一行不动（它没有协议头，分数恒为 0），组间顺序与分数无关。
     *   空快照等价于没有这个功能。
     * @param protectedIndex 引擎当前高亮行（空格提交的那一行）的引擎下标，`-1` 表示未知。
     *   该行**永不隐藏**，否则会出现「看不见却会被空格提交」的行。
     * @param inputSyllables 本次输入的**音节数**（[CandidatePolicy.inputSyllables]）。
     *   `0` 表示拿不到，此时跨度不参与判定，行为与引入跨度之前逐项相同。
     */
    fun apply(
        items: List<IndexedCandidate>,
        scores: CorrectionFeedbackScores = CorrectionFeedbackScores.EMPTY,
        protectedIndex: Int = -1,
        inputSyllables: Int = 0,
    ): List<IndexedCandidate> {
        if (items.isEmpty()) return items
        val layers = Array(items.size) { classify(items[it].candidate.comment) }
        val spans = Array(items.size) { spanOf(items[it].candidate.comment, inputSyllables) }
        if (layers.all { it == CandidateLayer.EXACT } && spans.all { it == CandidateSpan.FULL }) {
            return items
        }
        // 六个桶：下标 = 跨度序号 × 层数 + 层序号，拼接顺序就是这个顺序。
        val groups = Array(CandidateSpan.entries.size * CandidateLayer.entries.size) {
            ArrayList<IndexedCandidate>(2)
        }
        for (position in items.indices) {
            val span = spans[position]
            val layer = layers[position]
            val group = groups[span.rank * CandidateLayer.entries.size + layer.rank]
            val item = items[position]
            // 整跨度 L0 行的层/跨度就是默认值，不必复制（保持对象身份，省一次分配）。
            group += if (span == CandidateSpan.FULL && layer == CandidateLayer.EXACT) {
                item
            } else {
                item.copy(layer = layer, span = span)
            }
        }
        if (scores.isEmpty) {
            val plain = ArrayList<IndexedCandidate>(items.size)
            for (group in groups) plain += group
            return plain
        }
        var adjusted = groups.map { adjustWithinLayer(it, scores, protectedIndex, hide = true) }
        // 整屏都是纠错行时隐藏可能把候选栏清空；这时整体退回「只重排、不隐藏」
        // （与 CandidatePolicy 里「整屏被过滤时退回上一步」同一取舍）。
        if (adjusted.all { it.isEmpty() }) {
            adjusted = groups.map { adjustWithinLayer(it, scores, protectedIndex, hide = false) }
        }
        val out = ArrayList<IndexedCandidate>(items.size)
        for (group in adjusted) out += group
        return out
    }

    /**
     * **同一跨度 × 同一层**内按分数重排（并可隐藏低分），不跨组。
     *
     * 三条不变式：
     * 1. 入参必须是**同组**（同跨度、同层）的连续片段；返回的仍是这一组的行，所以
     *    `整跨度(L0 ++ L1 ++ L2) ++ 部分跨度(...)` 的拼接顺序不可能被改写——纠错行再高分
     *    也进不到整跨度 L0 前面，部分跨度行再高分也进不到整跨度前面。
     * 2. 分数相同的行保持入参顺序（稳定排序）。没有记忆的行分数为 0，一堆 0 分行的
     *    相对顺序与改动前逐项相同，因此「第一次听说这件事」的用户看到的顺序没变。
     * 3. 隐藏只发生在这一组；引擎高亮行豁免。L0 行没有协议头、分数恒为 0，永不被隐藏。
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
