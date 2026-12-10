// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.osfans.trime.core.CandidateProto
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * 长度上界（[CandidatePolicy.MAX_VISIBLE_CHARS_PER_SYLLABLE]）的判据。
 *
 * 契约是「候选可见字符数不得超过输入音节数」，方向只有一个：只挡比输入音节更多的行，
 * 不会去掉短候选。拿不到音节数（英文直出、9 宫格、单音节回退、切不开的串）时不做约束。
 */
class CandidateLengthBoundTest : FunSpec({
    fun row(text: String, index: Int) = IndexedCandidate(index, CandidateProto(text, "", ""))

    fun texts(items: List<IndexedCandidate>) = items.map { it.candidate.text }

    fun indexes(items: List<IndexedCandidate>) = items.map { it.index }

    /** 只保留长度界，关掉繁简/生僻这几条与长度无关的规则，让断言只反映音节数。 */
    fun rules(cap: Int) = CandidatePolicy.Rules(
        chineseMode = true,
        simplified = false,
        rareDemotion = false,
        maxVisibleChars = cap,
    )

    test("音节数：preedit 的撇号切分优先，段数就是音节数") {
        CandidatePolicy.inputSyllables("en'en") shouldBe 2
        CandidatePolicy.inputSyllables("ni'hao'ma") shouldBe 3
        // 双拼的 preedit 也是逐音节拼的，按段数算，不需要认方案。
        CandidatePolicy.inputSyllables("z'j'en") shouldBe 3
        // Rime 用空格做分隔符时（框架入口会换成撇号），这里两种都认。
        CandidatePolicy.inputSyllables("ni hao") shouldBe 2
        CandidatePolicy.inputSyllables("nü'ma") shouldBe 2
    }

    test("音节数：preedit 的单字母段也算一个音节（r/n/m 是儿化或鼻韵尾）") {
        // `shurfa` 的 preedit 是三段：`shu` / `r` / `fa`。音节表里没有单字母 `r`，
        // 所以这里只能按撇号段数算——退化成整串切分会返回 0，跨度与长度上界整条失效。
        CandidatePolicy.inputSyllables("shurfa", "shu'r fa") shouldBe 3
        CandidatePolicy.inputSyllables("shurfa", "shu'r'fa") shouldBe 3
        CandidatePolicy.inputSyllables("shurfa", "shu r fa") shouldBe 3
        CandidatePolicy.inputSyllables("shurfa", "shu'r fa\u2038") shouldBe 3
        // 声调记号与 ü 不影响段数。
        CandidatePolicy.inputSyllables("shurufa", "shū'rù'fǎ") shouldBe 3
        CandidatePolicy.inputSyllables("nima", "nü'ma") shouldBe 2
    }

    test("音节数：没有 preedit 时退回整串最少音节切分（单字母音节可切）") {
        CandidatePolicy.inputSyllables("enen") shouldBe 2
        CandidatePolicy.inputSyllables("enne") shouldBe 2
        CandidatePolicy.inputSyllables("nihaoma") shouldBe 3
        CandidatePolicy.inputSyllables("nihao") shouldBe 2
        CandidatePolicy.inputSyllables("wojuede") shouldBe 3
        CandidatePolicy.inputSyllables("shurfa") shouldBe 3 // shu+r+fa，`r` 现在在音节表里
        // `xian` 也可能是 `xi'an`，任何上界都会误杀「西安」，所以单音节回退返回 0。
        CandidatePolicy.inputSyllables("xian") shouldBe 0
        CandidatePolicy.inputSyllables("wo") shouldBe 0
    }

    test("音节数：preedit 不可信或缺失时才看原始输入，两者都拿不到返回 0") {
        // preedit 段里混进汉字：不是拼音切分，整条不信，退回 input 的最少音节切分。
        CandidatePolicy.inputSyllables("nihao", "ni好'hao") shouldBe 2
        // preedit 为空（内联 preedit 模式）时，同一份原始输入仍能算出来。
        CandidatePolicy.inputSyllables("shurfa", "") shouldBe 3
        CandidatePolicy.inputSyllables("shurfa", null) shouldBe 3
        listOf("", "chatgpt", "123", "你好", "wo,", "\u2038").forEach {
            CandidatePolicy.inputSyllables(it) shouldBe 0
            CandidatePolicy.inputSyllables(it, it) shouldBe 0
        }
        CandidatePolicy.inputSyllables("", "") shouldBe 0
    }

    test("音节数：拿不到音节信息时返回 0（不约束）") {
        listOf("", "chatgpt", "123", "你好", "wo,", "\u2038").forEach {
            CandidatePolicy.inputSyllables(it) shouldBe 0
        }
    }

    test("rulesFor：preedit 为空（内联 preedit 模式）时用原始输入算音节数") {
        val inline = CandidatePolicy.rulesFor(
            "wanxiang",
            "",
            asciiMode = false,
            traditional = false,
            rawInput = "shurfa",
        )
        inline.chineseMode shouldBe true
        inline.inputSyllables shouldBe 3
        inline.maxVisibleChars shouldBe 3
        // 没有原始输入时仍旧什么都不判（与改动前一致）。
        CandidatePolicy.rulesFor("wanxiang", "", asciiMode = false, traditional = false)
            .inputSyllables shouldBe 0
        // preedit 在手时以 preedit 为准，原始输入不参与。
        CandidatePolicy.rulesFor(
            "wanxiang",
            "en'en",
            asciiMode = false,
            traditional = false,
            rawInput = "enenaaaa",
        ).inputSyllables shouldBe 2
    }

    test("enen 两个音节：三字的「额呢恩」被挡，两字的「恩恩」留下，引擎下标不前移") {
        val items = listOf(row("额呢恩", 0), row("恩恩", 1), row("摁摁", 2), row("额呢恩恩", 3))
        val applied = CandidatePolicy.apply(items, rules(cap = 2), CandidateGlyphs.EMPTY)
        texts(applied) shouldContainExactly listOf("恩恩", "摁摁")
        indexes(applied) shouldContainExactly listOf(1, 2)
    }

    test("enen：端到端从 preedit 算出 2 音节，三字词仍然被挡") {
        val fromPreedit = CandidatePolicy.rulesFor(
            "wanxiang",
            "en'en",
            asciiMode = false,
            traditional = false,
        )
        fromPreedit.maxVisibleChars shouldBe 2
        // 没有分隔符的形态（无撇号 preedit）走回退，结果一致。
        CandidatePolicy.rulesFor("wanxiang", "enen", asciiMode = false, traditional = false)
            .maxVisibleChars shouldBe 2
        val applied = CandidatePolicy.apply(
            listOf(row("额呢恩", 0), row("恩恩", 1)),
            fromPreedit.copy(simplified = false, rareDemotion = false),
            CandidateGlyphs.EMPTY,
        )
        texts(applied) shouldContainExactly listOf("恩恩")
    }

    test("三个音节放行三字词，四字词才被挡") {
        val rules = CandidatePolicy.rulesFor(
            "wanxiang",
            "ni'hao'ma",
            asciiMode = false,
            traditional = false,
        ).copy(simplified = false, rareDemotion = false)
        rules.maxVisibleChars shouldBe 3
        val items = listOf(row("你好吗", 0), row("你好吗啊", 1), row("你", 2))
        texts(CandidatePolicy.apply(items, rules, CandidateGlyphs.EMPTY)) shouldContainExactly
            listOf("你好吗", "你")
    }

    test("没有音节信息时不拦：切不开的串与单音节回退都不做约束") {
        listOf("chatgpt", "xian").forEach { preedit ->
            val rules = CandidatePolicy.rulesFor(
                "wanxiang",
                preedit,
                asciiMode = false,
                traditional = false,
            )
            rules.chineseMode shouldBe true
            rules.maxVisibleChars shouldBe 0
            val items = listOf(row("额呢恩", 0), row("恩恩", 1))
            texts(CandidatePolicy.apply(items, rules, CandidateGlyphs.EMPTY)) shouldContainExactly
                listOf("额呢恩", "恩恩")
        }
    }

    test("英文直出与拉丁方案不受影响：chineseMode 为假就没有音节界") {
        CandidatePolicy.rulesFor("wanxiang", "enen", asciiMode = true, traditional = false)
            .maxVisibleChars shouldBe 0
        CandidatePolicy.rulesFor("wanxiang_english", "enen", asciiMode = false, traditional = false)
            .maxVisibleChars shouldBe 0
        val items = listOf(row("work", 0), row("world", 1), row("额呢恩", 2))
        val applied = CandidatePolicy.apply(items, rules(cap = 2).copy(chineseMode = false), CandidateGlyphs.EMPTY)
        texts(applied) shouldContainExactly listOf("work", "world", "额呢恩")
    }

    test("本地合成行（符号/英文词/混排）不受长度界约束") {
        val items = listOf(
            IndexedCandidate.replacing("ChatGPT"),
            IndexedCandidate.synthetic("2026-12-10"),
            row("额呢恩", 0),
            row("恩恩", 1),
        )
        val applied = CandidatePolicy.apply(items, rules(cap = 2), CandidateGlyphs.EMPTY)
        texts(applied) shouldContainExactly listOf("ChatGPT", "2026-12-10", "恩恩")
        applied.take(2).forEach { it.isSynthetic shouldBe true }
    }

    test("引擎高亮行（空格提交的那一行）即使超长也保留") {
        val items = listOf(row("额呢恩", 0), row("恩恩", 1))
        val applied = CandidatePolicy.apply(
            items,
            rules(cap = 2),
            CandidateGlyphs.EMPTY,
            highlightedIndex = 0,
        )
        texts(applied) shouldContainExactly listOf("额呢恩", "恩恩")
    }

    test("整屏都超界时不做约束，候选栏不会变空") {
        val items = listOf(row("额呢恩", 0), row("额呢恩恩", 1))
        val applied = CandidatePolicy.apply(items, rules(cap = 2), CandidateGlyphs.EMPTY)
        texts(applied) shouldContainExactly listOf("额呢恩", "额呢恩恩")
        indexes(applied) shouldContainExactly listOf(0, 1)
    }

    test("语义过滤把整屏清空时，兜底退回长度界内的列表（不含刚挡掉的超长行）") {
        // 两个音节、三字的繁体行：长度界先挡掉超长那条，繁简规则再把剩下的清空，
        // 兜底必须退回 bounded（`窩請`），不能把未压缩的 `drawable` 还回来——否则
        // 超长的 `窩請臥` 会借兜底重新出现在候选栏上。
        val glyphs = CandidateGlyphs(
            traditionalToSimplified = CandidateGlyphs.parseTraditionalToSimplified("窩\t窝\n請\t请\n臥\t卧\n"),
            common = CandidateGlyphs.parseCommon("窝请卧恩摁"),
        )
        val items = listOf(row("窩請臥", 0), row("窩請", 1))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules(chineseMode = true, simplified = true, rareDemotion = false, maxVisibleChars = 2),
            glyphs,
        )
        texts(applied) shouldContainExactly listOf("窩請")
        indexes(applied) shouldContainExactly listOf(1)
    }

    test("可见字符计数：空白、零宽与组合记号不算字") {
        CandidatePolicy.visibleCharCount("额呢恩") shouldBe 3
        CandidatePolicy.visibleCharCount("恩恩") shouldBe 2
        CandidatePolicy.visibleCharCount("恩\u200d恩\u3000") shouldBe 2
        CandidatePolicy.visibleCharCount("") shouldBe 0
    }
})
