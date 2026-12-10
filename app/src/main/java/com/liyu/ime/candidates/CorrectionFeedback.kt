// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.liyu.ime.smart.CorrectionPresentation
import kotlin.math.exp

/**
 * 纠错反馈学习：**纯逻辑**（无 Android 依赖、无 IO）。
 *
 * 学到的东西只有一件事——「某个**读音改写**被用户接受/否掉过几次」。键是
 * `(input, corrected)` 这对拼音字母，不是汉字：
 *
 * - 只存读音，所以 `wo'mei'fa → mei'da` 与同读音的任意汉字组合是同一条记忆，不把
 *   用户打过的字抄进磁盘（隐私面等于零：这些字母本来就是用户刚刚打出来的）。
 * - 汉字不进 key 是刻意的：同一对读音下引擎给出的字可能变（词库更新、上下文不同），
 *   换成汉字就会把同一件事记成两条。
 *
 * 打分（契约见 `docs/specs/candidate-layering.md` 的「反馈学习」一节）：
 *
 * ```
 * score = (accepts - rejects) * exp(-age / 30 天)
 * age   = 该对最近一次事件（接受或拒绝）距现在的毫秒数
 * ```
 *
 * 依据与取舍：
 *
 * - **差值而不是比值**：`accepts - rejects` 让「1 接受 1 拒绝」正好回到 0，用户改主意
 *   不需要额外规则撤销；比值（`accepts/(accepts+rejects)`）在样本少时噪声大（1/1 与
 *   50/50 都是 0.5，但前者不该当结论）。
 * - **线性计数、指数衰减**：与本仓库既有口径一致（数字记忆
 *   `number_memory.cc` 的 `exp(-age·ln2/half_life)`、词联想
 *   `WordAssociationController` 的 `count × 2^(-Δdays/7)`）。30 天是「一个月的输入习惯
 *   会变」的经验窗口，比词联想的 7 天长：纠错对的出现频率本来就低（一天可能只有几次），
 *   7 天窗口会让样本永远攒不起来。
 * - **不归一化、不跨对比较**：分数只在**同一层内**当排序键用，且只用于比较该层里的
 *   纠错行；它永远不会与 L0 行比较（见 [CandidateLayering] 的跨层不变式）。
 */
object CorrectionFeedback {
    /**
     * 衰减窗口：30 天。`exp(-age / DECAY_WINDOW_MS)` 是衰减常数（30 天时衰减到 1/e ≈ 0.37），
     * 用「半衰期」的语言说约 20.8 天到一半，而 30 天的老账只剩 37%、60 天剩 14%。
     *
     * 取 30 天的理由见对象注释：纠错对的日均出现次数低，窗口太短会让计数永远攒不到阈值。
     * 它与词联想（7 天）不同是有意的——词联想每天都能攒几十次，纠错对一天只有个位数。
     */
    const val DECAY_WINDOW_MS = 30L * 24L * 60L * 60L * 1000L

    /**
     * 隐藏阈值：`score <= -2` 的纠错行不再显示。
     *
     * -2 的含义是「净被否掉至少两次且还很新鲜」。取 2 而不是 1：
     * 一条纠错行被否掉一次可能只是这次上下文不合适（同一个读音换个句子就对了），
     * 连否两次才说明这个改写本身有问题。取 2 而不是 3：纠错行本来就不多，阈值太高
     * 会让功能永远不生效（用户看不到变化就等于没做）。
     *
     * **隐藏只发生在层内**：被隐藏的行只会从 L1/L2 里消失，L0 的显示完全不受影响；
     * 引擎高亮行（空格提交的那一行）永不隐藏。
     */
    const val HIDE_SCORE = -2.0

    /**
     * 记忆条数上限：2000 对。
     *
     * 一对读音只占几十字节，2000 对的文件约 60 KB；超出后按「最近一次事件」淘汰最旧的。
     * 上限的依据是「一个人一个月内真正会否掉的纠错对是几十到几百条」——2000 已经留了
     * 一个数量级的余量，再大只是垃圾。
     */
    const val MAX_PAIRS = 2000

    /**
     * 帧的有效期：2 分钟。
     *
     * 「这次上屏该记给哪一帧」靠的是最近一次候选发布留下的帧。超过 2 分钟还不消费，
     * 说明中间发生过别的事情（切输入框、锁屏、别的窗口接管），此时再拿旧帧记分就是猜，
     * 按「拿不准不记」处理。
     */
    const val FRAME_MAX_AGE_MS = 120_000L

    /** 一对读音改写。`input` 是用户打的字母，`corrected` 是候选代表的读音。 */
    data class Pair(val input: String, val corrected: String) {
        val key: String get() = input + KEY_SEPARATOR + corrected

        companion object {
            /** TSV 里不可能出现（写入前已过滤），拿来当复合键的分隔符。 */
            const val KEY_SEPARATOR = '\u0001'
        }
    }

