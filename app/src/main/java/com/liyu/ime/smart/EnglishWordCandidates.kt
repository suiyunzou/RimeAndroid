// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.util.Locale

/**
 * 中文模式下的英文词候选：整串英文词、中英混排补全、以及候选里英文段的大小写归一。
 *
 * 三条规则共同保证「不给正常打字添乱」：
 *
 * 1. **只认不成拼音的串**。[isEnglishLookupKey] 要求整串字母不能被完整切成拼音音节：
 *    `chatgpt`（`cha`+`t` 断）、`github`（`gi` 开头）、`iphone`（`i` 开头）成立；
 *    `you`、`nihao`、`zhongguo` 能整串切开，永远不会出现英文候选，候选顺序不变。
 * 2. **只认带大小写信息的词条**（见 [EnglishWordIndex]）：`ChatGPT`、`GitHub`、
 *    `iPhone`、`MacBook` 这类专业词/专有名词。全小写普通词仍归英文模式。
 * 3. **混排只补「缓存里的中文首选 + 尾部英文词」**：小写输入没有大写段可分割，
 *    引擎无法把 `iphone` 当成一个英文词元，所以这里用前几帧首选中文候选做前缀缓存
 *    （[MixedCompositionFrames]），尾部命中英文词时合成一条**可一次提交**的候选。
 *    含大写字母的输入不插混排候选——那条路由原生 `liyu_mixed_caps_*` 负责，只做
 *    大小写归一（[canonicalSubstitute]），避免两条通道抢同一个输入。
 */
object EnglishWordCandidates {
    /** 一轮最多插几条英文候选（含混排），别把候选条占满。 */
    const val MAX_ROWS = 3

    /** 能出现英文候选的输入长度范围（与 [EnglishWordIndex] 的键长一致）。 */
    const val MIN_INPUT_LENGTH = EnglishWordIndex.MIN_KEY_LENGTH
    const val MAX_INPUT_LENGTH = EnglishWordIndex.MAX_KEY_LENGTH

    /** 前缀缓存最多留几帧。 */
    const val MAX_FRAMES = 8

    /** 一条候选的来源，便于日志与单测断言。 */
    enum class Kind {
        /** 整串就是一个英文词（`chatgpt` → `ChatGPT`）。 */
        WORD,

        /** 整串是某个英文词的前缀（`chatg` → `ChatGPT`）。 */
        COMPLETION,

        /** 缓存里的中文首选 + 尾部英文词（`wodeiphone` → `我的iPhone`）。 */
        MIXED,
    }

    data class Suggestion(val text: String, val kind: Kind)

    /**
     * 组合串归一成小写字母键；含拉丁字母以外的字符（汉字、数字、标点）返回 `null`。
     *
     * 与引擎的 preedit 打交道：万象把音节用空格或撇号分开（`wo de i phone`），
     * 判断「整串是什么」时必须先去掉分隔符。
     */
    fun keyOf(preedit: String?): String? {
        val text = preedit.orEmpty().replace(SOFT_CURSOR, "")
        if (text.isEmpty()) return null
        val builder = StringBuilder(text.length)
        for (ch in text) {
            when {
                ch in 'a'..'z' -> builder.append(ch)
                ch in 'A'..'Z' -> builder.append(ch.lowercaseChar())
                ch == ' ' || ch == '\'' -> Unit
                else -> return null
            }
        }
        if (builder.isEmpty()) return null
        return builder.toString()
    }

    /** 组合里是否有大写字母（有就是原生大写混排路径，见类注释第 3 条）。 */
    fun hasUpperCase(preedit: String?): Boolean = preedit.orEmpty().any { it in 'A'..'Z' }

    /**
     * 这个键是否值得查英文词：长度合法、纯小写字母、且**不能整串切成拼音**。
     *
     * 最后一条是关键：[PinyinSyllables.isSplittable] 为真时（`you`、`nihao`、
     * `zhongguo`、`shanghai`）说明用户打的是拼音，英文候选一律不插。
     */
    fun isEnglishLookupKey(key: String): Boolean {
        if (key.length < MIN_INPUT_LENGTH || key.length > MAX_INPUT_LENGTH) return false
        if (key.any { it !in 'a'..'z' }) return false
        return !PinyinSyllables.isSplittable(key)
    }

