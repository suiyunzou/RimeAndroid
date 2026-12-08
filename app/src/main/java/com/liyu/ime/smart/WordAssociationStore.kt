// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.io.File

/**
 * 词联想的本机存储：`<user_data_dir>/word-association.tsv`。
 *
 * 与引擎侧 `number-memory.tsv` 同一套做法——首行版本标记、TAB 分列、临时文件
 * rename 原子替换——所以不引入第二个存储引擎，也不碰 Room。
 *
 * 格式（每行 4 列，`from` / `to` 里不可能出现 TAB 与换行：写入前已排除控制字符）：
 *
 * ```
 * # rime-liyu-word-association 1
 * 今天<TAB>天气<TAB>3<TAB>1767225600000
 * ```
 *
 * 读坏的兜底是「丢弃重建」而不是抛异常：头不符、超过 4 MiB、读不出来都会删掉文件
 * 并从空表开始，下一次写入自然重建。单行解析失败只跳这一行，其余行照常保留。
 */
class WordAssociationStore(
    private val file: File,
) {
    /** 真实文件路径；测试与诊断用。 */
    val path: File get() = file

    /**
     * 读出全部条目；任何无法确定的输入都返回空表（并删掉坏文件），不抛异常。
     */
    fun load(): List<WordAssociationController.Entry> {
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
        val out = LinkedHashMap<String, WordAssociationController.Entry>()
        for (index in 1 until lines.size) {
            val row = parseLine(lines[index]) ?: continue
            val old = out[row.key]
            // 同一对词在文件里出现多次（人为编辑或中断写入）时取「更强」的那份，
            // 不把次数相加：文件里的次数已经是累计值。
            out[row.key] = if (old == null) {
                row
            } else {
                old.copy(
                    count = maxOf(old.count, row.count),
                    lastUsed = maxOf(old.lastUsed, row.lastUsed),
                )
            }
        }
        return out.values.toList()
    }

    /**
     * 覆盖写整张表：先写临时文件再 rename，任何一步失败都保留旧文件。
     *
     * @return 是否写成功。[entries] 里不可存的词（空、超长、含控制字符）会被跳过。
     */
    fun save(entries: Collection<WordAssociationController.Entry>): Boolean {
        val rows = entries
            .filter { WordAssociationController.isStorable(it.from) && WordAssociationController.isStorable(it.to) }
            .sortedWith(compareBy({ it.lastUsed }, { it.from }, { it.to }))
        val body = buildString {
            append(HEADER).append('\n')
            rows.forEach { row ->
                append(row.from).append('\t')
                append(row.to).append('\t')
                append(row.count).append('\t')
                append(row.lastUsed).append('\n')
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

    private fun parseLine(rawLine: String): WordAssociationController.Entry? {
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty()) return null
        val parts = line.split('\t')
        if (parts.size != COLUMNS) return null
        val from = parts[0]
        val to = parts[1]
        val count = parts[2].toIntOrNull() ?: return null
        val lastUsed = parts[3].toLongOrNull() ?: return null
        if (count <= 0 || lastUsed < 0) return null
        if (!WordAssociationController.isStorable(from) || !WordAssociationController.isStorable(to)) return null
        return WordAssociationController.Entry(from, to, count, lastUsed)
    }

    private fun discard() {
        runCatching { file.delete() }
    }

    private companion object {
        /** 首行版本标记；改格式必须同时改这里与 [parseLine]。 */
        const val HEADER = "# rime-liyu-word-association 1"

        /** 每行的列数：from / to / count / last_used。 */
        const val COLUMNS = 4

        /** 读取上限；再大就认为是别的文件或损坏，直接丢弃重建。 */
        const val MAX_FILE_BYTES = 4L * 1024L * 1024L

        const val TMP_SUFFIX = ".tmp"
    }
}
