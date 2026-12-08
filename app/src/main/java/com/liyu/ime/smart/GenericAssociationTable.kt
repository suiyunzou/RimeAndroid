// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import kotlin.math.ln

/**
 * 通用后续词表：把随包 `assets/association/gram-pairs.tsv`（以及可选的
 * `curated-pairs.tsv`）读成「上下文 → 后续词」的紧凑内存结构。
 *
 * ## 为什么不是 `Map<String, List<Row>>`
 *
 * 表可以到 3 MB、十几万个上下文；用 `HashMap` + 每条一个 `String`/`Entry` 对象
 * 在 Dalvik/ART 上会膨胀到几十 MB（一个 2 字 `String` 头就有 40 B 上下）。这里把
 * 整份 TSV 原样留在**一个 `ByteArray`** 里，另加一份「每个上下文的行首偏移」
 * （`IntArray`，每上下文 4 B），查询时二分定位、就地解析。3 MB 的表常驻约
 * 3 MB + 0.4 MB，见 [byteSize]。
 *
 * ## 文件契约（生成侧 `scripts/association/extract-gram-pairs.py` 保证）
 *
 * * UTF-8、LF 换行；
 * * 第一行是表头 `context<TAB>next<TAB>count`（`#` 开头的行同样跳过）；
 * * **按 context 的 UTF-8 字节序严格升序**（二分查找的前提）。解析时会验证，
 *   一旦发现逆序就整张表作废（[isEmpty] 为 true）——宁可不出通用联想，也不能
 *   因为文件被手改过就返回**别的上下文**的后续词；
 * * 同一 context 内按生成时的优先级排列（覆盖度、词频），本类保持该顺序。
 *
 * ## 排序键
 *
 * `count` 是生成侧的「覆盖度」：反射到同一个 (context, next) 的不同键有多少条。
 * 运行时把它压到 0..1：[Entry.score] = `ln(1+count) / ln(1+maxCount)`，与
 * [GenericAssociationStore] 的用户历史归一化同一口径。
 *
 * ## 两个来源分开记账
 *
 * [Entry.fromGram] 区分「挖掘表」与「人工精选表」：[GenericAssociationStore] 用它在
 * **同一个上下文内**分档——挖掘数据够硬时挖掘表为主，精选只补空位与同分 tie-break；
 * 挖掘数据太弱或没有这个上下文时精选才是主力。同一个词两张表都有时**保留挖掘分**、
 * 另记 `alsoCurated`：精选只能加分佐证，不能把 `中国→经济` 抬到 `第一` 前面。
 */