    /**
     * 一条记忆：接受/拒绝计数与各自最近一次事件的时间戳（毫秒，`System.currentTimeMillis`）。
     *
     * 两个时间戳分开存是为了 `lastEventAt` 可算，也为了将来做「接受后又被否掉」这类分析。
     */
    data class Entry(
        val input: String,
        val corrected: String,
        val accepts: Int,
        val rejects: Int,
        val acceptedAt: Long,
        val rejectedAt: Long,
    ) {
        val pair: Pair get() = Pair(input, corrected)

        /** 最近一次事件的时间；计数为 0 时为 0（永远不会被算成「新鲜」）。 */
        val lastEventAt: Long get() = maxOf(acceptedAt, rejectedAt)

        fun accepted(now: Long): Entry = copy(accepts = accepts + 1, acceptedAt = now)

        fun rejected(now: Long): Entry = copy(rejects = rejects + 1, rejectedAt = now)
    }

    /** 把读音折成**只含字母**的规范形：小写、去声调、去空格与撇号。 */
    fun normalizeReading(raw: String): String {
        if (raw.isEmpty()) return ""
        val folded = CorrectionPresentation.foldPinyin(raw).lowercase()
        val out = StringBuilder(folded.length)
        for (char in folded) {
            if (char in 'a'..'z') out.append(char)
        }
        return out.toString()
    }

    /**
     * 从候选注释的纠错协议头重算 `(input, corrected)`。
     *
     * 只认引擎自己写的 `⁣local:correction|原输入|候选读音` / `⁣local:sentence|...`
     * （[CorrectionPresentation.parse]）。**没有协议头的行一律返回 `null`，「宁可不学」**：
     * 词典词、短语、英文、符号，以及句法通道原样透传的行都拿不到「原来打的是什么」，
     * 猜出来的对只会在下次把无关的候选降权。
     */
    fun pairOf(comment: String): Pair? {
        val hint = CorrectionPresentation.parse(comment) ?: return null
        val input = normalizeReading(hint.original)
        // 协议头里的 `corrected` 允许空格与撇号（它们是音节分隔，不是读音本身），
        // `normalizeReading` 会把它们去掉，于是 `e ne en` 与 `e'ne'en` 是同一对。
        val corrected = normalizeReading(hint.corrected)
        if (input.isEmpty() || corrected.isEmpty()) return null
        return Pair(input, corrected)
    }

    /**
     * 超限淘汰：只留最近有事件的 [limit] 对（按 `lastEventAt` 降序，同时间按对名稳定）。
     *
     * 「最近使用」用事件时间而不是创建时间：一条老记忆只要还在被否/被接受就值得留着，
     * 一年没动过的才该走。
     */
    fun prune(entries: Collection<Entry>, limit: Int): List<Entry> {
        if (entries.size <= limit) return entries.toList()
        val sorted = entries.sortedWith(
            compareByDescending<Entry> { it.lastEventAt }
                .thenBy { it.input }
                .thenBy { it.corrected },
        )
        return sorted.take(limit)
    }

    /** 一对记忆的当前分数（[score] 的入口版）。 */
    fun score(entry: Entry, now: Long): Double = score(entry.accepts, entry.rejects, entry.lastEventAt, now)

    /**
     * `score = (accepts - rejects) * exp(-age / DECAY_WINDOW_MS)`。
     *
     * `age` 取**最近一次事件**（接受或拒绝）：两个方向都按「最后一次动过它」算新鲜度，
     * 否则一条老记录被否掉之后还会保持高分，反直觉。
     */
    fun score(accepts: Int, rejects: Int, lastEventAt: Long, now: Long): Double {
        val net = accepts - rejects
        if (net == 0) return 0.0
        val age = (now - lastEventAt).coerceAtLeast(0L)
        return net * exp(-age.toDouble() / DECAY_WINDOW_MS.toDouble())
    }
}

/**
 * 一次排序要用的分数快照：`(input, corrected)` → 分数。
 *
 * **快照**而不是「现算」：排序发生在每次按键的发布路径上，不能一边排序一边读文件；
 * 也不该每一帧都对 2000 条记忆做一遍 `exp`。空快照表示「这次没有任何学习结果」，
 * 此时 [CandidateLayering] 的行为与没有这个功能时逐项相同。
 */
class CorrectionFeedbackScores(private val byKey: Map<String, Double>) {
    val isEmpty: Boolean get() = byKey.isEmpty()

    /** 这一对的分数；没学过的对返回 0（中性，不升不降）。 */
    fun scoreOf(pair: CorrectionFeedback.Pair): Double = byKey[pair.key] ?: 0.0

    /** 候选行的分数；没有协议头的行按 0 处理。 */
    fun scoreOf(item: IndexedCandidate): Double =
        CorrectionFeedback.pairOf(item.candidate.comment)?.let(::scoreOf) ?: 0.0

