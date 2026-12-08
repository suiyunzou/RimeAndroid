// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class FuzzyPinyinRulesTest : FunSpec({
    val all = FuzzyPair.entries.toSet()

    test("each pair generates both directions and the full set is stable") {
        FuzzyPair.entries.forEach { pair ->
            pair.rules.size shouldBe 2
            pair.rules.forEach { it.startsWith("derive/") shouldBe true }
        }
        val algebra = FuzzyPinyinRules.algebra(all)
        algebra.size shouldBe 16
        algebra.toSet().size shouldBe 16
        // 规范顺序：先声母对，再前后鼻音；同一对的两条规则相邻。
        algebra.take(2) shouldBe FuzzyPair.Z_ZH.rules
        algebra.takeLast(2) shouldBe FuzzyPair.EN_ENG.rules
        FuzzyPinyinRules.algebra(emptySet()) shouldBe emptyList()
    }

    test("every subset survives algebra and recover round trips") {
        for (mask in 0 until (1 shl FuzzyPair.entries.size)) {
            val pairs = FuzzyPair.entries.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet()
            FuzzyPinyinRules.recover(FuzzyPinyinRules.algebra(pairs)) shouldBe pairs
        }
        FuzzyPinyinRules.recover(emptyList()) shouldBe emptySet()
    }

    test("hand edited or partial rule lists are not recognised") {
        FuzzyPinyinRules.recover(listOf("derive/^zh([a-z]+)$/z\$1/")) shouldBe null
        FuzzyPinyinRules.recover(listOf("derive/^x([a-z]+)$/y\$1/")) shouldBe null
        val reversed = FuzzyPinyinRules.algebra(setOf(FuzzyPair.Z_ZH)).reversed()
        FuzzyPinyinRules.recover(reversed) shouldBe null
        val duplicated = FuzzyPinyinRules.algebra(setOf(FuzzyPair.N_L)) + FuzzyPair.N_L.rules.first()
        FuzzyPinyinRules.recover(duplicated) shouldBe null
    }

    test("encoding is ordered, tolerant and readable") {
        FuzzyPinyinRules.encode(emptySet()) shouldBe FuzzyPinyinRules.OFF
        FuzzyPinyinRules.encode(setOf(FuzzyPair.EN_ENG, FuzzyPair.Z_ZH)) shouldBe "z_zh,en_eng"
        FuzzyPinyinRules.parse("z_zh,en_eng") shouldBe setOf(FuzzyPair.Z_ZH, FuzzyPair.EN_ENG)
        FuzzyPinyinRules.parse(" n_l , unknown ,,") shouldBe setOf(FuzzyPair.N_L)
        FuzzyPinyinRules.parse(null) shouldBe emptySet()
        FuzzyPinyinRules.parse(FuzzyPinyinRules.OFF) shouldBe emptySet()
        FuzzyPinyinRules.summary(emptySet()) shouldBe "未开启"
        FuzzyPinyinRules.summary(setOf(FuzzyPair.Z_ZH, FuzzyPair.N_L)) shouldBe "2 对已开启"
    }
})
