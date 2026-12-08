// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID

/** Bounded, data-only TSV / Rime dictionary import. YAML is never executed. */
object LocalDictionaryParser {
    const val MAX_BYTES = 8 * 1024 * 1024
    const val MAX_ENTRIES = 100_000
    data class Entry(val text: String, val code: String, val weight: Int = 100) {
        val key get() = text + "\t" + code.replace(" ", "")
        fun line() = "$text\t$code\t$weight"
    }
    data class Result(
        val entries: List<Entry>,
        val invalid: Int,
        val duplicates: Int,
        val errors: List<Int>,
        /** 词语与拼音对不上的行数；这些行不进 entries，单独计数以免和结构错误混为一谈。 */
        val readingMismatch: Int = 0,
        /** 前若干条错配的可读说明（含行号），用于导入预览。 */
        val readingProblems: List<String> = emptyList(),
    )
    fun parse(bytes: ByteArray, readings: PinyinReadings = PinyinReadings.EMPTY): Result {
        require(bytes.size <= MAX_BYTES) { "文件超过 8 MB，请先拆分词库" }
        val text = try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF") }
        catch (_: Exception) { throw IllegalArgumentException("文件不是有效的 UTF-8 文本") }
        require(!text.contains('\u0000')) { "不支持二进制词库，请选择 TSV 或 dict.yaml 文本" }
        val lines = text.lineSequence().toList()
        val yamlStart = lines.indexOfFirst { it.trim().isNotEmpty() && !it.trimStart().startsWith('#') }
        var start = 0
        if (yamlStart >= 0 && lines[yamlStart].trim() == "---") {
            val end = (yamlStart + 1 until lines.size).firstOrNull { lines[it].trim() == "..." }
                ?: throw IllegalArgumentException("Rime 词库缺少正文分隔符 ...")
            val header = lines.subList(yamlStart + 1, end)
            val columnsIndex = header.indexOfFirst { it.trimStart().startsWith("columns:") }
            if (columnsIndex >= 0) {
                val inline = header[columnsIndex].substringAfter(':').trim()
                val columns = if (inline.startsWith('[') && inline.endsWith(']')) inline.drop(1).dropLast(1).split(',').map { it.trim() }
                    else header.drop(columnsIndex + 1).takeWhile { it.trimStart().startsWith('-') }.map { it.trim().removePrefix("-").trim() }
                require(columns == listOf("text", "code", "weight") || columns == listOf("text", "code")) { "仅支持 text、code、weight 顺序的 Rime 词库" }
            }
            start = end + 1
        }
        val entries = LinkedHashMap<String, Entry>()
        var invalid = 0; var duplicates = 0; val errors = mutableListOf<Int>()
        var readingMismatch = 0; val readingProblems = mutableListOf<String>()
        for (index in start until lines.size) {
            val line = lines[index].trimEnd('\r')
            if (line.isBlank() || line.trimStart().startsWith('#')) continue
            val parts = line.split('\t')
            val entry = if (parts.size in 2..3) parseEntry(parts[0], parts[1], parts.getOrNull(2)) else null
            if (entry == null) { invalid++; if (errors.size < 8) errors.add(index + 1); continue }
            // 码必须真的读得出这个词。列错位的词包会把任意字挂到常用码上，而导入通道的
            // quality 基数远高于正常词条，一旦放进去就会压过正确候选。
            val problem = readings.mismatch(entry.text, entry.code)
            if (problem != null) {
                readingMismatch++
                if (readingProblems.size < 8) readingProblems += "第 ${index + 1} 行 ${entry.text}：$problem"
                continue
            }
            if (entry.key in entries) duplicates++ else entries[entry.key] = entry
            require(entries.size <= MAX_ENTRIES) { "词条超过 10 万条，请先拆分词库" }
        }
        require(entries.isNotEmpty()) {
            when {
                readingProblems.isNotEmpty() -> "词库的拼音与词语对不上，未导入。${readingProblems.first()}"
                invalid == 0 -> "词库中没有词条"
                else -> "未找到有效词条；每行需用制表符分隔词语与拼音"
            }
        }
        return Result(entries.values.toList(), invalid, duplicates, errors, readingMismatch, readingProblems)
    }
    fun parseEntry(text: String, pinyin: String, weight: String?): Entry? {
        val word = text.trim()
        if (word.isEmpty() || word.length > 80 || word.any { it.isISOControl() }) return null
        val code = PinyinReadings.normalizeCode(pinyin)
        if (code.isBlank() || code.length > 160 || !code.matches(Regex("[a-z]+(?: [a-z]+)*"))) return null
        val number = weight?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: if (weight.isNullOrBlank()) 100 else return null
        if (number !in 0..1_000_000_000) return null
        return Entry(word, code, number)
    }

    /**
     * 单条词条能否保存：null 表示可以，否则返回给用户看的原因。
     *
     * 手动词条走 [PinyinReadings.manualEntryProblem]（允许简拼/混拼），导入走 [parse] 里的
     * [PinyinReadings.mismatch]（逐字比对）。两条通道的严格程度不同是有意的：批量导入的
     * 错位词包会把任意字挂到常用码上，手动词条则是用户自己写的，挡住简拼只会让人放弃添加。
     */
    fun describeProblem(text: String, pinyin: String, weight: String?, readings: PinyinReadings): String? {
        val entry = parseEntry(text, pinyin, weight)
            ?: return "请填写词条和拼音：汉字照常写，拼音用字母，例如 li jian、lj 或 l j"
        return readings.manualEntryProblem(entry.text, entry.code)
    }
}

