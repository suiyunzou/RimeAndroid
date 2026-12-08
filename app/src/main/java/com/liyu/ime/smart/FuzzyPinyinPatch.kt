// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 当前方案 `patch:` 段里由设置页维护的模糊音块。
 *
 * 规则来自 [FuzzyPinyinRules]（八对，开关按对独立）。读取时还认得两种旧块：
 * 旧版「全部模糊音」（18 条 `derive/`）和旧版「仅 z/zh」（2 条 `fuzz/`），
 * 它们会被读成对应的对集合，下一次保存时改写成八对规则。
 */
internal class FuzzyPinyinPatch(source: String) {
    private val sections = source.replace("\r\n", "\n").trimEnd('\n').removePrefix("[z_zh]\n")
        .split("\n[legacy]\n").also { require(it.size == 2) }
    private val zZh = sections[0].split('\n')
    private val legacy = sections[1].split('\n')

    init {
        require(source.startsWith("[z_zh]") && zZh.size == 2 && legacy.size == 18)
        require(legacy.all { it.startsWith("derive/") } && zZh.all { it.startsWith("fuzz/") })
    }

    data class Result(
        val customYaml: String,
        val changed: Boolean,
        val pairs: Set<FuzzyPair>,
        /** 写入后块里实际的规则表；关闭时为空。 */
        val rules: List<String>,
        internal val removesCreatedFile: Boolean = false,
    )

    /**
     * 块里读到的东西：对集合 + 实际写在文件里的规则表。
     *
     * 旧版块的对集合会被翻译成新语义（旧「全部模糊音」→ 八对全开），但规则表仍是
     * 文件里真实的那一份；部署时的 algebra 前缀必须按真实规则表比对。
     */
    data class Block(val pairs: Set<FuzzyPair>, val rules: List<String>)

    private data class Owned(
        val start: Int,
        val end: Int,
        val pairs: Set<FuzzyPair>,
        val rules: List<String>,
        val layout: Layout,
        val eol: String,
    )
    private enum class Layout { Existing, NewHeader, EmptyFile, MissingNewline }

    fun readBlock(original: String): Block =
        owned(original)?.let { Block(it.pairs, it.rules) } ?: Block(emptySet(), emptyList())

    /** 只有对集合的读法；没有块时是「八对全关」。 */
    fun read(original: String): Set<FuzzyPair> = readBlock(original).pairs

    fun algebraFor(pairs: Set<FuzzyPair>): List<String> = FuzzyPinyinRules.algebra(pairs)

    fun patch(
        schemaId: String,
        original: String,
        requested: Set<FuzzyPair>,
        hadFile: Boolean = original.isNotEmpty(),
    ): Result {
        require(schemaId.matches(schemaIdPattern)) { "当前输入方案名称无效" }
        val block = owned(original)
        val current = block?.pairs ?: emptySet()
        if (current == requested) {
            return Result(original, false, requested, block?.rules ?: emptyList())
        }
        val updated =
            if (block == null) {
                insert(original, requested, hadFile)
            } else {
                val outside = remove(original, block)
                if (requested.isEmpty()) {
                    outside
                } else {
                    checkSafeHost(outside)
                    val suffix = if (original[block.end - 1] == '\n') block.eol else ""
                    original.replaceRange(block.start, block.end, render(requested, block.layout, block.eol) + suffix)
                }
            }
        return Result(
            customYaml = updated,
            changed = true,
            pairs = requested,
            rules = if (requested.isEmpty()) emptyList() else algebraFor(requested),
            removesCreatedFile = updated.isEmpty() && block?.layout == Layout.NewHeader,
        )
    }

    private fun remove(original: String, block: Owned): String {
        val before = original.substring(0, block.start)
        val after = original.substring(block.end)
        return when {
            block.layout in listOf(Layout.NewHeader, Layout.EmptyFile) && before == "patch:" + block.eol && after.isEmpty() -> ""
            block.layout == Layout.MissingNewline && before.endsWith(block.eol) && after.isEmpty() ->
                before.dropLast(block.eol.length)
            else -> before + after
        }
    }

