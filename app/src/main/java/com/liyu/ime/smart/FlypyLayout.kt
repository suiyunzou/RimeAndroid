// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.text.Normalizer
import java.util.Locale

/** Xiaohe double-pinyin key mapping, shared by key hints and the offline trainer. */
object FlypyLayout {
    const val SCHEMA_ID = "wanxiang_flypy"
    const val FULL_PINYIN_SCHEMA_ID = "wanxiang"
    val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val finals = mapOf(
        "a" to 'a', "o" to 'o', "e" to 'e', "i" to 'i', "u" to 'u', "v" to 'v',
        "ai" to 'd', "ei" to 'w', "ui" to 'v', "ao" to 'c', "ou" to 'z', "iu" to 'q',
        "ie" to 'p', "ue" to 't', "ve" to 't', "er" to 'r', "an" to 'j', "en" to 'f',
        "in" to 'b', "un" to 'y', "vn" to 'y', "ang" to 'h', "eng" to 'g', "ing" to 'k',
        "ong" to 's', "ia" to 'x', "ua" to 'x', "iao" to 'n', "ian" to 'm',
        "uan" to 'r', "van" to 'r', "iang" to 'l', "uang" to 'l', "uai" to 'k', "iong" to 's', "uo" to 'o',
    )
    private val hints = mapOf(
        'q' to "iu", 'w' to "ei", 'e' to "e", 'r' to "uan", 't' to "ue/üe",
        'y' to "un", 'u' to "sh/u", 'i' to "ch/i", 'o' to "uo/o", 'p' to "ie", 'a' to "a",
        's' to "ong/iong", 'd' to "ai", 'f' to "en", 'g' to "eng", 'h' to "ang", 'j' to "an",
        'k' to "ing/uai", 'l' to "iang/uang", 'z' to "ou", 'x' to "ia/ua", 'c' to "ao",
        'v' to "zh/ui/ü", 'b' to "in", 'n' to "iao", 'm' to "ian",
    )

    fun hintFor(key: Char): String = hints[key.lowercaseChar()].orEmpty()

    fun encodeSyllable(input: String): String? {
        val normalized = Normalizer.normalize(input.lowercase(Locale.ROOT).replace("u:", "v").replace(Regex("[üǖǘǚǜ]"), "v"), Normalizer.Form.NFD)
            .replace(Regex("[\\p{M}1-5]"), "")
        val syllable = when (normalized) { "n" -> "en"; "ng" -> "eng"; "m" -> "me"; else -> normalized }
        if (syllable.isEmpty() || syllable.any { it !in 'a'..'z' }) return null
        if (syllable.first() in "aoe") {
            if (syllable.length == 1) return syllable.repeat(2)
            if (syllable in setOf("ai", "an", "ao", "ei", "en", "er", "ou")) return syllable
            return finals[syllable]?.let { "${syllable.first()}$it" }
        }
        val initial = listOf("zh", "ch", "sh").firstOrNull { syllable.startsWith(it) } ?: syllable.take(1)
        val initialKey = when (initial) { "zh" -> 'v'; "ch" -> 'i'; "sh" -> 'u'; else -> initial.first() }
        val finalKey = finals[syllable.drop(initial.length)] ?: return null
        return "$initialKey$finalKey"
    }

    data class Exercise(val word: String, val pinyin: String) {
        val code: String get() = pinyin.split(' ').joinToString("") { requireNotNull(encodeSyllable(it)) }
    }
    val exercises = listOf(
        Exercise("你好", "ni hao"), Exercise("中国", "zhong guo"), Exercise("双拼", "shuang pin"),
        Exercise("小鹤", "xiao he"), Exercise("学习", "xue xi"), Exercise("输入", "shu ru"),
        Exercise("北京", "bei jing"), Exercise("朋友", "peng you"), Exercise("安全", "an quan"),
        Exercise("快乐", "kuai le"), Exercise("女儿", "nv er"), Exercise("旅行", "lv xing"),
        Exercise("谢谢", "xie xie"), Exercise("时间", "shi jian"), Exercise("工作", "gong zuo"),
        Exercise("明天", "ming tian"), Exercise("天气", "tian qi"), Exercise("电脑", "dian nao"),
        Exercise("手机", "shou ji"), Exercise("欢迎", "huan ying"),
    )
}
