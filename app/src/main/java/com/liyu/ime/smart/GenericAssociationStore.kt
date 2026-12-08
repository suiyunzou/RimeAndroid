// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import kotlin.math.ln
import timber.log.Timber

/**
 * 通用后续词的**融合排序**：把「随包语料表」与「用户自学习历史」两路候选合成
 * 一条 3 条的联想行，冷启动（历史为空）也立刻有内容。
 *
 * ## 三路证据
 *
 * * **挖掘表 `g_gram`**：来自 [GenericAssociationTable] 的 `gram-pairs.tsv`，由
 *   `wanxiang-top10m.gram` 离线挖掘。`g = ln(1+count)/ln(1+maxCount)`，0..1。
 *   它反映「这个搭配在 10M 语料里有多常见」：高频共现比人工判断更接近真实用法。
 * * **精选表 `g_curated`**：人工整理的 `curated-pairs.tsv`，`weight/100`，0..1。
 *   覆盖挖掘表漏掉的搭配，但只有 1991 行，主观成分大。
 * * **用户源 `u`**：来自 [WordAssociationController] 的本机二元组。
 *   `u = ln(1+count)/ln(1+maxCount)`，`maxCount` 取用户**全表**最大共现次数。
 *   它最懂这个人，但新装时是空的。
 *
 * ## 先滤碎片，再分档，再看两表是否「撞车」
 *
 * ### 1. 碎片先出局（[isFragment]）
 *
 * 挖掘表的键是 2–6 字整串短语，切出来的 `next` 常常不是词：`什么都不` 给出
 * `都不`，`什么样的` 给出 `样的`，`知道是不是` 给出 `是不`。生成侧
 * （`scripts/association/extract-gram-pairs.py`）已经把它们从 `gram-pairs.tsv`
 * 里滤掉；这里再按**同一张字符表**兜一次底，表是旧版或被人手改过时也不会把
 * 碎片顶到联想行。整条上下文只有碎片时不滤——宁可给一条不理想的，也不让联想行
 * 凭空少一条。
 *
 * ### 2. 分档（`GRAM_CONFIDENT_SCORE`）
 *
 * ```
 * bestGram  = 该上下文挖掘行里最高的归一化分
 * bestAny   = 两张表合起来的最高分
 * agreeOnFirst = 挖掘表最强的那条（可能不止一条同分）也拿到了 bestAny
 * gramLeads = bestGram >= GRAM_CONFIDENT_SCORE (0.5) && !agreeOnFirst
 * ```
 *
 * * `gramLeads`（`中国`：`第一` 0.54 对精选 `经济` 0.64；`可以`：`选择` 0.59 对
 *   精选 `理解` 0.80）：挖掘行进主档，权重 `1.0`；精选行一律进补充档，**排在所有
 *   挖掘行之后**，只补空位。同一 `next` 两张表都有时保留挖掘分并记
 *   `curatedBacked`，主档内**同分**时精选佐证优先——curated 只做 tie-break，
 *   不改变任何两行的胜负。
 * * `agreeOnFirst`（`什么`：两表都说 `时候`；`知道`：两表都说 `怎么`；`这个`：
 *   两表都说 `问题`；`今天`、`下午` 同理）：**两路对「先接哪个词」没有分歧**，
 *   于是整条上下文按分数混合，精选可以把第 2、3 位补得更自然
 *   （`知道→怎么/答案/原因`、`什么→时候/意思/问题`、`这个→问题/时候/地方`）。
 *   混合不动摇第一名：能拿到 `bestAny` 的就是挖掘表自己那条最强的行。
 * * 混合档之外的老行为不变（如 `今天` 0.43、`下午` 0.36、`你好` 0.31、`我爱`
 *   0.28：`bestGram` 低于阈值，精选进主档，与旧版 `weight/100` 完全一致）。
 * * 用户历史**不分档**，仍按原有 `warm` 规则与主档竞争（见下），所以学到的搭配
 *   照旧会逐步上位。
 *
 * `GRAM_CONFIDENT_SCORE = 0.5` 的依据：`0.5 ≈ ln(1+72)/ln(1+5212)`，即这个上下文
 * 最强的搭配要在 10M 语料里至少有约 72 条不同键共享前缀。低于它，表里更多是
 * 「词 + 虚词」的片段而不是搭配。
 *
 * 验收结论（`scripts/association/analyze-next-quality.py` 复算）：
 * `中国→第一/移动/联通`、`可以→选择/直接/使用` 不变；`什么→时候/意思/问题`、
 * `知道→怎么/答案/原因`、`这个→问题/时候/地方` 恢复；`下午`、`今天`、`你好`、
 * `我爱` 仍走精选。混合档会把 `我们→一起/公司/应该`（精选的次序）排出来，
 * 取代 `一起/可以/需要`（挖掘的次序）——两表在「第一名」上一致，差别只在第 2、3 位。
 *
 * ## 主档内部：融合公式（沿用上一版）
 *
 * ```
 * warm = min(1, ln(1+对数)/ln(1+200))                     // 历史越厚，越敢信
 * score = (1.0*warm*u + 0.8*g) / (1.0*warm + 0.8) + 0.15*agree
 * ```
 *
 * * `warm=0`（无历史）时退化成 `score = g`，通用源原样生效；
 *   `warm=1` 时用户源权重 1.0、通用源 0.8，个性化略占优但压不死语料。
 * * `agree` 只奖励**两路都给出**的词。
 * * `200` 对 ≈ `ln(201)` 归一到 1：一天打几十个词的活跃用户半个月就满格。
 *
 * ## 槽位规则（联想行最多 3 条）
 *
 * 1. 用户历史**不能**无条件挤掉通用源：一条只来自用户历史的候选要进主档，必须同时
 *    满足 `count >= 2`（不是一次性手滑）与 `warm*u >= 1.5*g_best`（这次共现确实比
 *    语料里最好的搭配更硬）。不满足的仍然保留，但排在所有通用候选之后。
 * 2. `warm < 1`（历史还没满格）时，整行**至少保 1 条通用源**。
 *
 * 两条规则都只在「通用源确实有内容」时生效；表缺失（资产没打进包、解析失败）时
 * 整条逻辑退化为纯用户历史，排序与 [WordAssociationController] 原口径一致。
 */
