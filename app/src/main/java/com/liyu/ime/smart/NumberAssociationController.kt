// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 数字联想（宿主侧）。
 *
 * 出厂主题的数字页把「1」…「0」声明成 `click: { commit: … }`（`liyu-reference.trime.yaml`），
 * 点击走 `commitPanelText` 直提——**不进 Rime 组合**，所以引擎侧的
 * `liyu_number_memory_processor` 永远看不到这些数字。本类补上宿主这一半：
 *
 * 1. **数字串来源**：每次上屏后由宿主读出光标前的真实文本（`InputConnection`），
 *    取末尾连续数字。用真实文本而不是自己累计按键，退格、删除、移动光标、宿主改写
 *    都能自然反映，不会出现「删掉的数字还留在缓冲里」导致的错位补全。
 * 2. **记忆写入**：只把本输入法自己上屏的那一段数字写进记忆库（[typedCount]），
 *    输入框里本来就有的号码不会被当成用户打的号码存下来。
 * 3. **联想输出**：[suggestions] 用记忆库做前缀过滤，最多 [MAX_ASSOCIATIONS] 条，
 *    显示全文（不脱敏），点按只上屏缺少的后缀，已打出的数字不会被重复提交。
 *
 * 纯 Kotlin 计算：不碰 JNI、不碰 UI，[suggestions] 只读本地快照，可以直接单测。
 * 记忆库的读写（`listNumberMemory` / `upsertNumberMemory`）由调用方在 rime job 上完成后
 * 通过 [updateEntries] 与 [record] 的返回值交给本类；上屏入口是
 * [onCommittedText]（读光标前真实文本 + [record]）。
 */
