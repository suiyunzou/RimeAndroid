// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 随包英文词库的**只读大小写索引**，用于中文模式里的英文候选。
 *
 * 数据来自 `assets/shared/dicts/en.dict.yaml`（`wanxiang_english` 的主词表，与引擎
 * 部署的是同一份文件），只保留**带大小写信息**的词条：
 *
 * * 词条编码（第三列）去掉空格/撇号/连字符后必须全是 `a-z`、长度 3–32；
 * * 词条文字必须与「全小写编码」不同，也就是文字本身带大写、空格或缩写形式
 *   （`ChatGPT`、`GitHub`、`iPhone`、`MacBook`、`GitHubActions`）。
 *
 * 全部小写的普通英文词（`work`、`hello`）不在这里：它们在中文模式下与拼音无法区分，
 * 交给用户的英文模式；本项目只保证「专业词/专有名词」的**词典型大小写**。
 *
 * 索引只回答两件事：**某个小写键对应哪个规范写法**（[canonical]），以及**以某个
 * 小写键为前缀有哪些词**（[withPrefix]，供前缀补全）。查找全部是小写键 + 二分，
 * 不解析正则、不建正则树，按键路径上没有分配以外的成本。
 */
class EnglishWordIndex private constructor(
    /** 升序的小写键（去重）。 */
    private val keys: Array<String>,
    /** 与 [keys] 同序的规范写法。 */
    private val texts: Array<String>,
    /** 与 [keys] 同序的词频，仅用于前缀补全排序。 */
    private val weights: IntArray,
) {
    val size: Int get() = keys.size

    val isEmpty: Boolean get() = keys.isEmpty()

    /** 小写键的规范写法；没有这个词返回 `null`。 */
    fun canonical(key: String): String? {
        if (keys.isEmpty()) return null
        val at = keys.binarySearch(key)
        return if (at >= 0) texts[at] else null
    }

    /**
     * 以 [key] 为前缀的词（**不含** [key] 本身），按词频降序、键长升序取前 [limit] 条。
     *
     * 只在至少命中一条时返回；前缀为空或索引为空时返回空表。
     */
    fun withPrefix(key: String, limit: Int = DEFAULT_LIMIT): List<String> {
        if (key.isEmpty() || limit <= 0 || keys.isEmpty()) return emptyList()
        var at = keys.binarySearch(key)
        if (at < 0) at = -at - 1
        val hits = ArrayList<Int>(8)
        var index = at
        while (index < keys.size && keys[index].startsWith(key)) {
            if (keys[index] != key) hits += index
            index++
        }
        if (hits.isEmpty()) return emptyList()
        hits.sortWith(
            compareByDescending<Int> { weights[it] }
                .thenBy { keys[it].length }
                .thenBy { keys[it] },
        )
        return hits.take(limit).map { texts[it] }
    }

    companion object {
        const val DEFAULT_LIMIT = 2

        /** 键的合法长度（也是能出现英文候选的输入长度范围）。 */
        const val MIN_KEY_LENGTH = 3
        const val MAX_KEY_LENGTH = 32

        val EMPTY: EnglishWordIndex = EnglishWordIndex(emptyArray(), emptyArray(), IntArray(0))

        /**
         * 把词表文字行解析成索引。
         *
         * 接受 Rime 词典正文（`文字<TAB>编码<TAB>词频`）：注释、`---`/`...`、YAML 头
         * （没有制表符的行）一律跳过；坏行跳过而不是抛异常，所以资产被裁剪或换版本时
         * 只会少几个词。
         */
        fun parse(lines: Sequence<String>): EnglishWordIndex {
            // 同一个键可能有多条词条（不同词频）：保留词频最高的那条，等频保留先出现的。
            val best = HashMap<String, Pair<String, Int>>()
            for (line in lines) {
                val fields = line.split('\t', limit = 3)
                if (fields.size < 2) continue
                val text = fields[0]
                val key = keyOfCode(fields[1]) ?: continue
                if (!carriesCase(text, key)) continue
                val weight = fields.getOrNull(2)?.trim()?.toIntOrNull() ?: 0
                val previous = best[key]
                if (previous == null || weight > previous.second) best[key] = text to weight
            }
            if (best.isEmpty()) return EMPTY
            val sortedKeys = best.keys.sorted()
            return EnglishWordIndex(
                keys = sortedKeys.toTypedArray(),
                texts = Array(sortedKeys.size) { best.getValue(sortedKeys[it]).first },
                weights = IntArray(sortedKeys.size) { best.getValue(sortedKeys[it]).second },
            )
        }

        /** 编码 → 小写键；含非字母或长度越界返回 `null`。 */
        fun keyOfCode(code: String): String? {
            val builder = StringBuilder(code.length)
            for (ch in code) {
                when {
                    ch in 'a'..'z' -> builder.append(ch)
                    ch in 'A'..'Z' -> builder.append(ch.lowercaseChar())
                    ch == ' ' || ch == '\'' || ch == '-' -> Unit
                    else -> return null
                }
            }
            if (builder.length < MIN_KEY_LENGTH || builder.length > MAX_KEY_LENGTH) return null
            return builder.toString()
        }

        /**
         * 词条是否带大小写信息：文字与全小写键不同，且首字符是字母或数字。
         *
         * 排除 `'tis`、`-ism` 这类以标点开头的词条（它们既不像专业词，键也容易和普通
         * 输入撞上）。
         */
        fun carriesCase(text: String, key: String): Boolean {
            if (text.isEmpty() || text == key) return false
            if (!text[0].isLetterOrDigit()) return false
            if (!text.any { it in 'A'..'Z' } && ' ' !in text) return false
            return text.length <= 48
        }
    }
}