    private fun insert(original: String, requested: Set<FuzzyPair>, hadFile: Boolean): String {
        require(requested.isNotEmpty()) { "关闭不写块" }
        val eol = if (original.indexOf('\n').let { it > 0 && original[it - 1] == '\r' }) "\r\n" else "\n"
        if (original.isEmpty()) {
            val layout = if (hadFile) Layout.EmptyFile else Layout.NewHeader
            return "patch:$eol" + render(requested, layout, eol) + eol
        }
        val header = patchHeader.findAll(original).toList().singleOrNull()
        check(header != null) { "无法安全编辑此方案的 patch 段，已保留原文件" }
        checkSafeHost(original)
        val position = header.range.last + 1
        if (position == original.length) {
            return original + eol + render(requested, Layout.MissingNewline, eol) + eol
        }
        val next = position + if (original.startsWith("\r\n", position)) 2 else 1
        val tail = original.substring(next)
        val firstChild = tail.lineSequence().firstOrNull { line -> line.isNotBlank() && !line.trimStart().startsWith('#') }
        check(firstChild == null || !firstChild.first().isWhitespace() ||
            (firstChild.startsWith("  ") && firstChild.getOrNull(2)?.isWhitespace() == false)) {
            "当前 patch 段的缩进无法安全编辑"
        }
        return original.substring(0, next) + render(requested, Layout.Existing, eol) + eol + tail
    }

    private fun checkSafeHost(text: String) {
        check(!ambiguousYaml.containsMatchIn(text) && !foreignAlgebra.containsMatchIn(text)) {
            "此方案已有手工配置的拼写规则，或 patch 格式无法安全编辑"
        }
    }

    private fun owned(original: String): Owned? {
        val starts = startLine.findAll(original).toList()
        val ends = endLine.findAll(original).toList()
        if (starts.isEmpty() && ends.isEmpty()) return null
        val status = "现有模糊音块已自定义或不完整，已保留原文件"
        check(starts.size == 1 && ends.size == 1) { status }
        val start = starts.single().range.first
        val end = ends.single().range.last + 1
        check(start < end) { status }
        val before = original.substring(0, start)
        val header = patchHeader.findAll(before).toList().singleOrNull()
        check(header != null && before.substring(header.range.last + 1).lineSequence().none {
            it.isNotBlank() && !it.first().isWhitespace() && !it.startsWith('#')
        }) { status }
        val content = original.substring(start, end)
        val eol = if (original.startsWith("\r\n", end) || end == original.length && content.contains("\r\n")) "\r\n" else "\n"
        val parsed = parseBlock(content) ?: throw IllegalStateException(status)
        check(parsed.pairs.isNotEmpty()) { status }
        val exclusiveEnd = if (end == original.length) end else end + eol.length
        val nextNode = original.substring(exclusiveEnd).lineSequence().firstOrNull {
            it.isNotBlank() && !it.trimStart().startsWith('#')
        }
        // A YAML comment does not close the list. Anything still nested below the owned key
        // may belong to a later manual edit, so never remove the list header in that situation.
        check(nextNode == null || (nextNode.indexOfFirst { !it.isWhitespace() } <= 2 &&
            !nextNode.trimStart().startsWith("-"))) { status }
        return Owned(start, exclusiveEnd, parsed.pairs, parsed.rules, parsed.layout, eol)
    }

    private data class Parsed(val pairs: Set<FuzzyPair>, val rules: List<String>, val layout: Layout)

