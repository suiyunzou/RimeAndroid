// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.osfans.trime.core.CandidateProto
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs

/**
 * 分层呈现的回归基线（[CandidateLayering]）。
 *
 * 全部用**合成候选序列**，不依赖引擎：这些序列就是「引擎会怎么产出一个菜单」的固定
 * 夹具，判据只关于呈现契约——层间下沉、层内保序、销量不改 translator 相对顺序、
 * 纠错行带层号后缀。契约见 `docs/specs/candidate-layering.md`。
 */
class CandidateLayeringTest : FunSpec({
    fun row(text: String, index: Int, comment: String = "") =
        IndexedCandidate(index, CandidateProto(text, comment, ""))

    /** `⁣local:correction|原输入|候选读音`，死板照抄 `neighbor_correction_translator.cc`。 */
    fun correction(original: String, corrected: String): String =
        "\u2063local:correction|$original|$corrected"

    /** `⁣local:sentence|原输入|候选读音`（句法通道的整句标记）。 */
    fun sentence(original: String, corrected: String): String =
        "\u2063local:sentence|$original|$corrected"

    fun texts(items: List<IndexedCandidate>) = items.map { it.candidate.text }

    fun indexes(items: List<IndexedCandidate>) = items.map { it.index }

    test("判层：没有纠错协议的行一律 L0（宁可不判）") {
        listOf("", "ni hao", "wo de").forEach {
            CandidateLayering.classify(it) shouldBe CandidateLayer.EXACT
        }
        // 其它协议前缀（未来可能新增）不认，保持 L0。
        CandidateLayering.classify("\u2063local:repair|x|y") shouldBe CandidateLayer.EXACT
    }

    test("判层：单字母同长替换是 L1，其余纠错是 L2") {
        // `f→d` 正是邻键 cost 1 的那一类（审计 2.1 的反例）。
        CandidateLayering.classify(correction("meifa", "meida")) shouldBe CandidateLayer.LIGHT
        CandidateLayering.classify(correction("zongguo", "zongguo")) shouldBe CandidateLayer.HEAVY
        // 读音没变（字母一样）只能是重新切分 → L2。
        CandidateLayering.classify(correction("enen", "e ne en")) shouldBe CandidateLayer.HEAVY
        // 补字母（长度变了）→ L2。
        CandidateLayering.classify(correction("bihao", "bihaoma")) shouldBe CandidateLayer.HEAVY
        // 两处改写 → L2。
        CandidateLayering.classify(correction("womeifa", "yemeida")) shouldBe CandidateLayer.HEAVY
        // 句法整句 → L2。
        CandidateLayering.classify(sentence("wojuede", "wo jue de")) shouldBe CandidateLayer.HEAVY
    }

    test("enen：两音节 + 一条三字候选，长度兜底把它丢掉（分层不参与）") {
        // 夹具：引擎把 3 字的重切分行混进两字行里。
        val items = listOf(
            row("恩恩", 0),
            row("额呢恩", 1),
            row("摁摁", 2),
        )
        val rules = CandidatePolicy.rulesFor("wanxiang", "en'en", asciiMode = false, traditional = false)
            .copy(simplified = false, rareDemotion = false)
        rules.maxVisibleChars shouldBe 2
        val applied = CandidatePolicy.apply(items, rules, CandidateGlyphs.EMPTY)
        texts(applied) shouldContainExactly listOf("恩恩", "摁摁")
        indexes(applied) shouldContainExactly listOf(0, 2)
    }

    test("混长度但都是 L0：保持原序，绝不按长度重排") {
        // 引擎按 translator 成块拼接，长短混排是它的正常产物；前端只过滤、不重排。
        val items = listOf(
            row("你好吗", 0),
            row("你", 1),
            row("你们", 2),
            row("呢", 3),
            row("你们好吗", 4),
        )
        val applied = CandidatePolicy.apply(items, CandidatePolicy.Rules.NONE, CandidateGlyphs.EMPTY)
        texts(applied) shouldContainExactly texts(items)
        indexes(applied) shouldContainExactly indexes(items)
    }

    test("L1/L2 混入：沉到 L0 之后，层内保序，并带上层号后缀") {
        val items = listOf(
            row("也没打", 0, correction("meifa", "meida")), // L1，出现在前面
            row("我", 1),
            row("你", 2, correction("bihao", "bihaoma")), // L2
            row("没发", 3),
            row("没", 4),
        )
        val out = CandidateLayering.apply(items)
        texts(out) shouldContainExactly listOf("我", "没发", "没", "也没打", "你")
        // 层内保序：L0 内部仍是 1,3,4；L1 只有一条；L2 只有一条。
        indexes(out) shouldContainExactly listOf(1, 3, 4, 0, 2)
        out.map { it.layer } shouldContainExactly listOf(
            CandidateLayer.EXACT,
            CandidateLayer.EXACT,
            CandidateLayer.EXACT,
            CandidateLayer.LIGHT,
            CandidateLayer.HEAVY,
        )
        CandidateLayering.tagOf(out[3].layer) shouldBe CandidateLayering.LIGHT_TAG
        CandidateLayering.tagOf(out[4].layer) shouldBe CandidateLayering.HEAVY_TAG
        CandidateLayering.tagOf(out[0].layer) shouldBe null
    }

    test("wo meifa：f→d 的纠错候选（L1）不能排在完全匹配之前") {
        val items = listOf(
            row("也没打", 0, correction("womeifa", "yemeida")), // 多处改写 → L2
            row("我", 1),
            row("我没发", 2),
            row("我没法", 3, correction("womeifa", "womeifa")), // 读音一样 → L2
            row("你没发", 4),
        )
        val out = CandidateLayering.apply(items)
        // 前三条全是完全匹配，纠错行只在它们之后出现。
        out.take(3).map { it.layer } shouldContainExactly List(3) { CandidateLayer.EXACT }
        out.drop(3).map { it.layer }.all { it != CandidateLayer.EXACT } shouldBe true
        // 层内顺序与引擎一致（L2 内部 0 → 3）。
        indexes(out) shouldContainExactly listOf(1, 2, 4, 0, 3)
    }

    test("单字母邻键纠错是 L1：仍排在全部 L0 之后，但排在 L2 之前") {
        val items = listOf(
            row("额呢恩", 0, correction("enen", "e ne en")), // L2
            row("恩恩", 1),
            row("恩饿", 2, correction("ene", "ene")), // 读音一样 → L2
            row("恩呢", 3, correction("enni", "enne")), // 单字母同长 → L1
        )
        val out = CandidateLayering.apply(items)
        out.map { it.layer } shouldContainExactly listOf(
            CandidateLayer.EXACT,
            CandidateLayer.LIGHT,
            CandidateLayer.HEAVY,
            CandidateLayer.HEAVY,
        )
        indexes(out) shouldContainExactly listOf(1, 3, 0, 2)
    }

    test("全 L0 时原样返回（不复制列表），分层对菜单零影响") {
        val items = listOf(row("我", 0), row("握", 1), row("窝", 2))
        CandidateLayering.apply(items).shouldBeSameInstanceAs(items)
    }

    test("符号/英文/无音节信息的行不参与分层：合成行仍留在原位") {
        val items = listOf(
            IndexedCandidate.synthetic("+"),
            IndexedCandidate.replacing("ChatGPT"),
            row("我", 0),
            row("握", 1),
        )
        val out = CandidateLayering.apply(items)
        texts(out) shouldContainExactly listOf("+", "ChatGPT", "我", "握")
        out.map { it.layer }.all { it == CandidateLayer.EXACT } shouldBe true
    }

    test("英文方案与 ascii 模式不参与长度约束，也不参与分层") {
        // 英文词本身没有「音节数」，rulesFor 在非中文组合里给 0。
        CandidatePolicy.rulesFor("wanxiang_english", "meifa", asciiMode = false, traditional = false)
            .maxVisibleChars shouldBe 0
        CandidatePolicy.rulesFor("wanxiang", "meifa", asciiMode = true, traditional = false)
            .maxVisibleChars shouldBe 0
        val items = listOf(row("work", 0), row("world", 1), row("word", 2))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules.NONE,
            CandidateGlyphs.EMPTY,
        )
        texts(applied) shouldContainExactly listOf("work", "world", "word")
    }
})
