// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 「忘记」菜单的族门控。
 *
 * 判错的后果只有两种：给了一个删不动的入口（旧 bug），或者少给一个本可以删的入口。
 * 这里把两条边界都钉住。
 */
class CandidateForgettingTest : FunSpec({
    fun family(text: String, comment: String = "", engineIndexed: Boolean = true, forgetKey: String? = null) =
        CandidateForgetting.familyOf(text, comment, engineIndexed, forgetKey)

    test("数字联想行按记忆 key 删除") {
        family("98765432101", "记忆", engineIndexed = false, forgetKey = "98765432101") shouldBe
            CandidateForgetting.Family.NumberMemory
    }

    test("引擎词库词可以忘记") {
        family("你好") shouldBe CandidateForgetting.Family.UserWord
        family("hello") shouldBe CandidateForgetting.Family.UserWord
        family("一") shouldBe CandidateForgetting.Family.UserWord
    }

    test("宿主合成的符号行没有可删的存储") {
        family("+", engineIndexed = false) shouldBe CandidateForgetting.Family.None
        family("08:05", engineIndexed = false) shouldBe CandidateForgetting.Family.None
    }

    test("纠错与整句行不显示删除项") {
        family("你好", "\u2063local:correction|nihao|ni hao") shouldBe CandidateForgetting.Family.None
        family("你好", "\u2063local:sentence|nihao|ni hao") shouldBe CandidateForgetting.Family.None
    }

    test("表情候选不显示删除项") {
        family("😀") shouldBe CandidateForgetting.Family.None
        family("🇨🇳") shouldBe CandidateForgetting.Family.None
    }

    test("纯标点不显示删除项") {
        family("，") shouldBe CandidateForgetting.Family.None
        family("。") shouldBe CandidateForgetting.Family.None
        family("……") shouldBe CandidateForgetting.Family.None
        family("——") shouldBe CandidateForgetting.Family.None
        family("【】") shouldBe CandidateForgetting.Family.None
        family("·") shouldBe CandidateForgetting.Family.None
        family(",") shouldBe CandidateForgetting.Family.None
    }

    test("含字母或汉字的候选不算纯标点") {
        CandidateForgetting.isPunctuationOnly("A，") shouldBe false
        CandidateForgetting.isPunctuationOnly("好。") shouldBe false
        CandidateForgetting.isPunctuationOnly("12。") shouldBe false
        CandidateForgetting.isPunctuationOnly("") shouldBe false
    }
})