    /**
     * 块内容 → (对集合, 真实规则表, 原始布局)。无法识别的块整体拒绝，绝不当成「关闭」丢掉用户内容。
     *
     * 旧版两种块的规则串与八对规则不同，先在 [FuzzyPinyinRules.recover] 里找，
     * 找不到再按旧版的固定规则表认。
     */
    private fun parseBlock(content: String): Parsed? {
        val lines = content.replace("\r\n", "\n").trimEnd('\n').split('\n')
        if (lines.size < 3 || lines.first() != startMarker || lines.last() != endMarker) return null
        var index = 1
        var layout: Layout? = null
        while (index < lines.lastIndex && lines[index].startsWith("#")) {
            layout = when (lines[index]) {
                "# 模糊音文件头：新增" -> Layout.NewHeader
                "# 模糊音文件头：原为空文件" -> Layout.EmptyFile
                "# 模糊音文件头：原无换行" -> Layout.MissingNewline
                else -> return null
            }
            index++
        }
        if (lines.getOrNull(index) != "  speller/algebra/+:") return null
        index++
        val rules = mutableListOf<String>()
        while (index < lines.lastIndex) {
            val line = lines[index]
            if (!line.startsWith("    - ")) return null
            rules += line.removePrefix("    - ")
            index++
        }
        val pairs = FuzzyPinyinRules.recover(rules)
            ?: when (rules) {
                zZh -> setOf(FuzzyPair.Z_ZH)
                legacy -> FuzzyPinyinRules.all()
                else -> return null
            }
        return Parsed(pairs, rules, layout ?: Layout.Existing)
    }

    private fun render(pairs: Set<FuzzyPair>, layout: Layout, eol: String): String {
        val rules = algebraFor(pairs)
        check(rules.isNotEmpty()) { "关闭不生成规则" }
        return buildList {
            add(startMarker)
            when (layout) {
                Layout.Existing -> Unit
                Layout.NewHeader -> add("# 模糊音文件头：新增")
                Layout.EmptyFile -> add("# 模糊音文件头：原为空文件")
                Layout.MissingNewline -> add("# 模糊音文件头：原无换行")
            }
            add("  speller/algebra/+:")
            rules.forEach { add("    - $it") }
            add(endMarker)
        }.joinToString(eol)
    }

    private companion object {
        const val startMarker = "# --- 模糊音由设置页维护，请勿手工编辑 ---"
        const val endMarker = "# --- 模糊音结束 ---"
        val schemaIdPattern = Regex("[A-Za-z0-9_-]+")
        val startLine = Regex("(?m)^" + Regex.escape(startMarker) + "(?=\\r?$)")
        val endLine = Regex("(?m)^" + Regex.escape(endMarker) + "(?=\\r?$)")
        val patchHeader = Regex("(?m)^patch:[ \\t]*(?:#[^\\r\\n]*)?(?=\\r?$)")
        val foreignAlgebra = Regex("(?m)^[ \\t]+[\"']?speller(?:/algebra(?:/[^\"':\\r\\n]*)?)?[\"']?[ \\t]*:")
        val ambiguousYaml = Regex("(?m)^(?:---|\\.\\.\\.|[\"']patch[\"']\\s*:|[ \\t]+(?:<<[ \\t]*:|\\?[ \\t]|\"[^\"]*\\\\))")
    }
}

/** A changed patch is not committed until the caller's deployment barrier succeeds. */
internal suspend fun deployFuzzyPatch(
    previous: ByteArray?,
    next: ByteArray?,
    write: (expected: ByteArray?, content: ByteArray?, restoring: Boolean) -> Unit,
    deploy: suspend (content: ByteArray?, restoring: Boolean) -> Unit,
) {
    write(previous, next, false)
    val receipt = FuzzyWriteReceipt(previous, next)
    try {
        deploy(next, false)
    } catch (failure: Exception) {
        var fileRestored = false
        try {
            write(receipt.written, receipt.original, true)
            fileRestored = true
            deploy(receipt.original, true)
        } catch (rollback: Exception) {
            throw FuzzyDeployFailure(fileRestored, false, failure).apply { addSuppressed(rollback) }
        }
        throw FuzzyDeployFailure(true, true, failure)
    }
}

private data class FuzzyWriteReceipt(val original: ByteArray?, val written: ByteArray?)

internal class FuzzyDeployFailure(
    val fileRestored: Boolean,
    val restored: Boolean,
    cause: Exception,
) : IllegalStateException(
    when {
        restored -> "部署失败，已恢复并重新部署原配置"
        fileRestored -> "部署失败，原配置文件已恢复，未能确认输入引擎已恢复"
        else -> "部署失败，未能确认原配置文件已恢复"
    },
    cause,
)