class GenericAssociationStore(
    private val table: () -> GenericAssociationTable = { GenericAssociationTable.EMPTY },
    private val userEvidence: (String) -> UserEvidence = { UserEvidence.EMPTY },
) {
    /**
     * 一条联想候选。[score] 只用于排序，不面向用户。
     *
     * [fromGram] 表示证据来自挖掘表；[curatedBacked] 表示精选表也给了这个词（同分
     * tie-break 用）。[fromUserHistory] 决定长按能不能「忘记该联想」。
     */
    data class Suggestion(
        val text: String,
        val score: Double,
        val fromUserHistory: Boolean,
        val fromGram: Boolean = false,
        val curatedBacked: Boolean = false,
    )

    /**
     * 用户历史一侧的证据（一次取全，避免每个候选各查一遍表）。
     *
     * [pairs] 的次序就是 [WordAssociationController] 自己的打分次序（次数 × 时间
     * 衰减），同分时融合排序保持这个次序，于是「更近用过的」仍然靠前。
     */
    data class UserEvidence(
        val pairs: List<Pair<String, Int>>,
        val maxCount: Int,
        val pairCount: Int,
    ) {
        companion object {
            val EMPTY = UserEvidence(emptyList(), 0, 0)
        }
    }

    /**
     * [context]（刚上屏的那个词）的后续候选，最多 [limit] 条。
     *
     * 上下文按整串匹配通用表；上下文不在表里且用户也没打过它时返回空表，
     * 调用方照旧退回符号行。
     */
    fun suggestions(context: String, limit: Int = MAX_SUGGESTIONS): List<Suggestion> {
        if (context.isEmpty() || limit <= 0) return emptyList()
        return rank(context, limit, table().lookup(context), userEvidence(context))
    }

    companion object {
        /** 联想行最多几条，与数字联想、引擎侧上限一致。 */
        const val MAX_SUGGESTIONS = 3

        /** 用户历史满格所需的对数：`warm = 1`。 */
        const val WARM_FULL_PAIRS = 200

        /** 融合权重：用户历史 1.0 vs 通用源 0.8（见类注释）。 */
        const val WEIGHT_USER = 1.0
        const val WEIGHT_GENERIC = 0.8

        /** 两路都给出时的额外奖励。 */
        const val AGREE_BONUS = 0.15

        /** 用户历史挤掉通用源的门槛：`warm*u >= 1.5 * g_best` 且 `count >= 2`。 */
        const val DISPLACE_RATIO = 1.5
        const val DISPLACE_MIN_COUNT = 2

        /**
         * 挖掘表「够硬」的阈值（归一化分 0–1）。
         *
         * `0.5 ≈ ln(1+72)/ln(1+5217)`：这个上下文最强的搭配至少有约 72 条不同键在
         * 10M 语料里共享前缀。低于它就当挖掘数据不成立，精选表进主档。
         */
        const val GRAM_CONFIDENT_SCORE = 0.5

        /** 用户历史权重：对数越多越接近 1。 */
        fun warmLevel(pairCount: Int): Double {
            if (pairCount <= 0) return 0.0
            val ratio = ln(1.0 + pairCount) / ln(1.0 + WARM_FULL_PAIRS)
            return ratio.coerceIn(0.0, 1.0)
        }

        /** 同源归一：`ln(1+count)/ln(1+maxCount)`。 */
        fun normalize(count: Int, maxCount: Int): Double {
            if (count <= 0 || maxCount <= 0) return 0.0
            return ln(1.0 + count) / ln(1.0 + maxCount)
        }

        /**
         * 子句尾巴/定语片段的首字闭类；与生成侧 `extract-gram-pairs.py` 的
         * `FRAGMENT_LEAD` 逐字一致。
         */
        const val FRAGMENT_LEAD = "的是都不也就很还才又再只并却且则而或及与被把让从于"

        /** 子句尾巴里可以跟在首字后面的字（多了情态/存现动词）。 */
        const val FRAGMENT_FOLLOW = FRAGMENT_LEAD + "会要可能没有在和"

        /** `一` 开头的真词白名单（数词/量词短语），其余 `一X` 视为片段。 */
        val ONE_WORDS: Set<String> = setOf(
            "一个", "一下", "一点", "一起", "一般", "一年", "一些", "一次", "一直", "一天",
            "一样", "一定", "一种", "一边", "一家", "一块", "一段", "一张", "一句", "一份",
            "一片", "一周", "一场", "一半", "一生", "一切", "一回", "一会", "一会儿", "一两",
        )

        /** 以 `的` 结尾但确实是词（其余 `X的` 是定语片段）。 */
        val TAIL_WORDS: Set<String> = setOf("目的", "真的", "似的", "别的", "有的", "的话")

        /**
         * `text` 是不是**短语切片**而不是可以独立成词的后续词。
         *
         * 挖掘表的键是 2–6 字的整串短语，所以 `(context, next)` 经常切在短语中间：
         * `什么都不` 切出 `都不`，`什么样的` 切出 `样的`。这两种形状靠结构判定，
         * 不靠词频——`都不`（26,853）和 `样的`（4,569）在 `jichu` 里的词频都**高于**
         * `三点`（14,504）和 `联通`（4,534），用词频档位无法分开。
         *
         * 规则只在两个字符都是虚词时才判片段，所以 `地方`、`觉得`、`过去`、`了解`、
         * `着急`、`可以`、`没有` 这些「虚字开头但是真词」的候选全部保留。
         */
        fun isFragment(text: String): Boolean {
            if (text.isEmpty()) return true
            if (text.last() == '的' && text !in TAIL_WORDS) return true
            if (text.first() == '一') return text !in ONE_WORDS
            return text.first() in FRAGMENT_LEAD &&
                text.drop(1).all { it in FRAGMENT_FOLLOW }
        }

        /** 融合分数；[agree] 表示两路都给出了同一个词。 */
        fun fuse(warm: Double, userScore: Double, genericScore: Double, agree: Boolean): Double {
            val userWeight = WEIGHT_USER * warm
            val denominator = userWeight + WEIGHT_GENERIC
            if (denominator <= 0.0) return 0.0
            val base = (userWeight * userScore + WEIGHT_GENERIC * genericScore) / denominator
            return if (agree) base + AGREE_BONUS else base
        }

        /**
         * 纯排序：输入通用源（含两张表）与用户历史，输出最多 [limit] 条候选。
         *
         * 抽成纯函数是为了单测能直接喂「用户历史 0→1 对、挖掘/精选有无」的组合，
         * 不必构造 assets 或真实存储。分档与槽位规则见类注释。
         */
        fun rank(
            context: String,
            limit: Int,
            generic: List<GenericAssociationTable.Entry>,
            user: UserEvidence,
        ): List<Suggestion> {
            if (limit <= 0) return emptyList()
            val warm = warmLevel(user.pairCount)

            // 同一个词在两张表里的分数载体；bestScore 取较高分，gramScore 只记挖掘分。
            class Hit {
                var bestScore = 0.0
                var gramScore = 0.0
                var fromGram = false
                var curatedBacked = false
            }

            // 通用源按词合并：分别记下「较高分」与「挖掘分」，分档后再决定用哪个。
            // 这里先把挖掘行里的短语碎片滤掉（与生成侧同一规则，见 [isFragment]）：
            // 表可能是旧版或被人手改过，输出前再兜一次底，成本只有一次字符比较。
            val gramRows = generic.filter { it.fromGram }
            val keptGram = gramRows.filterNot { isFragment(it.text) }
            // 整条上下文只有碎片时不滤：宁可给一条不理想的，也不要凭空少一行联想。
            val usable = if (keptGram.isEmpty()) generic else generic.filterNot {
                it.fromGram && isFragment(it.text)
            }
            val hits = LinkedHashMap<String, Hit>()
            usable.forEach { entry ->
                if (entry.text.isEmpty() || entry.text == context) return@forEach
                val hit = hits.getOrPut(entry.text) { Hit() }
                if (entry.score > hit.bestScore) hit.bestScore = entry.score
                if (entry.fromGram) {
                    hit.fromGram = true
                    if (entry.gramScore > hit.gramScore) hit.gramScore = entry.gramScore
                }
                if (entry.alsoCurated) hit.curatedBacked = true
            }
            // 挖掘表「够不够硬」：最强的一条要达到置信阈值，否则这个上下文在 gram 里
            // 只剩短语碎片（`你好意思`、`我爱我家` 之类），精选表更自然。
            val bestGram = hits.values.filter { it.fromGram }.maxOfOrNull { it.gramScore } ?: 0.0
            val bestAny = hits.values.maxOfOrNull { it.bestScore } ?: 0.0
            // 撞车检测：两张表是不是点名了同一个「第一个词」——挖掘表最强的那条
            // （可能不止一条同分）是否也拿到了全表最高分。点名同一个词时说明两路对
            // 「先接什么」没有分歧，混合排序不会动摇第一名，却能让精选把第 2、3 位
            // 补得更自然（`知道→答案/原因`、`什么→意思/问题`）；分歧时（`中国→经济`
            // vs `第一`、`可以→理解` vs `选择`）挖掘表的次序整体优先，精选只补空位。
            val agreeOnFirst = hits.any { (_, hit) ->
                hit.fromGram && hit.gramScore == bestGram && hit.bestScore >= bestAny
            }
            val gramLeads = bestGram >= GRAM_CONFIDENT_SCORE && !agreeOnFirst
            // 挖掘档说了算时，两张表都有的词只认挖掘分（精选不许把 中国→经济 抬到
            // 第一前面）；混合档取较高分（精选的 0.9 本来就更自然）。
            val genericScore = LinkedHashMap<String, Double>(hits.size)
            hits.forEach { (text, hit) ->
                genericScore[text] = if (gramLeads && hit.fromGram) hit.gramScore else hit.bestScore
            }
            val gramBacked = hits.filterValues { it.fromGram }.keys
            val curatedBacked = hits.filterValues { it.curatedBacked }.keys

            // 用户历史按词去重，保持控制器自己的次序（同分时稳定）。
            val userCount = LinkedHashMap<String, Int>()
            user.pairs.forEach { (text, count) ->
                if (text.isEmpty() || text == context || count <= 0) return@forEach
                val old = userCount[text]
                if (old == null || count > old) userCount[text] = count
            }
            if (genericScore.isEmpty() && userCount.isEmpty()) return emptyList()

            // 用户历史挤位的参照：挖掘档说了算时看它最好的那条，否则看全部通用源的。
            val bestGeneric = if (gramLeads) {
                bestGram
            } else {
                genericScore.values.maxOrNull() ?: 0.0
            }

            // 主档（挖掘 / 无挖掘时的精选 / 够硬的用户历史）、精选补充档、降级用户历史。
            val primary = ArrayList<Suggestion>(genericScore.size + userCount.size)
            val supplement = ArrayList<Suggestion>(genericScore.size)
            val demoted = ArrayList<Suggestion>(userCount.size)

            val texts = LinkedHashSet<String>(genericScore.size + userCount.size)
            texts += genericScore.keys
            texts += userCount.keys
            texts.forEach { text ->
                val count = userCount[text] ?: 0
                val u = if (count > 0) normalize(count, user.maxCount) else 0.0
                val g = genericScore[text] ?: 0.0
                val isGram = text in gramBacked
                val agree = count > 0 && g > 0.0
                val suggestion = Suggestion(
                    text = text,
                    score = fuse(warm, u, g, agree),
                    fromUserHistory = count > 0,
                    fromGram = isGram,
                    curatedBacked = text in curatedBacked,
                )
                when {
                    count <= 0 -> {
                        // 纯通用候选：挖掘档说了算时精选只能进补充档。
                        if (isGram || !gramLeads) primary += suggestion else supplement += suggestion
                    }
                    g <= 0.0 -> {
                        // 纯用户历史：够硬才进主档，否则排到所有通用候选之后。
                        val strong = count >= DISPLACE_MIN_COUNT &&
                            warm * u >= DISPLACE_RATIO * bestGeneric
                        if (strong) primary += suggestion else demoted += suggestion
                    }
                    else -> {
                        // 两路都给出：按通用来源分档。
                        if (isGram || !gramLeads) primary += suggestion else supplement += suggestion
                    }
                }
            }
            // sortedWith 稳定：同分保持「通用表顺序 → 用户历史顺序」。
            // 主档内同分时精选佐证优先（tie-break），不改变分数高低的胜负。
            primary.sortWith(
                compareByDescending<Suggestion> { it.score }.thenByDescending { it.curatedBacked },
            )
            supplement.sortByDescending { it.score }
            demoted.sortByDescending { it.score }

            val out = ArrayList<Suggestion>(limit)
            for (group in listOf(primary, supplement, demoted)) {
                for (suggestion in group) {
                    if (out.size >= limit) break
                    out += suggestion
                }
            }

            // 槽位规则 2：历史还没满格时至少留一条通用源。
            if (warm < 1.0 && bestGeneric > 0.0 && out.none { it.text in genericScore }) {
                val fallback = (primary + supplement).firstOrNull { it.text in genericScore }
                if (fallback != null) {
                    if (out.size >= limit && out.isNotEmpty()) out.removeAt(out.size - 1)
                    out += fallback
                }
            }
            return out
        }

        /**
         * 生产开关：`word_association.genericAssociation`，默认**开**。
         *
         * 关闭后调用方走原来的纯用户历史路径（[WordAssociationController.suggestions]），
         * 排序口径与升级前完全一致。
         */
        fun enabledByPrefs(): Boolean = runCatching {
            com.liyu.data.prefs.WordAssociationPrefs.from(com.liyu.util.appContext)
                .genericAssociation.getValue()
        }.getOrDefault(true)

        /**
         * 进程级融合器：通用表走 [GenericAssociationRegistry]（懒加载快照），
         * 用户历史直接读 [WordAssociationController.shared] 的只读证据。
         */
        val shared: GenericAssociationStore by lazy {
            GenericAssociationStore(
                table = { GenericAssociationRegistry.current() },
                userEvidence = { context -> WordAssociationController.shared.evidenceFor(context) },
            )
        }
    }
}

