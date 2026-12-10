// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import java.io.File

/**
 * 纠错反馈的本机存储：一段 TSV，**不进 Room、不联网、不上传**。
 *
 * 与词联想（`smart/WordAssociationStore`）同一套做法——首行版本标记、TAB 分列、临时
 * 文件 rename 原子替换——所以没有第二个存储引擎，也不需要数据库迁移：格式坏了就整张
 * 丢掉重建，学到的只是「哪对读音被否过」，丢了不影响输入。
 *
 * 文件位置由调用方给（生产是 `context.filesDir/correction-feedback.tsv`，App 私有目录，
 * 不随「清除数据」之外的任何路径外泄）。
 *
 * 格式（每行 6 列，列值里不可能出现 TAB 与换行：读音只留 `a-z`）：
 *
 * ```
 * # rime-liyu-correction-feedback 1
 * meifa<TAB>meida<TAB>2<TAB>1<TAB>1767225600000<TAB>1767312000000
 * ```
 *
 * 列义：`input` 用户打的读音 / `corrected` 候选读音 / `accepts` 接受次数 /
 * `rejects` 拒绝次数 / `accepted_at` 最近一次接受的时间 / `rejected_at` 最近一次拒绝的时间
 * （毫秒时间戳，0 表示还没发生过）。
 *
 * 读坏的兜底是「丢弃重建」而不是抛异常：头不符、超过 [MAX_FILE_BYTES]、读不出来都会
 * 删掉文件并从空表开始。单行解析失败（脏行、缺列、多列、计数越界、读音不合法）只跳过
 * 这一行，其余行照常保留——手改过一半的文件仍然可用。
 */
class CorrectionFeedbackStore(
    private val file: File,
) {
    /** 真实文件路径；测试与诊断用。 */
    val path: File get() = file

    /** 读出全部条目；任何无法确定的输入都返回空表（坏文件删掉），不抛异常。 */
    fun load(): List<CorrectionFeedback.Entry> {
        if (!file.isFile) return emptyList()
        if (file.length() > MAX_FILE_BYTES) {
            discard()
            return emptyList()
        }
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrElse {
            discard()
            return emptyList()
        }
        val lines = text.split('\n')
        if (lines.isEmpty() || lines.first().trimEnd('\r').trim() != HEADER) {
            discard()
            return emptyList()
        }
        val out = LinkedHashMap<String, CorrectionFeedback.Entry>()
        for (index in 1 until lines.size) {
            val row = parseLine(lines[index]) ?: continue
            val old = out[row.pair.key]
            // 同一对在文件里出现多次（人为编辑或中断写入）时取「更强」的那份：次数不相加，
            // 文件里的次数已经是累计值；时间取较新的那个。
            out[row.pair.key] = if (old == null) {
                row
            } else {
                old.copy(
                    accepts = maxOf(old.accepts, row.accepts),
                    rejects = maxOf(old.rejects, row.rejects),
                    acceptedAt = maxOf(old.acceptedAt, row.acceptedAt),
                    rejectedAt = maxOf(old.rejectedAt, row.rejectedAt),
                )
            }
        }
        return out.values.toList()
    }

    /**
     * 覆盖写整张表：先写临时文件再 rename，任何一步失败都保留旧文件。
     *
     * @return 是否写成功。不合法的条目（读音不合法、计数为负、一对都没发生过）会被跳过。
     */
    fun save(entries: Collection<CorrectionFeedback.Entry>): Boolean {
        val rows = entries
            .filter(::isStorable)
            .sortedWith(compareBy({ it.input }, { it.corrected }))
        val body = buildString {
            append(HEADER).append('\n')
            rows.forEach { row ->
                append(row.input).append('\t')
                append(row.corrected).append('\t')
                append(row.accepts).append('\t')
                append(row.rejects).append('\t')
                append(row.acceptedAt).append('\t')
                append(row.rejectedAt).append('\n')
            }
        }
        return runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs()) return false
            val tmp = File(file.absolutePath + TMP_SUFFIX)
            tmp.writeText(body, Charsets.UTF_8)
            replace(tmp)
        }.getOrDefault(false)
    }

    /** 删掉整张表（设置里的「清除纠错学习」）。失败返回 `false`，不抛异常。 */
    fun clear(): Boolean {
        val existed = file.exists()
        val deleted = runCatching { !existed || file.delete() }.getOrDefault(false)
        runCatching { File(file.absolutePath + TMP_SUFFIX).delete() }
        return deleted
    }

    private fun replace(tmp: File): Boolean {
        if (tmp.renameTo(file)) return true
        // Windows 上 rename 到已存在的目标会失败；先删目标再 rename，最后退化为拷贝。
        return runCatching {
            if (file.exists() && !file.delete()) return false
            if (tmp.renameTo(file)) return true
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
            true
        }.getOrDefault(false)
    }

    private fun parseLine(rawLine: String): CorrectionFeedback.Entry? {
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty()) return null
        val parts = line.split('\t')
        if (parts.size != COLUMNS) return null
        val input = parts[0]
        val corrected = parts[1]
        val accepts = parts[2].toIntOrNull() ?: return null
        val rejects = parts[3].toIntOrNull() ?: return null
        val acceptedAt = parts[4].toLongOrNull() ?: return null
        val rejectedAt = parts[5].toLongOrNull() ?: return null
        val entry = CorrectionFeedback.Entry(input, corrected, accepts, rejects, acceptedAt, rejectedAt)
        return entry.takeIf(::isStorable)
    }

    /** 一条记忆是否值得存：字母读音、非负计数、至少发生过一次事件。 */
    private fun isStorable(entry: CorrectionFeedback.Entry): Boolean {
        if (entry.accepts < 0 || entry.rejects < 0) return false
        if (entry.accepts == 0 && entry.rejects == 0) return false
        if (entry.acceptedAt < 0 || entry.rejectedAt < 0) return false
        if (!isReading(entry.input) || !isReading(entry.corrected)) return false
        return true
    }

    private fun isReading(value: String): Boolean =
        value.isNotEmpty() && value.length <= MAX_READING_CHARS && value.all { it in 'a'..'z' }

    private fun discard() {
        runCatching { file.delete() }
    }

    private companion object {
        /** 首行版本标记；改格式必须同时改这里与 [parseLine]。 */
        const val HEADER = "# rime-liyu-correction-feedback 1"

        /** 每行的列数：input / corrected / accepts / rejects / accepted_at / rejected_at。 */
        const val COLUMNS = 6

        /** 单个读音的长度上限；协议头本身限制在 80/160，这里再收一道。 */
        const val MAX_READING_CHARS = 80

        /**
         * 读取上限：1 MiB。
         *
         * [CorrectionFeedback.MAX_PAIRS] 条 × 6 列最坏约 320 KB，1 MiB 留了三倍余量；
         * 再大就说明是别的文件或已被写坏，直接丢弃重建（学到的数据可以随时丢）。
         */
        const val MAX_FILE_BYTES = 1024L * 1024L

        const val TMP_SUFFIX = ".tmp"
    }
}