class GenericAssociationTable private constructor(
    private val blob: ByteArray,
    private val bodyStart: Int,
    private val lineStarts: IntArray,
    private val curated: Map<String, List<Entry>>,
    private val maxCount: Int,
    private val gramRows: Int,
    /** 二进制索引里每个上下文的 UTF-8 字节数；TSV 模式为空数组。 */
    private val contextLens: IntArray = IntArray(0),
) {
    /** 装的是预编译索引（`gram-pairs.bin`）而不是 TSV。 */
    private val binary: Boolean get() = contextLens.isNotEmpty()

    /**
     * 一条后续词；[score] 已经归一化到 0..1。
     *
     * [fromGram] 为 true 表示这行来自挖掘表（`gram-pairs.tsv`）；[gramScore] 始终是
     * **挖掘分**（精选行为 0），供上层在挖掘档说了算时忽略 [score] 里被精选抬高过
     * 的那部分；[alsoCurated] 表示两张表都有这个词。
     */
    data class Entry(
        val text: String,
        val score: Double,
        val fromGram: Boolean,
        val alsoCurated: Boolean = false,
        val gramScore: Double = 0.0,
    )

    /** 通用表里的上下文条数（诊断与体积核算用）。 */
    val contextCount: Int get() = lineStarts.size

    /** 挖掘表的数据行数（诊断用；生成侧统计是 192,003 行）。 */
    val gramRowCount: Int get() = gramRows

    /** 精选表里的上下文条数。 */
    val curatedContextCount: Int get() = curated.size

    /** 两张表都为空：调用方据此跳过整条通用联想分支。 */
    val isEmpty: Boolean get() = lineStarts.isEmpty() && curated.isEmpty()

    /** 常驻内存的粗算（字节）：正文 + 偏移表 + 精选表条目的固定开销。 */
    val byteSize: Int
        get() = blob.size + lineStarts.size * 4 + curated.values.sumOf { rows -> rows.size * ESTIMATED_ENTRY_BYTES }

    /**
     * 查一个上下文的后续词，按 [Entry.score] 降序（同分保持文件顺序）。
     *
     * 上下文按**整串**匹配：表里的 context 是 1–4 个汉字，上屏一个更长的词
     * （例如「我们一起去」）不会命中，也不会退化成按末两字查——那会把「一起去」
     * 的后续词错配成「去」的，宁可不给。
     */
    fun lookup(context: String): List<Entry> {
        if (context.isEmpty()) return emptyList()
        val gramRows = if (lineStarts.isEmpty()) emptyList() else findGramRows(context)
        val curatedRows = curated[context].orEmpty()
        if (curatedRows.isEmpty()) return gramRows
        if (gramRows.isEmpty()) return curatedRows
        // 两个来源都命中：score 取两者较高（精选可能更高），gramScore 单独记挖掘分，
        // 让上层在「挖掘档说了算」时用它；alsoCurated 供同分 tie-break。
        val merged = LinkedHashMap<String, Entry>(gramRows.size + curatedRows.size)
        gramRows.forEach { merged[it.text] = it }
        curatedRows.forEach { row ->
            val old = merged[row.text]
            merged[row.text] = if (old == null) {
                row
            } else {
                old.copy(score = maxOf(old.score, row.score), alsoCurated = true)
            }
        }
        // 同分时精选佐证优先；sortedWith 稳定，其余保持文件顺序。
        return merged.values.sortedWith(
            compareByDescending<Entry> { it.score }.thenByDescending { it.alsoCurated },
        )
    }

    private fun findGramRows(context: String): List<Entry> {
        val query = context.toByteArray(Charsets.UTF_8)
        var low = 0
        var high = lineStarts.size - 1
        var hit = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val cmp = compareContextAt(lineStarts[mid], query)
            when {
                cmp == 0 -> {
                    hit = mid
                    break
                }
                cmp < 0 -> low = mid + 1
                else -> high = mid - 1
            }
        }
        if (hit < 0) return emptyList()
        val start = if (binary) lineStarts[hit] + contextLens[hit] + 1 else lineStarts[hit]
        val end = if (hit + 1 < lineStarts.size) lineStarts[hit + 1] else blob.size
        val rows = LinkedHashMap<String, Entry>(MAX_ROWS_PER_CONTEXT)
        var p = start
        while (p < end) {
            var lineEnd = p
            while (lineEnd < end && blob[lineEnd] != NL) lineEnd++
            // 二进制索引把 context 只写一次，行里只剩 `next<TAB>count`。
            val entry = if (binary) parseNextRow(p, lineEnd) else parseRow(p, lineEnd)
            if (entry != null) {
                val old = rows[entry.text]
                // 同一 (context, next) 出现两次（手改过的表）时取高分那份。
                if (old == null || entry.score > old.score) rows[entry.text] = entry
            }
            p = lineEnd + 1
        }
        // 文件内本身按优先级排列，sortedByDescending 稳定，同分即保持文件顺序。
        return if (rows.size <= 1) rows.values.toList() else rows.values.sortedByDescending { it.score }
    }

    /** 比较 [offset] 起的 context 与 [query]；-1/0/1 与字节序一致。 */
    private fun compareContextAt(offset: Int, query: ByteArray): Int {
        var i = 0
        var p = offset
        while (p < blob.size) {
            val b = blob[p]
            if (b == TAB || b == NL) break
            if (i >= query.size) return 1
            val diff = (b.toInt() and 0xFF) - (query[i].toInt() and 0xFF)
            if (diff != 0) return if (diff < 0) -1 else 1
            i++
            p++
        }
        return if (i == query.size) 0 else -1
    }

    /** 解析 `[start, lineEnd)` 上的一行 `context<TAB>next<TAB>count`；坏行返回 `null`。 */
    private fun parseRow(start: Int, lineEnd: Int): Entry? {
        var tab1 = -1
        var tab2 = -1
        var p = start
        while (p < lineEnd) {
            if (blob[p] == TAB) {
                if (tab1 < 0) {
                    tab1 = p
                } else if (tab2 < 0) {
                    tab2 = p
                }
            }
            p++
        }
        if (tab1 <= start || tab2 <= tab1 + 1) return null
        val count = parsePositiveInt(tab2 + 1, lineEnd) ?: return null
        val text = String(blob, tab1 + 1, tab2 - tab1 - 1, Charsets.UTF_8)
        if (text.isEmpty()) return null
        val score = normalize(count)
        return Entry(text, score, fromGram = true, gramScore = score)
    }

    /** 二进制索引的行：`next<TAB>count`（context 只在块首出现一次）。 */
    private fun parseNextRow(start: Int, lineEnd: Int): Entry? {
        var tab = start
        while (tab < lineEnd && blob[tab] != TAB) tab++
        if (tab <= start || tab >= lineEnd) return null
        val count = parsePositiveInt(tab + 1, lineEnd) ?: return null
        val text = String(blob, start, tab - start, Charsets.UTF_8)
        if (text.isEmpty()) return null
        val score = normalize(count)
        return Entry(text, score, fromGram = true, gramScore = score)
    }

    private fun parsePositiveInt(start: Int, end: Int): Int? {
        if (start >= end) return null
        var value = 0L
        for (i in start until end) {
            val c = blob[i].toInt() and 0xFF
            if (c < '0'.code || c > '9'.code) return null
            value = value * 10 + (c - '0'.code)
            if (value > Int.MAX_VALUE) return null
        }
        return if (value > 0) value.toInt() else null
    }

    private fun normalize(count: Int): Double {
        if (maxCount <= 0) return 0.0
        return ln(1.0 + count) / ln(1.0 + maxCount)
    }

    companion object {
        /** 资产未读或读失败时的安全值：整条通用联想分支静默关闭。 */
        val EMPTY = GenericAssociationTable(ByteArray(0), 0, IntArray(0), emptyMap(), 0, 0)

        /** 单个上下文最多接受几行（生成侧上限是 8，多出来的当脏数据丢掉）。 */
        const val MAX_ROWS_PER_CONTEXT = 8

        /** 读取上限：生成侧把表控制在 3 MB，留一倍余量给人工调整过的表。 */
        const val MAX_BLOB_BYTES = 6 * 1024 * 1024

        /** 精选表单条 Entry 的粗估开销（String + Entry 对象 + 列表槽位）。 */
        private const val ESTIMATED_ENTRY_BYTES = 96

        /** 偏移表的初始容量；随包表有 68,001 个上下文，扩容 4 次即可覆盖。 */
        private const val INITIAL_CONTEXT_CAPACITY = 4096

        private const val TAB = '\t'.code.toByte()
        private const val NL = '\n'.code.toByte()
        private const val HEADER_PREFIX = "context"

        /**
         * 解析两张表。[gram] 可为 `null`（资产缺失）；[curated] 同样可缺省。
         *
         * [gram] 是预编译索引（`gram-pairs.bin`，magic `GAB1`）时只校验头部与偏移表，
         * 不做任何逐行扫描；否则按 TSV 建索引。两条路径产出的查询结果完全一致。
         *
         * 任何结构性问题都只会让**这张**表退化：gram 读不懂就只剩精选表，反之亦然。
         */
        fun parse(gram: ByteArray?, curated: ByteArray?): GenericAssociationTable {
            val curatedRows = parseCurated(curated)
            if (gram == null || gram.isEmpty() || gram.size > MAX_BLOB_BYTES) {
                return GenericAssociationTable(ByteArray(0), 0, IntArray(0), curatedRows, 0, 0)
            }
            if (isBinary(gram)) {
                return parseBinary(gram, curatedRows)
                    ?: GenericAssociationTable(ByteArray(0), 0, IntArray(0), curatedRows, 0, 0)
            }
            val body = skipHeader(gram)
            val index = indexContexts(gram, body) ?: return GenericAssociationTable(
                ByteArray(0), 0, IntArray(0), curatedRows, 0, 0,
            )
            return GenericAssociationTable(
                gram, body, index.starts, curatedRows, index.maxCount, index.rows,
            )
        }

        /** 头部 magic：预编译索引的识别位。 */
        private val BINARY_MAGIC = byteArrayOf('G'.code.toByte(), 'A'.code.toByte(), 'B'.code.toByte(), '1'.code.toByte())

        /** 索引版本；格式有变时旧资产会整张作废，回落到 TSV。 */
        private const val BINARY_VERSION = 1

        private const val BINARY_HEADER_BYTES = 32
        private const val BINARY_INDEX_ENTRY_BYTES = 8

        private fun isBinary(data: ByteArray): Boolean {
            if (data.size < BINARY_HEADER_BYTES) return false
            for (i in BINARY_MAGIC.indices) if (data[i] != BINARY_MAGIC[i]) return false
            return true
        }

        /** 小端 u32；越界返回 -1（调用方按非法头部处理）。 */
        private fun intAt(data: ByteArray, offset: Int): Int {
            if (offset < 0 || offset + 4 > data.size) return -1
            return (data[offset].toInt() and 0xFF) or
                ((data[offset + 1].toInt() and 0xFF) shl 8) or
                ((data[offset + 2].toInt() and 0xFF) shl 16) or
                ((data[offset + 3].toInt() and 0xFF) shl 24)
        }

        /**
         * 读预编译索引：只做头部校验 + 偏移表拷贝（68 k 个 Int，几毫秒），
         * 不再扫 300 万字节、也不再切 19 万行。偏移表由生成脚本保证按 UTF-8 升序，
         * 这里只校验偏移单调、块区间不越界。
         */
        private fun parseBinary(
            data: ByteArray,
            curatedRows: Map<String, List<Entry>>,
        ): GenericAssociationTable? {
            if (intAt(data, 4) != BINARY_VERSION) return null
            val contexts = intAt(data, 8)
            val rows = intAt(data, 12)
            val maxCount = intAt(data, 16)
            val indexStart = intAt(data, 20)
            val blobStart = intAt(data, 24)
            val blobBytes = intAt(data, 28)
            if (contexts <= 0 || rows <= 0 || maxCount <= 0) return null
            if (contexts > MAX_BLOB_BYTES / BINARY_INDEX_ENTRY_BYTES) return null
            if (indexStart != BINARY_HEADER_BYTES) return null
            if (blobStart != BINARY_HEADER_BYTES + contexts * BINARY_INDEX_ENTRY_BYTES) return null
            if (blobStart > data.size || blobBytes != data.size - blobStart) return null
            val starts = IntArray(contexts)
            val lens = IntArray(contexts)
            var previousEnd = -1
            for (i in 0 until contexts) {
                val at = indexStart + i * BINARY_INDEX_ENTRY_BYTES
                val offset = intAt(data, at)
                val length = intAt(data, at + 4)
                if (offset < 0 || length <= 0 || length > 64) return null
                val start = blobStart + offset
                if (start + length > data.size) return null
                if (previousEnd >= 0 && start < previousEnd) return null
                starts[i] = start
                lens[i] = length
                previousEnd = start + length
            }
            return GenericAssociationTable(data, blobStart, starts, curatedRows, maxCount, rows, lens)
        }

        /** 跳过表头（`context...` 与 `#` 注释行）；返回第一条数据行的偏移。 */
        private fun skipHeader(gram: ByteArray): Int {
            var p = 0
            while (p < gram.size) {
                var end = p
                while (end < gram.size && gram[end] != NL) end++
                if (end == p) {
                    p = end + 1
                    continue
                }
                val first = gram[p].toInt().toChar()
                if (first == '#' || gram[p] == NL.toByte()) {
                    p = end + 1
                    continue
                }
                if (isHeaderLine(gram, p, end)) {
                    p = end + 1
                    continue
                }
                return p
            }
            return gram.size
        }

        private fun isHeaderLine(gram: ByteArray, start: Int, end: Int): Boolean {
            val prefix = HEADER_PREFIX.toByteArray(Charsets.UTF_8)
            if (end - start < prefix.size) return false
            for (i in prefix.indices) {
                if (gram[start + i] != prefix[i]) return false
            }
            // `context` 后面必须紧跟 TAB，避免把以 context 开头的词条当成表头。
            return end > start + prefix.size && gram[start + prefix.size] == TAB
        }

        /**
         * 一趟扫描完成三件事：建立「每个 context 的行首偏移」、统计行数、找最大 count。
         *
         * 原实现要分别扫 2–3 遍（数上下文 / 填偏移 / 找最大值），3 MB 表在 ART 上
         * 冷启动时这部分是纯 CPU；合成一趟后首词联想前的装载时间显著下降。
         * 逆序（文件不满足契约）时返回 `null`，整张表作废。
         */
        private fun indexContexts(gram: ByteArray, body: Int): GramIndex? {
            var starts = IntArray(INITIAL_CONTEXT_CAPACITY)
            var index = 0
            var rows = 0
            var best = 0
            var p = body
            var previousStart = -1
            var previousEnd = -1
            while (p < gram.size) {
                var end = p
                while (end < gram.size && gram[end] != NL) end++
                if (end > p) {
                    var tab = p
                    while (tab < end && gram[tab] != TAB) tab++
                    if (tab < end && tab > p) {
                        rows++
                        val same = previousStart >= 0 && sameContext(gram, previousStart, previousEnd, p, tab)
                        if (!same) {
                            if (previousStart >= 0 && !lessContext(gram, previousStart, previousEnd, p, tab)) {
                                return null
                            }
                            if (index == starts.size) starts = starts.copyOf(starts.size * 2)
                            starts[index++] = p
                            previousStart = p
                            previousEnd = tab
                        }
                        val count = trailingCount(gram, p, end)
                        if (count > best) best = count
                    }
                }
                p = end + 1
            }
            return GramIndex(if (index == starts.size) starts else starts.copyOf(index), rows, best)
        }

        /** 行尾的 count（从换行前倒着读到 TAB）；不合法时返回 0。 */
        private fun trailingCount(gram: ByteArray, lineStart: Int, lineEnd: Int): Int {
            var value = 0
            var seen = 0
            var mul = 1
            var q = lineEnd - 1
            while (q >= lineStart && gram[q] != TAB) {
                val c = gram[q].toInt() and 0xFF
                if (c >= '0'.code && c <= '9'.code) {
                    value += (c - '0'.code) * mul
                    mul *= 10
                    if (mul > 1_000_000_000) return 0
                    seen++
                } else if (c != '\r'.code) {
                    return 0
                }
                q--
            }
            return if (seen > 0) value else 0
        }

        private class GramIndex(val starts: IntArray, val rows: Int, val maxCount: Int)

        private fun sameContext(a: ByteArray, aStart: Int, aEnd: Int, bStart: Int, bEnd: Int): Boolean {
            if (aEnd - aStart != bEnd - bStart) return false
            for (i in 0 until (aEnd - aStart)) {
                if (a[aStart + i] != a[bStart + i]) return false
            }
            return true
        }

        private fun lessContext(a: ByteArray, aStart: Int, aEnd: Int, bStart: Int, bEnd: Int): Boolean {
            val n = minOf(aEnd - aStart, bEnd - bStart)
            for (i in 0 until n) {
                val x = a[aStart + i].toInt() and 0xFF
                val y = a[bStart + i].toInt() and 0xFF
                if (x != y) return x < y
            }
            return (aEnd - aStart) < (bEnd - bStart)
        }

        /**
         * 精选表：`context<TAB>next<TAB>weight<TAB>source`。
         *
         * weight 是 0–100 的人工分（100 表示「几乎总是这个」），这里除以 100 压到
         * 0..1，与挖掘表的归一化同量纲。坏行（列数不对、weight 非数字、空词）跳过。
         * 这些行的 [Entry.fromGram] 是 false：是否让它们排到挖掘表前面，由
         * [GenericAssociationStore] 按「这个上下文有没有挖掘数据」决定。
         */
        private fun parseCurated(curated: ByteArray?): Map<String, List<Entry>> {
            if (curated == null || curated.isEmpty()) return emptyMap()
            val out = LinkedHashMap<String, MutableList<Entry>>()
            val text = String(curated, Charsets.UTF_8)
            for (line in text.lineSequence()) {
                if (line.isEmpty() || line[0] == '#') continue
                val parts = line.trimEnd('\r').split('\t')
                if (parts.size < 3) continue
                if (parts[0] == HEADER_PREFIX) continue
                val context = parts[0]
                val next = parts[1]
                if (context.isEmpty() || next.isEmpty()) continue
                val weight = parts[2].toDoubleOrNull() ?: continue
                if (weight <= 0.0) continue
                val score = (weight / CURATED_WEIGHT_SCALE).coerceAtMost(1.0)
                val rows = out.getOrPut(context) { ArrayList(4) }
                if (rows.none { it.text == next }) rows += Entry(next, score, fromGram = false)
            }
            return out.mapValues { (_, rows) -> rows.sortedByDescending { it.score } }
        }

        /** 精选表的 weight 满分。 */
        const val CURATED_WEIGHT_SCALE = 100.0
    }
}

/**
 * 通用联想的数据来源。[GenericAssociationAssetSource] 读 APK assets，
 * 单测直接给字节数组。
 */
interface GenericAssociationSource {
    /** `association/gram-pairs.tsv` 的原始字节；资产缺失返回 `null`。 */
    fun readGramPairs(): ByteArray?

    /** `association/curated-pairs.tsv` 的原始字节；资产缺失返回 `null`。 */
    fun readCuratedPairs(): ByteArray?
}
