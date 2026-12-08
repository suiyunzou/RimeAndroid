// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.text.Normalizer
import java.util.Locale

/**
 * 汉字到无调读音集合的只读表，数据来自 `assets/candidate-policy/pinyin-readings.txt`。
 *
 * 存在的理由只有一个：导入词库时校验「词语」和「码」是否真的对应。此前
 * [LocalDictionaryParser] 只检查码的字符集（`[a-z ]+`），于是列错位的词包能把任意
 * 字词挂到 `nihaoma` 这种常用码上；而导入通道的 quality 基数是 99
 * （`local_dictionary_translator.cc` 的 `kImportedQualityBase`），一旦挂上就会压过
 * 正常候选。这就是「输入 ni'hao'ma 却出现 你看好吗 / 呱 / 叽」这类现象的唯一入口。
 *
 * 本类保持纯 Kotlin，不引用 Android 类型，便于 JVM 单测；读取 asset 的入口在
 * [LocalDictionaryReadings]。
 */
class PinyinReadings private constructor(private val table: Map<Char, Set<String>>) {

    val size: Int get() = table.size

    fun readingsOf(char: Char): Set<String>? = table[char]

    /**
     * 校验词语与规范化后的码是否对应。
     *
     * @param code 已经过 [normalizeCode] 处理（小写、去声调、空格分隔音节）。
     * @return null 表示通过；否则返回可直接展示给用户的原因。
     */
    fun mismatch(text: String, code: String): String? {
        val units = readingUnits(text) ?: return "词语含控制字符"
        if (units.isEmpty()) return "词语里没有可读音的字"
        val syllables = code.split(' ').filter { it.isNotEmpty() }
        if (syllables.size != units.size) {
            return "音节数 ${syllables.size} 与词语的读音单元数 ${units.size} 不符"
        }
        if (table.isEmpty()) return null
        for ((index, unit) in units.withIndex()) {
            val syllable = syllables[index]
            when (unit) {
                is Unit.Han -> {
                    // 表里没有的字不做判断：宁可放过，也不能把生僻字的正确词条挡在门外。
                    val allowed = table[unit.char] ?: continue
                    if (syllable !in allowed) {
                        return "「${unit.char}」的读音不含 $syllable（可读 ${allowed.sorted().joinToString("/")}）"
                    }
                }
                is Unit.Latin -> if (!syllable.startsWith(unit.lower)) {
                    return "「${unit.raw}」的码应以 ${unit.lower} 开头，实际是 $syllable"
                }
                // 读音表不覆盖的字：占一个单元，但不做读音比对。
                is Unit.Unspecified -> {
                }
            }
        }
        return null
    }

    /**
     * 「我的词条」手动词条的校验：允许全拼、简拼与混拼。
     *
     * 与 [mismatch] 分开是刻意的。导入通道是批量的、可能整列错位，必须逐字对齐读音表；
     * 手动词条是用户给自己写的词，写成简拼 `lj` 或 `l j` 都合理，不该被结构校验挡住。
     * 翻译器（`local_dictionary_translator.cc`）是按「整串去掉空格」精确匹配的，码里分几段
     * 只影响用户以后怎么打，不影响候选能不能出来，所以这里放宽是安全的。
     *
     * 规则：
     * 1. 只写一段字母时按简拼放行（`lj`、`xinghe` 都算）；
     * 2. 写多段时要求段数与字数一致；
     * 3. 每段可以是该字任一读音的完整拼写，也可以是它的前缀（`l` → `li`）。
     *
     * @param code 已经过 [normalizeCode] 处理（小写、去声调、空格分隔音节）。
     * @return null 表示通过；否则返回可直接展示给用户的原因。
     */
    fun manualEntryProblem(text: String, code: String): String? {
        val units = readingUnits(text) ?: return "词语含控制字符"
        if (units.isEmpty()) return "词语里没有可读音的字"
        val syllables = code.split(' ').filter { it.isNotEmpty() }
        if (syllables.isEmpty()) return "还没写拼音，例如 li jian、lj 或 l j"
        // 简拼/整串混拼：一段字母对应整个词，不做逐字比对。
        if (syllables.size == 1) return null
        if (syllables.size != units.size) {
            val initials = syllables.joinToString("") { it.take(1) }
            return "拼音写了 ${syllables.size} 段，词有 ${units.size} 个字：" +
                "可以合成一段简拼（如 $initials），或按字写成 ${units.size} 段（如 li jian）"
        }
        if (table.isEmpty()) return null
        for ((index, unit) in units.withIndex()) {
            val syllable = syllables[index]
            when (unit) {
                is Unit.Han -> {
                    // 表里没有的字不做判断：宁可放过，也不能把生僻字的正确词条挡在门外。
                    val allowed = table[unit.char] ?: continue
                    if (allowed.none { it == syllable || it.startsWith(syllable) }) {
                        return "「${unit.char}」读不出 $syllable（可读 ${allowed.sorted().joinToString("/")}）；" +
                            "也可以只写首字母"
                    }
                }
                is Unit.Latin -> if (!syllable.startsWith(unit.lower)) {
                    return "「${unit.raw}」的码应以 ${unit.lower} 开头，实际是 $syllable"
                }
                is Unit.Unspecified -> {
                }
            }
        }
        return null
    }