/**
 * 通用表的**一次性后台加载器**：输入视图创建时就开始装载、后台线程、失败安全。
 *
 * 与 `CandidateGlyphLoader` 同一套契约：
 * * [ensureLoaded] 幂等，第一个调用者起后台线程，其余只排回调；
 * * 加载完成后表快照一次性安装（`volatile`），读侧无锁；
 * * 读不到或解析抛异常都保持 [GenericAssociationTable.EMPTY]，不装半张表、不重试，
 *   于是通用联想静默退化，输入法照常工作；
 * * 装载耗时、行数与失败原因都打 Timber 日志，不再静默吞掉（[loadFailure] 同时
 *   保留最近一次失败原因供诊断）。
 */
class GenericAssociationLoader(private val source: GenericAssociationSource) {
    private val lock = Any()
    private val waiters = ArrayList<() -> Unit>(2)
    private var started = false

    /** 装载完成的信号；[awaitReady] 用它做有界等待，避免轮询。 */
    private val readyLatch = java.util.concurrent.CountDownLatch(1)

    @Volatile
    private var finished = false

    @Volatile
    private var installed: GenericAssociationTable = GenericAssociationTable.EMPTY

    /** 装载耗时（毫秒）；未完成时是 -1，测试与日志用。 */
    @Volatile
    var loadElapsedMs: Long = -1L
        private set

