// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.UUID

/**
 * 公开词包 TSV（`smart_packs/<id>.tsv`）的读取与「按原始行精确删除」。
 *
 * 列格式与引擎 `local_dictionary_translator.cc` 的 `ParseLine` 一致：每行
 * 「词条<TAB>编码<TAB>权重」，权重是十进制整数；空行和以 `#` 开头的行不产生词条。
 *
 * 改写只移除被删的那几行，其余行（注释、空行、BOM、CRLF/LF、末行有无换行）都按
 * 字节原样写回：词包是发布方的产物，本机只做减法，不重排、不补列、不统一换行符。
 *
 * 纯 JVM 实现，不依赖 Android，删除路径见单元测试 `PackEntryFileTest`。
 */
object PackEntryFile {
    /** 单包上限，与 [PackManifest.MAX_PACK_BYTES] 及引擎的 8 MB 读取上限一致。 */
    const val MAX_BYTES: Int = PackManifest.MAX_PACK_BYTES

    /** 一次成功改写的结果：新文件的字节数与 sha256，用来回写安装记录。 */
    data class Edit(
        val bytes: Long,
        val sha256: String,
    )

    /** 一条可展示的词条；[lineIndex] 是它在原始行列表中的位置，删除按这个位置定位。 */
    data class Entry(
        val lineIndex: Int,
        val text: String,
        val code: String,
        /** 权重列原文；只有两列的行这里是空串，界面按「未标注」显示。 */
        val weight: String,
        /** 原始行文本（不含换行符），删除前用它核对文件没有被别处改过。 */
        val raw: String,
        /** 去声调、去空格并转小写后的编码，让 `bian` 也能搜到 `biǎn`。 */
        val codeKey: String,
    ) {
        fun matches(
            textQuery: String,
            codeQuery: String,
        ): Boolean = text.contains(textQuery) || (codeQuery.isNotEmpty() && codeKey.contains(codeQuery))
    }

    /** 一份已解析的词包；[without] 返回删掉指定词条后的新文档。 */
    class Document internal constructor(
        private val bom: String,
        private val lines: List<PackLine>,
        val entries: List<Entry>,
        /** 列数或权重不合法的行数；只用来提示，绝不参与列表。 */
        val skipped: Int,
    ) {
        /** 逐字节写回：没删过词条时结果与读入内容完全一致。 */
        fun encode(): ByteArray {
            val text = StringBuilder(bom.length + lines.sumOf { it.content.length + it.ending.length })
            text.append(bom)
            lines.forEach { text.append(it.content).append(it.ending) }
            return text.toString().toByteArray(Charsets.UTF_8)
        }

        /** 搜索：空查询返回全部；词条名按原文匹配，编码再去声调、去空格匹配。 */
        fun filter(query: String): List<Entry> {
            val textQuery = query.trim()
            if (textQuery.isEmpty()) return entries
            val codeQuery = searchKeyOf(textQuery)
            return entries.filter { it.matches(textQuery, codeQuery) }
        }

        /** 删掉 [targets] 后的新文档；任何一条与文件现状不一致就整体拒绝，绝不删错行。 */
        fun without(targets: Collection<Entry>): Document {
            require(targets.isNotEmpty()) { "没有要删除的词条" }
            targets.forEach { entry ->
                val line = lines.getOrNull(entry.lineIndex)
                require(line != null && line.content == entry.raw) {
                    "词包文件已被其他程序改动，请返回上一页重新打开后再删"
                }
            }
            val drop = targets.map { it.lineIndex }.toHashSet()
            return buildDocument(bom, lines.filterIndexed { index, _ -> index !in drop })
        }
    }

    /** 读取一个词包文件。文件缺失或过大时不返回半份数据，直接给可展示的原因。 */
    fun load(file: File): Document {
        if (!file.isFile) throw IOException("词包文件不存在，可能已被卸载")
        require(file.length() <= MAX_BYTES) { "词包文件超过 8 MB，无法查看" }
        return parse(file.readBytes())
    }