class NumberAssociationController(
    private val settings: () -> Settings = { Settings.fromPrefs() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 一次判定所需的宿主状态；[sensitive] 来自敏感输入框检测。 */
    data class Settings(val enabled: Boolean, val minLength: Int, val sensitive: Boolean) {
        companion object {
            /** 生产取值：总开关、最短长度与敏感框都读宿主当前状态。 */
            fun fromPrefs(): Settings = Settings(
                enabled = NumberMemoryBridge.enabled(),
                minLength = NumberMemoryBridge.minLength(),
                sensitive = OfflinePrivacyPolicy.sensitiveEditor,
            )
        }
    }

    /** 记忆库里的一条数字串；只保留联想与排序需要的字段。 */
    data class Entry(
        val key: String,
        val raw: String,
        val useCount: Int,
        val lastUsed: Long,
    )

    /**
     * 一条联想候选。
     *
     * [display] 是**全文**（脱敏只发生在引擎的 translator 里，宿主这条路径不脱敏）；
     * [commit] 只含当前数字串之外的后缀，直接交给 `commitPanelText` 上屏。
     */
    data class Suggestion(val key: String, val display: String, val commit: String)

    /** 当前数字串：候选来源，也是「已经打了多少位」的判据。 */
    private var digits: String = ""

    /** 本输入法自己上屏的数字个数；[digits] 的末尾 [typedCount] 位属于用户。 */
    private var typedCount: Int = 0

    /** 上一次数字上屏的时间，用来判断「上一条数字串已经结束」。 */
    private var lastDigitAt: Long = 0L

    /**
     * 当前方案是否允许数字联想。
     *
     * T9 方案把同一批数字键当编码用（原生 `SchemaUsesDigitAlphabet` 同一判据），
     * 那里既不能联想、也不能把编码写进记忆库。宿主在方案消息里更新这里。
     */
    @Volatile private var digitSchema: Boolean = true

    /** 记忆库快照；写入方在 rime 线程，读取方在 UI 线程。 */
    @Volatile private var entries: List<Entry> = emptyList()

    @Volatile private var entriesAt: Long = 0L

    @Volatile private var entriesLoaded: Boolean = false

    /**
     * 记录一次上屏。
     *
     * @param beforeCaret 上屏**之后**光标前的真实文本；`null` 表示宿主拿不到（连接不可用），
     *   此时退化为按本次上屏的文本累计。
     * @param committed 本次上屏的文本。
     * @return 本轮数字串结束时该写进记忆库的数字串；`null` 表示不写。
     */
    fun record(beforeCaret: String?, committed: String): String? {
        val state = settings()
        if (!state.enabled || state.sensitive || !digitSchema) {
            reset()
            return null
        }
        val now = clock()
        // 离上一次数字上屏太久：上一条数字串已经结束，它的数字不能被这一次合并进来。
        if (now - lastDigitAt > RUN_IDLE_TIMEOUT_MS) clearRun()
        val digitRun = isDigitRun(committed)
        if (committed.isEmpty()) return null
        if (digitRun) {
            lastDigitAt = now
            val run = beforeCaret?.let(::trailingDigits)
            if (run != null && run.endsWith(committed)) {
                digits = run.takeLast(MAX_DIGITS)
                typedCount = (typedCount + committed.length).coerceAtMost(digits.length)
            } else {
                // 编辑器没给出（或还没反映）这段数字：退回按自己的提交累计。
                digits = (digits + committed).takeLast(MAX_DIGITS)
                typedCount = (typedCount + committed.length).coerceAtMost(digits.length)
            }
            return null
        }
        // 非数字上屏：数字串到此结束，把「确实由本输入法打出」的那一段交回调用方写入。
        val head = beforeCaret?.takeIf { it.endsWith(committed) }?.dropLast(committed.length)
        val run = head?.let(::trailingDigits) ?: digits
        val typed = if (head != null) typedCount.coerceAtMost(run.length) else typedCount
        val ended = run.takeIf { it.length >= state.minLength && typed == it.length }
        clearRun()
        return ended
    }

    /**
     * 当前数字串的联想候选，最多 [limit] 条。
     *
     * 开关关闭、敏感输入框、短于 `min_length`、记忆库为空时都返回空表：宁可不联想，
     * 也不要在密码框里冒出号码。
     */
    fun suggestions(limit: Int = MAX_ASSOCIATIONS): List<Suggestion> {
        val state = settings()
        if (!state.enabled || state.sensitive || !digitSchema) return emptyList()
        val run = digits
        if (run.length < state.minLength) return emptyList()
        val snapshot = entries
        if (snapshot.isEmpty()) return emptyList()
        val ranked = snapshot.sortedWith(
            compareByDescending<Entry> { it.useCount }.thenByDescending { it.lastUsed },
        )
        val out = LinkedHashMap<String, Suggestion>()
        for (entry in ranked) {
            if (out.size >= limit) break
            val suffix = suffixFor(run, entry.key) ?: continue
            out.putIfAbsent(
                entry.key,
                Suggestion(entry.key, entry.raw.ifEmpty { entry.key }, suffix),
            )
        }
        return out.values.toList()
    }

    /** 写入记忆库快照；调用方在读完之后立刻更新，避免每次按键都跨进程取全表。 */
    fun updateEntries(items: List<Entry>) {
        entries = items
        entriesAt = clock()
        entriesLoaded = true
    }

    /** 快照是否已经过期（首次使用或超过 [CACHE_TTL_MS] 时重新读一次库）。 */
    fun needsEntries(): Boolean =
        !entriesLoaded || clock() - entriesAt > CACHE_TTL_MS

    /**
     * 从本地快照里抹掉一条。
     *
     * 「忘记该号码」成功后立刻调用：候选条不必等下一次 `listNumberMemory` 就能少一行，
     * UI 上的变化与用户的操作是同一个动作。
     */
    fun forget(key: String) {
        entries = entries.filterNot { it.key == key }
    }

    /**
     * 方案变了。
     *
     * T9 方案下数字是编码本体（与原生 `SchemaUsesDigitAlphabet` 同一判据），
     * 既不联想也不写库；切走时把残留的数字串丢掉，避免跨方案串味。
     */
    fun onSchema(schemaId: String) {
        digitSchema = tracksSchema(schemaId)
        clearRun()
    }

    /** 当前数字串（测试与诊断用）。 */
    fun currentDigits(): String = digits

    /** 是否正处在一段数字串里；宿主据此避免为普通上屏多做跨进程读取。 */
    fun isActive(): Boolean = digits.isNotEmpty()

    /** 丢掉当前数字串（切输入框、编辑器被外部清空、切方案）。 */
    fun reset() {
        clearRun()
    }

    private fun clearRun() {
        digits = ""
        typedCount = 0
        lastDigitAt = 0L
    }

    companion object {
        /** 同一位置最多给几条联想，与引擎侧 translator 的上限一致。 */
        const val MAX_ASSOCIATIONS = 3

        /** 数字串上限；与原生 `kMaxPrefixBytes` / `kMaxCompositionDigits` 一致。 */
        const val MAX_DIGITS = 32

        /** 数字串的空闲寿命：超过这么久没有新数字上屏就当作已经结束。 */
        const val RUN_IDLE_TIMEOUT_MS = 1500L

        /** 记忆库快照有效期：一次输入里连续打数字不必每次重读全表。 */
        const val CACHE_TTL_MS = 10_000L

        /** 进程内共享实例；串口由主线程写入，快照由 rime 线程写入。 */
        val shared: NumberAssociationController by lazy { NumberAssociationController() }

        /** 全部是数字且非空。 */
        fun isDigitRun(text: String): Boolean =
            text.isNotEmpty() && text.all { it in '0'..'9' }

        /** 文本末尾的连续数字（最多 [MAX_DIGITS] 位）。 */
        fun trailingDigits(text: String): String {
            var index = text.length
            while (index > 0 && text[index - 1] in '0'..'9') index--
            return text.substring(index).takeLast(MAX_DIGITS)
        }

        /**
         * 补全 [key] 还差的后缀；`null` 表示这条不该出现。
         *
         * 前缀已经打完（长度不小于 key）时不再补全。用户手打了 `86` 国家码而记忆库按
         * 归一化规则去掉了它时，用「去掉 86 的前缀」再匹配一次，与原生
         * `NormalizeNumberMemoryKey` 的口径一致。
         */
        fun suffixFor(typed: String, key: String): String? {
            if (typed.isEmpty() || !isDigitRun(typed)) return null
            if (key.startsWith(typed)) return key.substring(typed.length).ifEmpty { null }
            if (typed.length > 2 && typed.startsWith("86") &&
                key.startsWith(typed.substring(2))
            ) {
                return key.substring(typed.length - 2).ifEmpty { null }
            }
            return null
        }

        /**
         * T9 方案下数字是编码本体，不是号码：既不联想也不写库。
         *
         * 与原生 `SchemaUsesDigitAlphabet`（`number_memory_processor.cc`）同一判据。
         */
        fun tracksSchema(schemaId: String): Boolean = !schemaId.contains("t9")

        /**
         * 上屏后的宿主入口：读光标前的真实文本，喂给 [shared]。
         *
         * 调用方只在 `commitTextWithResult` 成功之后调它一次，返回值是「本轮数字串结束、
         * 应该写进记忆库」的数字串（`null` 表示不写）。只有可能牵涉数字串时才会多一次
         * `getTextBeforeCursor`，普通汉字上屏不付这个代价。
         */
        fun onCommittedText(
            connection: android.view.inputmethod.InputConnection?,
            committed: String,
        ): String? {
            if (committed.isEmpty()) return null
            val controller = shared
            if (!isDigitRun(committed) && !controller.isActive()) return null
            val before = runCatching {
                connection?.getTextBeforeCursor(MAX_DIGITS, 0)?.toString()
            }.getOrNull()
            return controller.record(before, committed)
        }
    }
}