    companion object {
        val EMPTY = CorrectionFeedbackScores(emptyMap())

        /** 测试与调用方构造用；键重复时后者覆盖前者。 */
        fun of(entries: Collection<CorrectionFeedback.Entry>, now: Long): CorrectionFeedbackScores {
            if (entries.isEmpty()) return EMPTY
            val map = HashMap<String, Double>(entries.size * 2)
            for (entry in entries) {
                val score = CorrectionFeedback.score(entry, now)
                if (score != 0.0) map[entry.pair.key] = score
            }
            return if (map.isEmpty()) EMPTY else CorrectionFeedbackScores(map)
        }

        /** 直接按对给分（单测夹具）。0 分不入表，与 [of] 的压缩行为一致。 */
        fun ofScores(scores: Map<CorrectionFeedback.Pair, Double>): CorrectionFeedbackScores {
            val map = HashMap<String, Double>(scores.size * 2)
            scores.forEach { (pair, score) -> if (score != 0.0) map[pair.key] = score }
            return if (map.isEmpty()) EMPTY else CorrectionFeedbackScores(map)
        }
    }
}

/**
 * 上屏归属判定：把「候选栏上出现过什么」与「用户最后上屏了什么」对起来，产出一次信号。
 *
 * 三条纪律（对应契约里「只在能确定归属时记」）：
 *
 * 1. **帧**是一次候选发布留下的现场：那一帧的输入读音 + 每一行的文本/层/读音对。
 *    没有帧、帧过期、上屏文本不在帧里 → 不记（用户可能在打标点、切英文、或刚刚换了输入框）。
 * 2. **一次上屏只计一次**：帧在匹配后立刻被消费，连点或宿主重复回调不会把拒绝放大。
 * 3. **拒绝只落在纠错对上**：提交了 L0 行且这一帧里确实有纠错行 → 那些对被否一次；
 *    提交了纠错行 → 那一对被接受。只提交 L0 而帧里没有纠错行时什么也不记。
 *
 * 纯逻辑、可 JVM 直测：时钟通过构造参数注入。
 */
class CorrectionFeedbackRecorder(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 帧里的一行。[pair] 为 `null` 的行（没有任何纠错协议）永远不参与学习。 */
    data class Row(
        val text: String,
        val layer: CandidateLayer,
        val pair: CorrectionFeedback.Pair?,
    )

    /** 一次上屏的判定结果。 */
    sealed interface Signal {
        /** 归属不明，不记。 */
        data object None : Signal

        /** 用户接受了纠错行 [pair]。 */
        data class Accept(val pair: CorrectionFeedback.Pair) : Signal

        /** 用户在有纠错行的情况下选了 L0：[pairs] 各记一次拒绝。 */
        data class Reject(val pairs: List<CorrectionFeedback.Pair>) : Signal
    }

    private class Frame(val input: String, val rows: List<Row>, val at: Long)

    private var frame: Frame? = null

    /** 当前是否有一帧可用于归属判定（诊断用）。 */
    val hasFrame: Boolean get() = frame != null

    /**
     * 记下一帧候选。[input] 是这次组合的读音（preedit 即可，内部会折成纯字母）。
     *
     * 规则：
     * - 空输入（没有组合）不建帧，也不清旧帧——上屏那一帧的顺序常常是「先发提交、
     *   再发空候选」，清早了就永远记不上。旧帧由提交消费或由新输入覆盖。
     * - 输入变了就**整体替换**（哪怕新帧里没有纠错行）：换输入之后旧帧不再属于这次
     *   上屏，留着只会误判。
     * - 输入没变且新帧一条纠错行都没有时**保留旧帧**：那是同一次组合的重新发布
     *   （字形/英文索引刚装好、或纠错行已被分数隐藏），不代表用户换了输入。
     */
    fun onFrame(input: String, rows: List<Row>) {
        val reading = CorrectionFeedback.normalizeReading(input)
        if (reading.isEmpty()) return
        val current = frame
        if (current != null && current.input == reading && rows.none { it.pair != null }) return
        frame = Frame(reading, rows, clock())
    }

    /** 用户上屏了 [committed]；返回该记什么。帧一旦匹配就被消费。 */
    fun onCommit(committed: String): Signal {
        val current = frame ?: return Signal.None
        if (committed.isEmpty()) return Signal.None
        val age = clock() - current.at
        if (age < 0L || age > CorrectionFeedback.FRAME_MAX_AGE_MS) {
            frame = null
            return Signal.None
        }
        val hits = current.rows.filter { it.text == committed }
        // 上屏的不是这一帧的任何一行（标点、英文直出、宿主改写、别的窗口）：不记。
        if (hits.isEmpty()) return Signal.None
        frame = null
        val accepted = hits.firstOrNull { it.layer != CandidateLayer.EXACT && it.pair != null }
        if (accepted != null) return Signal.Accept(requiredPair(accepted))
        val pairs = current.rows
            .filter { it.layer != CandidateLayer.EXACT }
            .mapNotNull { it.pair }
            .distinct()
        return if (pairs.isEmpty()) Signal.None else Signal.Reject(pairs)
    }

    /** 清空现场（切换输入框、清空学习时调一次）。 */
    fun reset() {
        frame = null
    }

    private fun requiredPair(row: Row): CorrectionFeedback.Pair = requireNotNull(row.pair)
}
