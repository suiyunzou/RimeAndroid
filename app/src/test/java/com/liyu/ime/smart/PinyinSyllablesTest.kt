// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 音节表的两个判定：[PinyinSyllables.isSplittable]（成不成拼音）与最少音节切分。
 *
 * 最少音节数是引擎自己的口径（librime 音节格的 `Analyze(input).prefix[len]`），
 * 候选长度上界直接用它，所以这里的期望值是「引擎会怎么切」，不是「能怎么切」。
 */
class PinyinSyllablesTest : FunSpec({
    test("最少音节切分：多音节串按最省切法算") {
        PinyinSyllables.minSplitCount("enen") shouldBe 2 // en+en，不是 e+ne+en
        PinyinSyllables.minSplitCount("enne") shouldBe 2 // en+ne
        PinyinSyllables.minSplitCount("zongguo") shouldBe 2
        PinyinSyllables.minSplitCount("nihaoma") shouldBe 3
        PinyinSyllables.minSplitCount("you") shouldBe 1
        PinyinSyllables.minSplitCount("xian") shouldBe 1 // 也可能读 xi'an，单音节信息不足
    }

    test("最少音节切分：切不开、空串、非 a-z、超长都给 0") {
        listOf("chatgpt", "", "123", "Wo", "ni hao", "zhong guo", "a".repeat(65)).forEach { input ->
            PinyinSyllables.minSplitCount(input) shouldBe 0
        }
    }

    test("isSplittable 与最少音节切分同源：>0 即可切分") {
        listOf("nihao", "you", "zongguo", "enen", "a").forEach {
            PinyinSyllables.isSplittable(it) shouldBe true
            (PinyinSyllables.minSplitCount(it) > 0) shouldBe true
        }
        listOf("chatgpt", "github", "wo,", "").forEach {
            PinyinSyllables.isSplittable(it) shouldBe false
            (PinyinSyllables.minSplitCount(it) > 0) shouldBe false
        }
    }
})