    /**
     * 这一帧该插的英文候选（按展示顺序）。
     *
     * @param frames 前缀缓存快照（[MixedCompositionFrames.snapshot]）。
     * @param index 随包英文词索引；为空时只返回空表。
     */
    fun suggestions(
        preedit: String?,
        frames: List<MixedCompositionFrames.Frame>,
        index: EnglishWordIndex,
        limit: Int = MAX_ROWS,
    ): List<Suggestion> {
        if (limit <= 0 || index.isEmpty) return emptyList()
        val key = keyOf(preedit) ?: return emptyList()
        if (hasUpperCase(preedit)) return emptyList()
        val rows = ArrayList<Suggestion>(limit)
        rows += wholeRows(key, index, limit)
        // 整串命中（精确或前缀补全）时不再给混排：`chatgpt` 的 `cha`+`gpt` 虽然能拼出
        // 「插图GPT」，但正确答案就是整串 `ChatGPT`，多一条只会挤占候选条。
        if (rows.isEmpty()) rows += mixedRows(key, frames, index, limit)
        return rows.distinctBy { it.text }.take(limit)
    }

    /** 整串英文候选：精确命中优先，其次前缀补全。 */
    fun wholeRows(key: String, index: EnglishWordIndex, limit: Int = MAX_ROWS): List<Suggestion> {
        if (limit <= 0 || !isEnglishLookupKey(key)) return emptyList()
        val out = ArrayList<Suggestion>(limit)
        index.canonical(key)?.let { out += Suggestion(it, Kind.WORD) }
        if (out.size < limit) {
            index.withPrefix(key, limit - out.size).forEach { out += Suggestion(it, Kind.COMPLETION) }
        }
        return out
    }

    /**
     * 中英混排候选：从**最长尾部**往回找（等价于最短的中文前缀），尾部必须是完整的
     * 英文词。
     *
     * `wodeiphone` 的缓存里有 `wode → 我的` 与 `wodei → 我得`，只有 `iphone` 是词，
     * 于是给出 `我的iPhone`；`nihaoiphone` 给出 `你好iPhone`。中文前缀必须是纯汉字，
     * 尾部必须长度 ≥ [MIN_INPUT_LENGTH]，所以不会把一两个字母的尾巴拼进来。
     */
    fun mixedRows(
        key: String,
        frames: List<MixedCompositionFrames.Frame>,
        index: EnglishWordIndex,
        limit: Int = MAX_ROWS,
    ): List<Suggestion> {
        if (limit <= 0 || frames.isEmpty() || key.length <= MIN_INPUT_LENGTH) return emptyList()
        val hits = ArrayList<Pair<String, Int>>(2)
        for (frame in frames) {
            val prefix = frame.key
            if (prefix.length >= key.length || !key.startsWith(prefix)) continue
            if (!isPureChinese(frame.chinese)) continue
            val tail = key.substring(prefix.length)
            if (tail.length < MIN_INPUT_LENGTH) continue
            val text = index.canonical(tail) ?: continue
            hits += (frame.chinese + text) to tail.length
        }
        if (hits.isEmpty()) return emptyList()
        return hits.sortedByDescending { it.second }
            .map { Suggestion(it.first, Kind.MIXED) }
            .distinctBy { it.text }
            .take(limit)
    }

    /**
     * 候选文字里英文段的大小写归一：返回改写后的文字，没有可改的地方返回 `null`。
     *
     * 只处理**连续 ASCII 字母**段（长度 3–32），把段内全小写的键查到规范写法后替换；
     * 规范写法必须是单个词（不含空格），否则 `GitHubActions` 会被换成
     * `GitHub Actions` 插进句子中间。同段大小写已一致时不动。
     */
    fun canonicalSubstitute(text: String, index: EnglishWordIndex): String? {
        if (index.isEmpty) return null
        var builder: StringBuilder? = null
        var copied = 0
        var wrote = false
        var at = 0
        while (at <= text.length) {
            val start = runStart(text, at) ?: break
            var end = start
            while (end < text.length && isAsciiLetter(text[end])) end++
            val run = text.substring(start, end)
            at = end
            if (run.length < MIN_INPUT_LENGTH || run.length > MAX_INPUT_LENGTH) continue
            val canonical = index.canonical(run.lowercase(Locale.ROOT)) ?: continue
            if (canonical == run || canonical.any { it == ' ' } || canonical.length > MAX_INPUT_LENGTH) continue
            val current = builder ?: StringBuilder(text.length + 4).also { builder = it }
            current.append(text, copied, start)
            current.append(canonical)
            copied = end
            wrote = true
        }
        if (!wrote) return null
        return (builder ?: return null).append(text, copied, text.length).toString()
    }