    /**
     * 由读音表拼出全拼：每个汉字取读音表里的第一个读音，拉丁字母原样保留。
     *
     * 用于「用户写简拼时另存一份全拼」：翻译器按整串精确匹配，只有 `lj` 一条时输入
     * `lijian` 出不来，补一条全拼两条都能中。查不到读音就返回 null——宁可不给备用码，
     * 也不写一个错的。
     */
    fun fullPinyin(text: String): String? {
        if (table.isEmpty()) return null
        val units = readingUnits(text) ?: return null
        if (units.isEmpty()) return null
        val parts = ArrayList<String>(units.size)
        for (unit in units) {
            when (unit) {
                is Unit.Han -> parts += table[unit.char]?.firstOrNull() ?: return null
                is Unit.Latin -> parts += unit.lower
                is Unit.Unspecified -> return null
            }
        }
        return parts.joinToString(" ")
    }

    companion object {
        /** 没有读音表时只做结构校验。 */
        val EMPTY = PinyinReadings(emptyMap())

        private const val SEPARATOR = '\t'

        /** 解析生成文件；`#` 注释与空行忽略。格式：`<汉字>\t<读音> <读音> ...`。 */
        fun parse(lines: Sequence<String>): PinyinReadings {
            val table = HashMap<Char, Set<String>>(8192)
            for (raw in lines) {
                val line = raw.trimEnd('\r')
                if (line.isEmpty() || line.startsWith('#')) continue
                if (line.length < 3 || line[1] != SEPARATOR) continue
                val char = line[0]
                if (!isIdeograph(char)) continue
                val readings = line.substring(2).trim().split(' ')
                    .filter { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }
                    .toSet()
                if (readings.isEmpty()) continue
                table[char] = (table[char] ?: emptySet()) + readings
            }
            return PinyinReadings(table)
        }

        /** 词语到读音单元的切分：一个汉字一个单元，连续 ASCII 字母数字算一个单元。 */
        internal fun readingUnits(text: String): List<Unit>? {
            val units = ArrayList<Unit>(text.length)
            val latin = StringBuilder()
            fun flushLatin() {
                if (latin.isNotEmpty()) {
                    val raw = latin.toString()
                    units += Unit.Latin(raw, raw.lowercase(Locale.ROOT))
                    latin.setLength(0)
                }
            }
            var index = 0
            while (index < text.length) {
                val codePoint = text.codePointAt(index)
                val width = Character.charCount(codePoint)
                val char = text[index]
                when {
                    Character.isISOControl(codePoint) -> return null
                    width == 2 && isSupplementaryIdeograph(codePoint) -> {
                        // 扩展 B 及以后：读音表不覆盖，但仍算一个读音单元，只放行不校验。
                        flushLatin()
                        units += Unit.Unspecified
                    }
                    width == 2 -> flushLatin() // emoji 之类既不是字也不构成单元
                    isIdeograph(char) -> {
                        flushLatin()
                        units += Unit.Han(char)
                    }
                    char.code < 128 && char.isLetterOrDigit() -> latin.append(char)
                    // 空格、间隔号、连字符、标点都不构成读音单元。
                    else -> flushLatin()
                }
                index += width
            }
            flushLatin()
            return units
        }

        /** 代理对表示的 CJK 扩展区。 */
        private fun isSupplementaryIdeograph(codePoint: Int): Boolean =
            codePoint in 0x20000..0x2A6DF || codePoint in 0x2A700..0x2EBEF ||
                codePoint in 0x30000..0x3134F

        /**
         * 汉字判定，覆盖 CJK 统一表意文字、扩展 A、兼容表意文字与 `〇`。
         * 扩展 B 及以后（代理对）不在 BMP 范围内，按「不可读音」跳过。
         */
        internal fun isIdeograph(char: Char): Boolean = when (char) {
            in '\u4E00'..'\u9FFF', in '\u3400'..'\u4DBF', in '\uF900'..'\uFAFF', '\u3007' -> true
            else -> false
        }

        /** 与 `scripts/gen-pinyin-readings.py` 完全一致的单音节规范化。 */
        fun normalizeSyllable(syllable: String): String {
            val lower = syllable.trim().lowercase(Locale.ROOT)
                .replace("u:", "v")
                .replace('ü', 'v').replace('ǖ', 'v').replace('ǘ', 'v')
                .replace('ǚ', 'v').replace('ǜ', 'v')
            val stripped = Normalizer.normalize(lower, Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")
            return stripped.replace(Regex("[1-5]+$"), "")
        }

        /** 整串规范化：`nǐ hǎo ma` / `ni3 hao3 ma` / `ni'hao'ma` 都归一到 `ni hao ma`。 */
        fun normalizeCode(input: String): String {
            val toned = input.trim().lowercase(Locale.ROOT)
                .replace("u:", "v")
                .replace('ü', 'v').replace('ǖ', 'v').replace('ǘ', 'v')
                .replace('ǚ', 'v').replace('ǜ', 'v')
            return Normalizer.normalize(toned, Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")
                .replace(Regex("[1-5](?=[ '\\s]|$)"), "")
                .replace("'", " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
    }

    internal sealed class Unit {
        data class Han(val char: Char) : Unit()
        data class Latin(val raw: String, val lower: String) : Unit()
        object Unspecified : Unit()
    }
}