/**
 * 保存手动词条时的码扩展。
 *
 * 翻译器（`local_dictionary_translator.cc`）把 `smart_imported.tsv` 里每行的码去掉空格后
 * 当作整串键：输入什么就是什么。所以只写 `lj` 时，用户以后打 `lijian` 一定出不来。
 * 用户写单段简拼、而且读音表能拼出全拼时，顺手多存一条全拼，两种打法都能中；
 * 用户自己写了多段（`li jian`、`l j`）就照原样存，不再派生。
 */
object LocalDictionaryCodes {
    fun expand(
        entry: LocalDictionaryParser.Entry,
        readings: PinyinReadings,
    ): List<LocalDictionaryParser.Entry> {
        if (entry.code.contains(' ')) return listOf(entry)
        val full = readings.fullPinyin(entry.text) ?: return listOf(entry)
        if (full == entry.code) return listOf(entry)
        return listOf(entry, entry.copy(code = full))
    }
}

/**
 * Only owns smart_imported.tsv. Replacing the file changes one complete revision at once.
 *
 * 上限按「我的词条」的 5 万条 / 4 MB 执行（[LocalDictionaryTransfer]），与公开词库下载的
 * 8 MB 通道互不影响。历史文件超限时 [inventory] 仍返回前 5 万条，任何写入都会被拒绝，
 * 只有显式的 [replaceAll]（截断）或 [clear] 才能落盘，避免静默丢词条。
 */
class LocalDictionaryStore(private val root: File, private val replace: (File, File) -> Unit = { from, to ->
    if (!from.renameTo(to)) throw IOException("无法原子保存词库")
}) {
    val file get() = File(root, "smart_imported.tsv")

    /** 读取现有词条，超限信息与无效行一并带回界面。 */
    fun inventory(): LocalDictionaryTransfer.Stored = synchronized(lock) {
        if (!file.exists() || file.length() == 0L) {
            return@synchronized LocalDictionaryTransfer.Stored(emptyList(), 0, 0, 0)
        }
        val bytes = file.readBytes()
        LocalDictionaryTransfer.decodeStored(bytes)
    }

    fun read(): List<LocalDictionaryParser.Entry> = inventory().entries

    /** 只追加新词条；同词条同拼音已存在时保留原值。返回真正新增的条数。 */
    fun append(entries: List<LocalDictionaryParser.Entry>): Int = synchronized(lock) {
        val current = writable()
        val merged = LinkedHashMap<String, LocalDictionaryParser.Entry>(current.size + entries.size)
        current.forEach { merged[it.key] = it }
        val count = merged.size
        entries.forEach { if (it.key !in merged) merged[it.key] = it }
        if (merged.size == count) return@synchronized 0
        save(merged.values.toList())
        merged.size - count
    }

    /** 按原 key 替换一条词条（改词条、改拼音或两者同改），保持它在列表中的位置。 */
    fun update(
        original: LocalDictionaryParser.Entry,
        replacement: LocalDictionaryParser.Entry,
    ): Boolean = synchronized(lock) {
        val current = writable()
        val index = current.indexOfFirst { it.key == original.key }
        require(index >= 0) { "原词条已不存在，请返回列表刷新后重试" }
        if (replacement.key != original.key && current.any { it.key == replacement.key }) {
            throw IllegalArgumentException(
                "已存在“${replacement.text}”和拼音“${replacement.code}”相同的词条",
            )
        }
        val next = current.toMutableList()
        next[index] = replacement
        if (next == current) return@synchronized false
        save(next)
        true
    }

    fun remove(key: String): Boolean = synchronized(lock) {
        val current = writable()
        val next = current.filterNot { it.key == key }
        if (current.size == next.size) return@synchronized false
        save(next)
        true
    }

    /**
     * 一次删掉多个 code（同一个词面的全部拼音）。
     *
     * 列表按词面聚合后，删除一行必须把该词面的所有 code 一起删掉；只删主码会留下
     * 自动补全出来的副码，用户看到「删了还在」。返回真正删掉的条数。
     */
    fun removeAll(keys: Collection<String>): Int = synchronized(lock) {
        if (keys.isEmpty()) return@synchronized 0
        val targets = keys.toSet()
        val current = writable()
        val next = current.filterNot { it.key in targets }
        val removed = current.size - next.size
        if (removed == 0) return@synchronized 0
        save(next)
        removed
    }

    /** 用给定内容整体替换（导入「替换全部」、截断到上限、撤销删除都走这里）。 */
    fun replaceAll(entries: List<LocalDictionaryParser.Entry>): Int = synchronized(lock) {
        save(entries)
        entries.size
    }

    fun clear(): Int = synchronized(lock) {
        save(emptyList())
        0
    }

    /**
     * 可写内容：历史文件超限时拒绝写入，先让用户导出/截断/清空，避免下一次保存把超出上限的
     * 部分静默删掉。
     */
    private fun writable(): List<LocalDictionaryParser.Entry> {
        val stored = inventory()
        val warning = stored.warning()
        require(warning == null) { "$warning 请先导出备份并截断到 5 万条，或全部清空后再操作。" }
        return stored.entries
    }

    private fun save(entries: List<LocalDictionaryParser.Entry>) {
        val bytes = LocalDictionaryTransfer.encode(entries)
        val overflow = LocalDictionaryTransfer.describeLimits(entries.size, bytes.size)
        require(overflow == null) { "$overflow，未修改已有词库" }
        check(root.exists() || root.mkdirs()) { "无法创建本地词库目录" }
        val destination = file.canonicalFile
        require(destination.parentFile == root.canonicalFile) { "词库路径无效" }
        val temporary = File(root, "smart_imported-${UUID.randomUUID()}.tmp")
        try {
            temporary.outputStream().use { it.write(bytes); it.fd.sync() }
            replace(temporary, destination)
        } finally { if (temporary.exists()) temporary.delete() }
    }
    companion object { private val lock = Any() }
}
