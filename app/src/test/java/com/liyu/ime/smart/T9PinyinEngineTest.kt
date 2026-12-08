package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe

class T9PinyinEngineTest : FunSpec({
    test("real syllables and ambiguity") {
        T9PinyinEngine.candidates("64") shouldContain "ni"
        T9PinyinEngine.candidates("426") shouldContain "hao"
        T9PinyinEngine.candidates("744") shouldContain "shi"
        T9PinyinEngine.candidates("58") shouldContain "lv"
    }
    test("empty invalid and bounded input") {
        listOf("", "1", "0", "123", "abcdef", "2345678").forEach { T9PinyinEngine.candidates(it) shouldBe emptyList() }
        T9PinyinEngine.encode("ZHUANG") shouldBe "948264"
    }
    test("九宫格只送纯字母：模糊拼音的 derive 规则看到与全拼完全相同的输入") {
        // 模糊音是写进方案 speller/algebra 的 derive 规则，作用在引擎收到的拼写上；九宫格
        // 只要保证送进去的永远是纯小写字母（不含数字、不含声调），八对模糊音就与全键盘一致。
        val digits = listOf("64", "94", "744", "64426", "2426", "436", "94326", "644269")
        digits.forEach { code ->
            val spelling = T9PinyinEngine.spell(code)
            spelling.all { it in 'a'..'z' } shouldBe true
            T9PinyinEngine.segment(code).all { segment -> segment.spelling.all { it in 'a'..'z' } } shouldBe true
        }
    }
    test("一两键的默认切分只看常用度，不因模糊音扩展而改变首选字母数") {
        // 首键是声母（不展开成完整音节），两键才给完整音节：模糊音改的是引擎内的候选，
        // 不改这里送给引擎的字母个数，所以常用字的候选位次不会被九宫格自己顶下去。
        T9PinyinEngine.spell("6") shouldBe "m"
        T9PinyinEngine.spell("64") shouldBe "ni"
        T9PinyinEngine.spell("9") shouldBe "w"
        T9PinyinEngine.spell("94") shouldBe "yi"
        T9PinyinEngine.spell("64").length shouldBe 2
        T9PinyinEngine.spell("94").length shouldBe 2
    }
    test("字母计数只数拼音字母，分隔符与汉字不算") {
        T9PinyinEngine.letterCount("ni'hao") shouldBe 5
        T9PinyinEngine.letterCount("你 hǎo") shouldBe 3
        T9PinyinEngine.letterCount("nǐ hǎo") shouldBe 5
        T9PinyinEngine.letterCount("") shouldBe 0
    }
})