    /** 解析词包字节；UTF-8 不合法时抛 [IllegalArgumentException]，消息可直接展示。 */
    fun parse(bytes: ByteArray): Document {
        require(bytes.size <= MAX_BYTES) { "词包文件超过 8 MB，无法查看" }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            throw IllegalArgumentException("词包不是有效的 UTF-8 文本，无法查看")
        }
        val hasBom = text.startsWith('\uFEFF')
        val bom = if (hasBom) "\uFEFF" else ""
        val body = if (hasBom) text.substring(1) else text
        return buildDocument(bom, splitLines(body))
    }

    /**
     * 把 [document] 写成 [target]：先写同目录的临时文件并 fsync，再原子替换正式文件。
     *
     * 任何一步失败都不会打开或截断 [target]，旧词条因此保持逐字节不变；临时文件
     * 无论成败都会删掉。[replaceWith] 可注入（Android 上传 `Os.rename`，单测传 `Files.move`）。
     */
    fun replace(
        target: File,
        document: Document,
        replaceWith: (File, File) -> Unit = { from, to ->
            if (!from.renameTo(to)) throw IOException("无法写入词包文件")
        },
    ): Edit {
        val bytes = document.encode()
        require(bytes.size <= MAX_BYTES) { "改写后的词包超过 8 MB，已保留原文件" }
        val directory = target.canonicalFile.parentFile ?: throw IOException("词包路径无效")
        check(directory.isDirectory || directory.mkdirs()) { "无法创建词包目录" }
        val temporary = File(directory, "${target.name}-${UUID.randomUUID()}.tmp")
        try {
            temporary.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            replaceWith(temporary, target)
        } catch (error: Exception) {
            throw IOException("写入词包文件失败，词条未删除：${error.message ?: "请重试"}", error)
        } finally {
            if (temporary.exists()) temporary.delete()
        }
        return Edit(bytes.size.toLong(), PackManifest.sha256(bytes))
    }

    /** 搜索用的规范化：与 [Entry.codeKey] 同一套规则（去声调、去空格、转小写）。 */
    fun searchKey(value: String): String = searchKeyOf(value)
}

/** 一行原始文本：内容与它自己的换行符，两者合起来才能逐字节写回。 */
internal class PackLine(
    val content: String,
    val ending: String,
)

private val COMBINING_MARKS = Regex("\\p{M}+")

private fun searchKeyOf(value: String): String {
    val lower = value.trim().lowercase()
    return Normalizer.normalize(lower, Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")
        .replace(" ", "")
}

/** 按 `\n` 切行并保留每行的换行符；末行没有换行时 `ending` 为空串。 */
private fun splitLines(text: String): List<PackLine> {
    val lines = ArrayList<PackLine>()
    var start = 0
    while (true) {
        val breakAt = text.indexOf('\n', start)
        if (breakAt < 0) break
        val endedWithCr = breakAt > start && text[breakAt - 1] == '\r'
        val content = text.substring(start, if (endedWithCr) breakAt - 1 else breakAt)
        lines += PackLine(content, if (endedWithCr) "\r\n" else "\n")
        start = breakAt + 1
    }
    if (start < text.length) lines += PackLine(text.substring(start), "")
    return lines
}

private fun buildDocument(
    bom: String,
    lines: List<PackLine>,
): PackEntryFile.Document {
    val entries = ArrayList<PackEntryFile.Entry>(lines.size)
    var skipped = 0
    for (index in lines.indices) {
        val content = lines[index].content
        // 空行（含只有空白的行）与 `#` 注释不产生词条，但原样保留在文件里。
        if (content.isBlank() || content.trimStart().startsWith('#')) continue
        val parts = content.split('\t')
        val weight = parts.getOrElse(2) { "" }
        val usable = parts.size in 2..3 && (parts.size == 2 || isWeight(weight))
        if (!usable) {
            skipped++
            continue
        }
        val code = parts[1]
        entries += PackEntryFile.Entry(
            lineIndex = index,
            text = parts[0],
            code = code,
            weight = weight,
            raw = content,
            codeKey = searchKeyOf(code),
        )
    }
    return PackEntryFile.Document(bom, lines, entries, skipped)
}

private fun isWeight(value: String): Boolean = value.isNotEmpty() && value.all { it in '0'..'9' }
