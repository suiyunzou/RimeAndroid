// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.UUID

/**
 * 「我的词条」的规则层：容量上限、导入差异、合并计划、导出序列化与容错读取。
 *
 * 全部是纯 Kotlin，不引用 Android 类型，因此导入预览的差异计数、替换计划与导出往返都能被
 * JVM 单测直接覆盖；界面只负责把 [Plan] 与 [Stored] 画出来。
 *
 * 上限与公开词库下载分开维护：下载通道仍按 [LocalDictionaryParser.MAX_BYTES]（8 MB）与
 * [LocalDictionaryParser.MAX_ENTRIES]（10 万条）走，这里只管用户自己的词条。
 */
object LocalDictionaryTransfer {
    /** 我的词条上限。 */
    const val MAX_ENTRIES = 50_000

    /** 从文件导入时的正文大小上限；不改变公开词库下载的 8 MB。 */
    const val MAX_IMPORT_BYTES = 4 * 1024 * 1024

    /** 导出文件名与 MIME；内容就是 `smart_imported.tsv` 的格式，可直接再导入。 */
    const val EXPORT_NAME = "我的词条.liyudict"
    const val EXPORT_MIME = "text/plain"

    /** 导入方式；顺序与预览里的分段控件一致。 */
    enum class Mode(val label: String) {
        APPEND("加入现有词条"),
        REPLACE("替换全部"),
    }

    /**
     * 导入文件与现有词条的差异。
     *
     * [added] 是文件里有、现有词条里没有的；[updated] 是同词条同拼音但权重变了（会按新值写回）；
     * [removed] 是现有词条里有、文件里没有的，只在 [Mode.REPLACE] 下真正删除。
     */
    data class Diff(
        val added: List<LocalDictionaryParser.Entry>,
        val updated: List<LocalDictionaryParser.Entry>,
        val removed: List<LocalDictionaryParser.Entry>,
        val unchanged: Int,
    ) {
        val addedCount: Int get() = added.size
        val updatedCount: Int get() = updated.size
        val removedCount: Int get() = removed.size
    }

    /** 合并后要写入的完整内容、差异与体积；[overflow] 非空表示超限，不能提交。 */
    data class Plan(
        val mode: Mode,
        val entries: List<LocalDictionaryParser.Entry>,
        val diff: Diff,
        val bytes: Int,
    ) {
        val entryCount: Int get() = entries.size

        /** 本次真正会写入的更新条数；加入模式保留原词条，所以恒为 0。 */
        val appliedUpdated: Int get() = if (mode == Mode.REPLACE) diff.updatedCount else 0

        /** 本次会删除的现有词条数；加入模式下恒为 0。 */
        val removedApplied: Int get() = if (mode == Mode.REPLACE) diff.removedCount else 0

        val overflow: String? get() = describeLimits(entryCount, bytes)

        val fits: Boolean get() = overflow == null
    }

    /** 读取现有 `smart_imported.tsv` 的结果；超限的历史文件不会直接变成 0 条。 */
    data class Stored(
        val entries: List<LocalDictionaryParser.Entry>,
        val totalValid: Int,
        val invalidRows: Int,
        val bytes: Int,
    ) {
        /** 超过 5 万条的部分（按结构有效行计数）。 */
        val overCount: Int get() = (totalValid - MAX_ENTRIES).coerceAtLeast(0)

        /** 超过 4 MB 的部分（字节）。 */
        val overBytes: Int get() = (bytes - MAX_IMPORT_BYTES).coerceAtLeast(0)

        val oversized: Boolean get() = overCount > 0 || overBytes > 0

        /** 给用户看的超限说明；未超限返回 null。 */
        fun warning(): String? = when {
            overCount > 0 && overBytes > 0 ->
                "现存 $totalValid 条、${formatBytes(bytes)}：超出 5 万条上限 $overCount 条，" +
                    "也超出 4 MB 上限 ${formatBytes(overBytes)}。已载入前 5 万条。"
            overCount > 0 ->
                "现存 $totalValid 条，超出 5 万条上限 $overCount 条；已载入前 5 万条，" +
                    "保存前请先清理或导出。"
            overBytes > 0 ->
                "现存文件 ${formatBytes(bytes)}，超出 4 MB 上限 ${formatBytes(overBytes)}；" +
                    "已载入可读词条，保存时会按新上限检查。"
            else -> null
        }
    }

