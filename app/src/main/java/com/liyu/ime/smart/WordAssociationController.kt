// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.data.prefs.WordAssociationPrefs
import com.liyu.ime.candidates.CandidateForgetting
import timber.log.Timber

/**
 * 本地自学习二元联想（词联想）。
 *
 * 只记录**用户自己上屏的相邻两个词**：上屏「今天」再上屏「天气」，就把
 * `今天 → 天气` 共现次数 +1；下次再上屏「今天」时，候选条给出「天气」等后续词。
 * 纯 Kotlin、纯本机：不依赖模型文件、不联网、不上传，也不碰 Room。
 *
 * 与数字联想（[NumberAssociationController]）同一套宿主模式：
 * - 实例入口是 [onCommittedText]（`commitTextWithResult` 成功后调一次）；
 * - 「上一个词」不是自己累计按键，而是用**上屏后的真实文本**校验邻接
 *   （[record] 的 `beforeCaret`）：编辑器里光标前不是上一个词就说明用户移动过
 *   光标、换过输入框或被宿主改写，链自然断开，不需要监听每一次选区变化；
 * - 门控缺一不可：敏感输入框、总开关关闭、T9 方案、纯数字上下文 → 不记录也不出候选。
 *
 * 排序是 `count × 2^(-Δdays / 7)`（半衰期 7 天，与数字记忆的引擎侧打分同口径），
 * 次数相同则最近用过的在前，最多 [MAX_ASSOCIATIONS] 条。
 *
 * 持久化由 [WordAssociationStore] 负责，写在
 * `<externalFilesDir>/rime/word-association.tsv`（不是 shared_prefs / databases）。
 * 写入在单线程上**立即**开始，整表覆盖 + 临时文件 rename；单测里注入同步调度即可
 * 直接断言文件内容。
 */