    /** 最近一次失败原因；成功装载时为 `null`。 */
    @Volatile
    var loadFailure: String? = null
        private set

    /** 当前已安装的表；未加载完成时是 [GenericAssociationTable.EMPTY]。 */
    fun current(): GenericAssociationTable = installed

    /** 加载线程是否已结束（成功或失败都算）。 */
    val isFinished: Boolean get() = finished

    /**
     * 返回当前表，并按需启动后台加载。
     *
     * [onReady] 只在「本次调用时还没加载完」且**确实装上了内容**时执行，
     * 因此可以在每次重绘时安全调用；同一个回调重复登记只会执行一次。
     */
    fun ensureLoaded(onReady: (() -> Unit)? = null): GenericAssociationTable = synchronized(lock) {
        if (onReady != null && !finished && waiters.none { it == onReady }) waiters += onReady
        if (!started) {
            started = true
            Thread(::load, "generic-association").apply {
                isDaemon = true
                start()
            }
        }
        installed
    }

    /**
     * 有界等待装载完成，返回**是否已经完成**（成功或失败都算）。
     *
     * 只给「首个上屏时表还没装好」这一种情况用：最多等 [timeoutMs]，超时就按当前
     * 快照继续，绝不无限阻塞 UI。已经在装载线程上时立即返回，避免自锁。
     */
    fun awaitReady(timeoutMs: Long): Boolean {
        if (finished) return true
        if (Thread.currentThread() === loadThread) return finished
        return try {
            readyLatch.await(timeoutMs.coerceAtLeast(0L), java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            finished
        }
    }

    @Volatile
    private var loadThread: Thread? = null

    private fun load() {
        loadThread = Thread.currentThread()
        val startedAt = System.nanoTime()
        Timber.i("通用联想表：开始装载")
        val loaded: GenericAssociationTable
        try {
            loaded = GenericAssociationTable.parse(
                gram = source.readGramPairs(),
                curated = source.readCuratedPairs(),
            )
        } catch (error: Exception) {
            // 语料表只影响联想，绝不能让输入法崩在这里。
            loadFailure = error.message ?: error.javaClass.simpleName
            Timber.w(error, "通用联想表：装载失败，退化为空表（%s）", loadFailure)
            install(GenericAssociationTable.EMPTY, startedAt, ready = false)
            return
        }
        install(loaded, startedAt, ready = !loaded.isEmpty)
        if (loaded.isEmpty) {
            loadFailure = loadFailure ?: "资产缺失或格式不合法，解析结果为空"
            Timber.w("通用联想表：装载结果为空（%s），联想退回用户历史", loadFailure)
        }
    }

    private fun install(table: GenericAssociationTable, startedAt: Long, ready: Boolean) {
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000L
        loadElapsedMs = elapsed
        val callbacks = synchronized(lock) {
            finished = true
            installed = table
            val pending = if (ready) waiters.toList() else emptyList()
            waiters.clear()
            pending
        }
        readyLatch.countDown()
        if (ready) {
            Timber.i(
                "通用联想表：装载完成 %d ms（行数 %d，上下文 %d，精选上下文 %d，常驻 %d B）",
                elapsed, table.gramRowCount, table.contextCount, table.curatedContextCount, table.byteSize,
            )
            callbacks.forEach { callback ->
                runCatching { callback() }.onFailure { error ->
                    Timber.w(error, "通用联想表：装载完成回调失败")
                }
            }
        }
    }
}

/**
 * 进程级通用表入口。
 *
 * 每次重建输入视图都会新建 `CompactCandidateDelegate`，各自持有一个加载器会重复
 * IO；[bind] 保证整个进程只读一次资产。
 */
object GenericAssociationRegistry {
    @Volatile
    private var loader: GenericAssociationLoader? = null

    /** 绑定进程级加载器；已绑定则直接复用 [candidate]，不再读资产。 */
    fun bind(candidate: GenericAssociationLoader): GenericAssociationLoader = synchronized(this) {
        loader ?: candidate.also { loader = it }
    }

    /** 当前快照；尚未加载或加载失败时为 [GenericAssociationTable.EMPTY]。 */
    fun current(): GenericAssociationTable = loader?.current() ?: GenericAssociationTable.EMPTY
}