    /**
     * 空格键的改写提交判定：**高亮行被大小写归一顶替过、且这一帧仍是屏幕上的那一帧**
     * 时才把改写文本交回调用方；否则返回 `null`，空格照旧交给引擎。
     *
     * 抽成纯函数是为了让「哪些情况走改写、哪些情况保持原语义」可被 JVM 单测覆盖：
     *
     * * [highlighted] 是引擎当前高亮下标（空格本来会提交的那一行），不是显示位置；
     * * [frameCurrent] 由调用方用 `CandidateContext.isCurrentPage()` 与组合一致性算出来，
     *   列表刷新中/高亮未定时为 `false`，此时宁可退回引擎，也不提交没看到的文本。
     */
    fun spaceCommitText(
        highlighted: Int,
        frameCurrent: Boolean,
        corrected: (Int) -> String?,
    ): String? = if (!frameCurrent || highlighted < 0) null else corrected(highlighted)

    /**
     * 第一枚显示行是本地英文注入行时，空格提交它。
     *
     * 只认 `index = -1` 且 `dropsComposition` 的英文词/中英混排行；符号、日期时间、
     * 数字与词联想行都不是「英文注入」，它们的空格语义保持改造前（提交引擎第一枚）。
     * 帧不成立时返回 `null`，空格回到引擎语义。
     */
    fun firstRowSpaceCommit(
        frameCurrent: Boolean,
        firstRowInjectedEnglish: Boolean,
        firstRowText: String?,
    ): String? = if (frameCurrent && firstRowInjectedEnglish && !firstRowText.isNullOrEmpty()) firstRowText else null

    /** 纯汉字（允许数字、空格、标点外的一个到多个 CJK 字符），长度 1–8。 */
    fun isPureChinese(text: String): Boolean {
        if (text.isEmpty() || text.length > 8) return false
        return text.all { isCjk(it.code) }
    }

    private fun runStart(text: String, from: Int): Int? {
        var at = from
        while (at < text.length) {
            if (isAsciiLetter(text[at]) && (at == 0 || !isAsciiLetter(text[at - 1]))) return at
            at++
        }
        return null
    }

    private fun isAsciiLetter(ch: Char): Boolean = ch in 'a'..'z' || ch in 'A'..'Z'

    private fun isCjk(code: Int): Boolean = when {
        code == 0x3007 -> true
        code in 0x3400..0x4DBF -> true
        code in 0x4E00..0x9FFF -> true
        code in 0xF900..0xFAFF -> true
        code in 0x20000..0x2FA1F -> true
        code in 0x30000..0x3134F -> true
        else -> false
    }

    private const val SOFT_CURSOR = "\u2038"
}

/**
 * 组合前缀缓存：最近几帧「归一输入 → 该帧首选中文候选」。
 *
 * 只保存**当前输入的前缀**帧：新键不是旧键的延续时（退格、改字、重新开始）把不符合
 * 的帧丢掉；条数有界（[EnglishWordCandidates.MAX_FRAMES]），每帧一次哈希写入。
 */
class MixedCompositionFrames(private val maxFrames: Int = EnglishWordCandidates.MAX_FRAMES) {
    data class Frame(val key: String, val chinese: String)

    private val frames = LinkedHashMap<String, String>()

    /** 记录一帧；`key` 为 null（组合结束或不是纯字母）时清空。 */
    fun record(key: String?, chinese: String?) {
        if (key == null || key.isEmpty()) {
            frames.clear()
            return
        }
        if (key.length > EnglishWordCandidates.MAX_INPUT_LENGTH) {
            frames.clear()
            return
        }
        frames.keys.removeAll { candidate -> !key.startsWith(candidate) }
        if (chinese != null && chinese.isNotEmpty()) frames[key] = chinese
        while (frames.size > maxFrames) {
            val eldest = frames.keys.firstOrNull() ?: break
            frames.remove(eldest)
        }
    }

    fun snapshot(): List<Frame> = frames.map { Frame(it.key, it.value) }

    fun clear() = frames.clear()
}