    /**
     * 「我的词条」列表的一行：按**词面**聚合，一行显示该词面的全部拼音码。
     *
     * 添加「李健」+ `lj` 时，简拼展开会补一条 `li jian`；两条在存储里是两个 code（格式不变），
     * 但列表必须按词面显示成一行，否则用户会以为重复。删除这一行时要按 [keys] 删掉全部 code。
     */
    data class Row(
        val text: String,
        val entries: List<LocalDictionaryParser.Entry>,
    ) {
        val codes: List<String> get() = entries.map { it.code }

        /** 该行全部存储键（词面 + code）；删除、撤销都基于它。 */
        fun keys(): List<String> = entries.map { it.key }

        /** 编辑先落到第一条：剩下的 code 仍属于同一个词面。 */
        val primary: LocalDictionaryParser.Entry get() = entries.first()

        /** 例如「lj · li jian」；只有一个 code 时就是它本身。 */
        fun codesLabel(): String = codes.joinToString(" · ")
    }

    /** 按词面把词条聚合成列表行，保持首次出现的顺序。 */
    fun group(entries: List<LocalDictionaryParser.Entry>): List<Row> {
        if (entries.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<LocalDictionaryParser.Entry>>(entries.size)
        entries.forEach { entry ->
            grouped.getOrPut(entry.text) { ArrayList(2) }.add(entry)
        }
        return grouped.map { (text, list) -> Row(text, list) }
    }

    /** 列表行的搜索：词面包含关键字，或任一拼音码包含关键字（可以不带空格与 `'`）。 */
    fun filterRows(
        rows: List<Row>,
        query: String,
    ): List<Row> {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return rows
        val compact = needle.replace(" ", "").replace("'", "")
        return rows.filter { row ->
            row.text.lowercase(Locale.ROOT).contains(needle) ||
                row.codes.any { code ->
                    code.contains(needle) ||
                        (compact.isNotEmpty() && code.replace(" ", "").contains(compact))
                }
        }
    }

    /**
     * 词条列表的搜索：词条包含关键字，或拼音包含关键字（可以不带空格与 `'`）。
     *
     * 纯函数，列表上万条时由调用方放到后台线程执行。
     */
    fun filter(
        source: List<LocalDictionaryParser.Entry>,
        query: String,
    ): List<LocalDictionaryParser.Entry> {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return source
        val compact = needle.replace(" ", "").replace("'", "")
        return source.filter { entry ->
            entry.text.lowercase(Locale.ROOT).contains(needle) ||
                entry.code.contains(needle) ||
                (compact.isNotEmpty() && entry.code.replace(" ", "").contains(compact))
        }
    }

    /** 按 key（词条 + 拼音）比较现有词条与待导入词条。 */    fun diff(
        current: List<LocalDictionaryParser.Entry>,
        incoming: List<LocalDictionaryParser.Entry>,
    ): Diff {
        val currentByKey = current.associateBy { it.key }
        val incomingKeys = incoming.mapTo(HashSet(incoming.size)) { it.key }
        val added = incoming.filter { it.key !in currentByKey }
        val updated = incoming.filter { entry ->
            val existing = currentByKey[entry.key]
            existing != null && existing.weight != entry.weight
        }
        val removed = current.filter { it.key !in incomingKeys }
        return Diff(added, updated, removed, incoming.size - added.size - updated.size)
    }

    /**
     * 计算导入后要写入的完整内容。
     *
     * 加入模式保留现有顺序与现有词条的权重，只追加文件里没有的词条（与 [LocalDictionaryStore.append]
     * 的行为一致）；替换模式直接用文件内容。
     */
    fun plan(
        current: List<LocalDictionaryParser.Entry>,
        incoming: List<LocalDictionaryParser.Entry>,
        mode: Mode,
    ): Plan {
        val difference = diff(current, incoming)
        val entries = when (mode) {
            Mode.APPEND -> LinkedHashMap<String, LocalDictionaryParser.Entry>(current.size + incoming.size)
                .apply {
                    current.forEach { put(it.key, it) }
                    incoming.forEach { entry -> if (entry.key !in this) put(entry.key, entry) }
                }
                .values
                .toList()
            Mode.REPLACE -> incoming.toList()
        }
        return Plan(mode, entries, difference, encode(entries).size)
    }

    /** 存储文件与导出文件共用的序列化：首行 revision，其后每行 `词条\t拼音\t权重`。 */
    fun serialize(
        entries: List<LocalDictionaryParser.Entry>,
        revision: String = UUID.randomUUID().toString(),
    ): String = buildString(16 + entries.size * 24) {
        append("# revision ").append(revision).append('\n')
        entries.forEach { append(it.line()).append('\n') }
    }

    fun encode(
        entries: List<LocalDictionaryParser.Entry>,
        revision: String = UUID.randomUUID().toString(),
    ): ByteArray = serialize(entries, revision).toByteArray(Charsets.UTF_8)

    /**
     * 容错读取已存词条。
     *
     * 只按结构校验（与导入时的校验不同，不再比对读音表），历史文件超出 5 万条或 4 MB 时仍然
     * 返回前 5 万条并带上超限说明，而不是抛错变成空列表。
     */
    fun decodeStored(bytes: ByteArray): Stored {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
                .removePrefix("\uFEFF")
        } catch (_: Exception) {
            throw IllegalArgumentException("我的词条文件不是有效的 UTF-8 文本，可先导出备份后重新导入")
        }
        require(!text.contains('\u0000')) { "我的词条文件包含二进制内容，无法读取" }
        val entries = ArrayList<LocalDictionaryParser.Entry>(minOf(1024, MAX_ENTRIES))
        var invalid = 0
        var total = 0
        for (raw in text.lineSequence()) {
            val line = raw.trimEnd('\r')
            if (line.isBlank() || line.trimStart().startsWith('#')) continue
            val parts = line.split('\t')
            val entry =
                if (parts.size in 2..3) {
                    LocalDictionaryParser.parseEntry(parts[0], parts[1], parts.getOrNull(2))
                } else {
                    null
                }
            if (entry == null) {
                invalid++
                continue
            }
            total++
            if (entries.size < MAX_ENTRIES) entries += entry
        }
        return Stored(entries, total, invalid, bytes.size)
    }

    /** 超限说明；null 表示符合 5 万条 / 4 MB 上限。 */
    fun describeLimits(count: Int, bytes: Int): String? {
        val overCount = (count - MAX_ENTRIES).coerceAtLeast(0)
        val overBytes = (bytes - MAX_IMPORT_BYTES).coerceAtLeast(0)
        return when {
            overCount > 0 && overBytes > 0 ->
                "共 $count 条、${formatBytes(bytes)}：词条超出 5 万条上限 $overCount 条，" +
                    "文件大小超出 4 MB 上限 ${formatBytes(overBytes)}"
            overCount > 0 -> "共 $count 条，超出 5 万条上限 $overCount 条"
            overBytes > 0 ->
                "文件将达 ${formatBytes(bytes)}，超出 4 MB 上限 ${formatBytes(overBytes)}（$count 条）"
            else -> null
        }
    }

    fun formatBytes(bytes: Int): String = formatBytes(bytes.toLong())

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0)
        return if (safe >= 1024L * 1024L) {
            String.format(Locale.ROOT, "%.1f MB", safe / (1024.0 * 1024.0))
        } else if (safe >= 1024L) {
            "${(safe + 1023) / 1024} KB"
        } else {
            "$safe 字节"
        }
    }
}