class WordAssociationController(
    private val settings: () -> Settings = { Settings.fromPrefs() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val store: WordAssociationStore? = null,
    private val persist: ((() -> Unit) -> Unit) = { task -> task() },
) {
    /**
     * 一次判定所需的宿主状态。
     *
     * [expireDays] 与 [limit] 只在记录/淘汰时使用，[minCount] 只用于「够不够格当候选」。
     * 敏感框与开关在这里合并成一个不可拆的与门，避免某个调用点漏判。
     */
    data class Settings(
        val enabled: Boolean,
        val limit: Int,
        val expireDays: Int,
        val minCount: Int,
        val sensitive: Boolean,
    ) {
        companion object {
            val DEFAULTS = Settings(
                enabled = true,
                limit = WordAssociationController.DEFAULT_LIMIT,
                expireDays = WordAssociationController.DEFAULT_EXPIRE_DAYS,
                minCount = WordAssociationController.DEFAULT_MIN_COUNT,
                sensitive = false,
            )

            /** 生产取值：开关、上限、过期天数、最小共现次数与敏感框都读宿主当前状态。 */
            fun fromPrefs(): Settings = runCatching {
                val prefs = WordAssociationPrefs.from(com.liyu.util.appContext)
                Settings(
                    enabled = prefs.enabled.getValue(),
                    limit = prefs.limit.getValue(),
                    expireDays = prefs.expireDays.getValue(),
                    minCount = prefs.minCount.getValue(),
                    sensitive = OfflinePrivacyPolicy.sensitiveEditor,
                )
            }.getOrDefault(DEFAULTS)
        }
    }

    /** 一条共现记录：上一次上屏的 [from] 与这一次的 [to]。 */
    data class Entry(
        val from: String,
        val to: String,
        val count: Int,
        val lastUsed: Long,
    ) {
        val key: String get() = WordAssociationController.keyOf(from, to)
    }

    /** 一条联想候选；点按就是把 [text] 交给 `commitText`。 */
    data class Suggestion(val from: String, val text: String)

    private val lock = Any()

    /** 全表；键是 `from\u0001to`，词里不可能出现该字符（控制字符已在入口排除）。 */
    private val rows = LinkedHashMap<String, Entry>()

    /** 上一次成功上屏的词；`null` 表示链已经断开。 */
    private var previous: String? = null

    /** 上一次可记录上屏的时间；用来判断「超过 N 秒没上屏」。 */
    private var lastCommitAt: Long = 0L

    /** 表是否已经从文件读进来（首次读写时懒加载）。 */
    @Volatile private var loaded = false

    /** 是否有一次整表写入在排队或进行中；用来合并连续上屏的多次改动。 */
    private var persistScheduled = false

    /** 排队之后又发生了新的改动；这一轮写完要再补一轮，保证最后一次改动落盘。 */
    private var persistDirty = false

    /**
     * 当前方案是否允许词联想。
     *
     * T9 方案把数字键当编码用、单键上屏多，共现噪声大于收益；与数字联想同一判据
     * （[NumberAssociationController.tracksSchema]），在方案消息里更新。
     */
    @Volatile private var schemaAllows: Boolean = true

    /**
     * 记录一次上屏，返回是否写入了新的共现。
     *
     * @param beforeCaret 上屏**之后**光标前的真实文本；`null` 表示宿主拿不到
     *   （连接不可用，或上一次上屏之后链已经断开），此时只按时间判断邻接。
     * @param committed 本次上屏的文本。
     */
    fun record(beforeCaret: String?, committed: String): Boolean {
        val state = settings()
        if (!state.enabled || state.sensitive || !schemaAllows) {
            reset()
            return false
        }
        val word = normalizedWord(committed)
        if (word == null) {
            // 标点、纯数字（归数字联想）、超长、含控制字符或空白：不算词，链到此结束。
            reset()
            return false
        }
        val now = clock()
        loadIfNeeded()
        synchronized(lock) {
            var prev = previous
            if (prev != null && now - lastCommitAt > IDLE_TIMEOUT_MS) prev = null
            if (prev != null && beforeCaret != null) {
                val head = beforeCaret.takeIf { it.endsWith(committed) }?.dropLast(committed.length)
                // 光标前不是上一个词：用户移动过光标、换过输入框或宿主改写过文本。
                if (head == null || !head.endsWith(prev)) prev = null
            }
            var written = false
            if (prev != null) {
                val key = keyOf(prev, word)
                val existing = rows[key]
                rows[key] = if (existing == null) {
                    Entry(prev, word, 1, now)
                } else {
                    existing.copy(count = existing.count + 1, lastUsed = now)
                }
                written = true
                prune(state, now)
                persistSoon()
            }
            previous = word
            lastCommitAt = now
            return written
        }
    }

    /**
     * 以「上一个词」为前缀的后续候选，最多 [limit] 条。
     *
     * 开关关闭、敏感输入框、T9 方案、链已断开或已超过 [IDLE_TIMEOUT_MS] 时都返回空表：
     * 宁可不出联想，也不要在密码框里冒出刚打过的词。
     */
    fun suggestions(limit: Int = MAX_ASSOCIATIONS): List<Suggestion> {
        val state = settings()
        if (!state.enabled || state.sensitive || !schemaAllows) return emptyList()
        val now = clock()
        loadIfNeeded()
        synchronized(lock) {
            val prev = previous ?: return emptyList()
            if (now - lastCommitAt > IDLE_TIMEOUT_MS) return emptyList()
            val expireBefore = now - state.expireDays.coerceAtLeast(1) * DAY_MS
            val minCount = state.minCount.coerceAtLeast(1)
            return rows.values
                .asSequence()
                .filter { it.from == prev }
                .filter { it.count >= minCount }
                .filter { it.lastUsed >= expireBefore }
                .map { it to score(it, now) }
                .sortedWith(
                    compareByDescending<Pair<Entry, Double>> { it.second }
                        .thenByDescending { it.first.count }
                        .thenByDescending { it.first.lastUsed }
                        .thenBy { it.first.to },
                )
                .take(limit.coerceAtLeast(1))
                .map { Suggestion(it.first.from, it.first.to) }
                .toList()
        }
    }

    /**
     * 删掉一条共现（长按「忘记该联想」）。
     *
     * 只动本地表；写回文件走同一条延迟队列。[to] 必须与候选行的文本一致，
     * 否则说明候选已经被换掉，删除无效，调用方据此提示失败。
     */
    fun forget(from: String, to: String): Boolean {
        loadIfNeeded()
        val removed = synchronized(lock) {
            rows.remove(keyOf(from, to)) != null
        }
        if (removed) persistSoon()
        return removed
    }

    /** 清空全部共现（设置页「清除已学联想」）。 */
    fun clear() {
        loadIfNeeded()
        val had = synchronized(lock) {
            val had = rows.isNotEmpty()
            rows.clear()
            previous = null
            lastCommitAt = 0L
            had
        }
        if (had) persistSoon()
    }

    /** 断开链：切输入框、编辑器被外部清空、上屏被取消。 */
    fun reset() {
        synchronized(lock) {
            previous = null
            lastCommitAt = 0L
        }
    }

    /**
     * 方案变了。
     *
     * T9 方案（[tracksSchema] 为 false）不记录也不联想；切走时把残留的链丢掉，
     * 避免跨方案串味。
     */
    fun onSchema(schemaId: String) {
        schemaAllows = tracksSchema(schemaId)
        reset()
    }

    /** 是否需要宿主读一次光标前的文本：只有链还活着时读，普通首次上屏不付这个代价。 */
    fun needsCaretCheck(): Boolean = synchronized(lock) {
        previous != null && clock() - lastCommitAt <= IDLE_TIMEOUT_MS
    }

    /** 当前「上一个词」（测试与诊断用）。 */
    fun currentPrevious(): String? = synchronized(lock) { previous }

    /**
     * 当前联想上下文：**允许联想时**才返回上一个词，否则 `null`。
     *
     * [suggestions] 内部的门控（开关、敏感输入框、T9 方案、空闲超时）同样是
     * 「能不能联想」的判据；融合层要先拿到上下文再决定走通用源还是纯用户历史，
     * 所以把这一半单独暴露出来，避免调用方重复判一遍条件、判漏一个。
     */
    fun activeContext(): String? {
        val state = settings()
        if (!state.enabled || state.sensitive || !schemaAllows) return null
        val now = clock()
        return synchronized(lock) {
            val prev = previous
            if (prev == null || now - lastCommitAt > IDLE_TIMEOUT_MS) null else prev
        }
    }

    /**
     * 融合排序需要的只读证据：`from` 的后续词、全表最大共现次数与全表对数。
     *
     * 一次遍历同时给出三样东西，避免 [GenericAssociationStore] 为了归一化再去
     * 拷贝整张表。门控与 [suggestions] 一致（关掉 / 敏感框 / T9 / 空闲超时都返回
     * [GenericAssociationStore.UserEvidence.EMPTY]），所以融合层不需要再判一遍。
     *
     * `pairs` 按本类自己的分数（次数 × 时间衰减）降序，同分时融合排序保持这个次序。
     */
    fun evidenceFor(from: String): GenericAssociationStore.UserEvidence {
        val state = settings()
        if (!state.enabled || state.sensitive || !schemaAllows) {
            return GenericAssociationStore.UserEvidence.EMPTY
        }
        val now = clock()
        loadIfNeeded()
        return synchronized(lock) {
            if (now - lastCommitAt > IDLE_TIMEOUT_MS) return@synchronized GenericAssociationStore.UserEvidence.EMPTY
            val expireBefore = now - state.expireDays.coerceAtLeast(1) * DAY_MS
            val minCount = state.minCount.coerceAtLeast(1)
            var maxCount = 0
            val live = ArrayList<Entry>(rows.size / 4 + 4)
            rows.values.forEach { entry ->
                if (entry.lastUsed < expireBefore) return@forEach
                if (entry.count > maxCount) maxCount = entry.count
                if (entry.from == from && entry.count >= minCount) live += entry
            }
            live.sortWith(
                compareByDescending<Entry> { score(it, now) }
                    .thenByDescending { it.count }
                    .thenByDescending { it.lastUsed }
                    .thenBy { it.to },
            )
            GenericAssociationStore.UserEvidence(
                pairs = live.map { it.to to it.count },
                maxCount = maxCount,
                pairCount = rows.size,
            )
        }
    }

    /** 表里的共现条数（测试与诊断用）。 */
    fun entryCount(): Int {
        loadIfNeeded()
        return synchronized(lock) { rows.size }
    }

    /** 表的只读快照；写入方在后台线程取这一份，不直接碰 [rows]。 */
    fun snapshot(): List<Entry> = synchronized(lock) { rows.values.toList() }

    private fun prune(state: Settings, now: Long) {
        val expireBefore = now - state.expireDays.coerceAtLeast(1) * DAY_MS
        rows.values.removeAll { it.lastUsed < expireBefore }
        val limit = state.limit.coerceAtLeast(1)
        if (rows.size <= limit) return
        // 超上限：按同一套分数从低到高淘汰最久未用且分数最低的。
        val victims = rows.values
            .sortedWith(
                compareBy<Entry> { score(it, now) }
                    .thenBy { it.lastUsed }
                    .thenBy { it.key },
            )
            .take(rows.size - limit)
        victims.forEach { rows.remove(it.key) }
    }

    private fun loadIfNeeded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            loaded = true
            val items = store?.load().orEmpty()
            items.forEach { rows[it.key] = it }
            // 文件里的条目不是「刚刚上屏」的，开机后第一次联想必须等新的上屏。
            previous = null
            lastCommitAt = 0L
            if (items.isNotEmpty()) prune(settingsOrDefaults(), clock())
        }
    }

    private fun settingsOrDefaults(): Settings = runCatching { settings() }.getOrDefault(Settings.DEFAULTS)

    /**
     * 把当前表排进写队列。
     *
     * 同一时间只跑一轮写入：连续上屏的十几次改动合并成整表写入，期间的新改动在
     * 这一轮结束后再补一次，所以**最后一次改动一定会落盘**。写入在单线程调度器上
     * 立刻开始（不再延迟 1 秒）：旧实现要等 1 s 才写，进程在这 1 s 内被系统杀掉就
     * 丢掉刚学到的一对词。临时文件 + rename 保证中途被杀不会留下半个文件。
     * 写失败只记日志、不影响本次联想的正确性，下一次上屏会重试。
     */
    private fun persistSoon() {
        val target = store ?: return
        synchronized(lock) {
            persistDirty = true
            if (persistScheduled) return
            persistScheduled = true
        }
        persist { flushTo(target) }
    }

    /** 写一轮；期间又有改动就再写一轮，直到没有新改动为止。 */
    private fun flushTo(target: WordAssociationStore) {
        while (true) {
            val batch = synchronized(lock) {
                persistDirty = false
                rows.values.toList()
            }
            val saved = runCatching { target.save(batch) }.getOrElse { error ->
                Timber.w(error, "词联想：写入 %s 失败", target.path)
                false
            }
            if (!saved) Timber.w("词联想：写入 %s 未成功，下次上屏重试", target.path)
            val again = synchronized(lock) {
                if (saved && persistDirty) {
                    true
                } else {
                    persistScheduled = false
                    persistDirty = false
                    false
                }
            }
            if (!again) return
        }
    }

    companion object {
        /** 同一位置最多给几条联想，与数字联想一致。 */
        const val MAX_ASSOCIATIONS = 3

        /** 一个词的最大长度（UTF-16 单元）：整句上屏也算一个词，但不收长篇。 */
        const val MAX_WORD_LENGTH = 32

        /** 上屏间隔超过这么久就认为「不是连着打的」，链断开。 */
        const val IDLE_TIMEOUT_MS = 30_000L

        /** 打分半衰期：7 天没用同一对词，权重减半。 */
        const val HALF_LIFE_DAYS = 7.0

        const val DEFAULT_LIMIT = 5000
        const val DEFAULT_EXPIRE_DAYS = 30
        const val DEFAULT_MIN_COUNT = 1

        const val FILE_NAME = "word-association.tsv"

        private const val DAY_MS = 24L * 60L * 60L * 1000L

        /** 键分隔符：控制字符，任何可存的词都不会包含它。 */
        private const val KEY_SEPARATOR = '\u0001'

        /**
         * 进程内共享实例。
         *
         * 写入方在输入路径（主线程），读取方在候选条渲染（主线程），持久化在单线程
         * 调度器上；三者只用 [lock] 与不可变快照交换数据。
         */
        val shared: WordAssociationController by lazy {
            val file = runCatching { java.io.File(com.liyu.core.data.DataManager.userDataDir, FILE_NAME) }.getOrNull()
            if (file != null) Timber.d("词联想存储：%s", file.absolutePath)
            WordAssociationController(
                store = file?.let { WordAssociationStore(it) },
                persist = { task -> schedulePersist(task) },
            )
        }

        /**
         * 持久化调度：单线程 + 立即执行。
         *
         * 单线程保证两次写入不会交叉；不加延迟是因为 1 s 的合并窗口会让「刚学一对词
         * 就被杀进程」丢掉这条记录。写入是整表覆盖（上限 5000 行，几十到几百 KB），
         * 由 [flushTo] 把同一批连续改动合并成一轮，代价可接受。
         * 线程是 daemon，进程退出时不会因为它挂住收尾。
         */
        private val storeWriter: java.util.concurrent.ScheduledThreadPoolExecutor by lazy {
            java.util.concurrent.ScheduledThreadPoolExecutor(1) { runnable ->
                Thread(runnable, "word-association-store").apply { isDaemon = true }
            }
        }

        private fun schedulePersist(task: () -> Unit) {
            runCatching { storeWriter.execute(Runnable { task() }) }.onFailure { error ->
                Timber.w(error, "词联想：写队列不可用")
            }
        }

        /** 上屏后的宿主入口：读光标前的真实文本，喂给 [shared]。 */
        fun onCommittedText(
            connection: android.view.inputmethod.InputConnection?,
            committed: String,
        ): Boolean {
            if (committed.isEmpty()) return false
            val controller = shared
            // 只有可能连成 bigram 时才付这一次跨进程读取；第一句的第一个词不读。
            val before = if (controller.needsCaretCheck()) {
                runCatching { connection?.getTextBeforeCursor(MAX_WORD_LENGTH * 2, 0)?.toString() }.getOrNull()
            } else {
                null
            }
            return controller.record(before, committed)
        }

        /** 键 `from\u0001to`。 */
        fun keyOf(from: String, to: String): String = from + KEY_SEPARATOR + to

        /**
         * 一次上屏的文本能否当成一个词。
         *
         * 去掉首尾空白后：1–32 个 UTF-16 单元、不含换行/制表符等控制字符、不是纯数字
         * （数字归数字联想）、不是纯标点（[CandidateForgetting.isPunctuationOnly] 同一判据）。
         */
        fun normalizedWord(committed: String): String? {
            val word = committed.trim()
            if (!isStorable(word)) return null
            if (word.all { it in '0'..'9' }) return null
            if (CandidateForgetting.isPunctuationOnly(word)) return null
            return word
        }

        /** 长度 1–[MAX_WORD_LENGTH] 且不含控制字符（换行、TAB、NUL…）。 */
        fun isStorable(word: String): Boolean {
            if (word.isEmpty() || word.length > MAX_WORD_LENGTH) return false
            return word.none { it.isISOControl() }
        }

        /**
         * 当前方案是否允许词联想。
         *
         * 与 [NumberAssociationController.tracksSchema] 同一判据：T9 方案把数字键当
         * 编码、单键上屏极多，共现表只会被按键噪声撑满，本版不启用。
         */
        fun tracksSchema(schemaId: String): Boolean = !schemaId.contains("t9")

        /** `count × 2^(-Δdays / 7)`：次数越高、越近用过，排得越前。 */
        fun score(entry: Entry, now: Long): Double {
            val days = (now - entry.lastUsed).coerceAtLeast(0L).toDouble() / DAY_MS
            return entry.count * Math.pow(2.0, -days / HALF_LIFE_DAYS)
        }
    }
}
