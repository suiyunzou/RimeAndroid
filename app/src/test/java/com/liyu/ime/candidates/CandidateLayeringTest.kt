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

    // ---- 跨度（2026-12-10 回归）----
    //
    // 实测：`shurfa` 的纠错行 `输入法` 带上了 `⁣local:correction|shurfa|shū rù fǎ`，却被
    // 5 条只覆盖 1 个音节的 `shu` 行（`数/书/术/📖/📚`，没有协议头、全判成 L0）从第 1 位
    // 挤到第 5 位。修法不是给 L0 加例外，而是把**跨度**放到层之上：整跨度永远在前。

    test("拼写：协议头第三段优先，纯拼音 comment 兜底，其它一律拿不到") {
        CandidateLayering.spellingOf(correction("shurfa", "shū rù fǎ")) shouldBe "shū rù fǎ"
        // 整段 comment 就是拼写（`spelling_hints` 的输出形态）。
        CandidateLayering.spellingOf("shu") shouldBe "shu"
        CandidateLayering.spellingOf("shū rù fǎ") shouldBe "shū rù fǎ"
        CandidateLayering.spellingOf("ni'hao") shouldBe "ni'hao"
        // 不是拼写：空、空白、汉字、标点、数字、超长。
        CandidateLayering.spellingOf("") shouldBe null
        CandidateLayering.spellingOf("   ") shouldBe null
        CandidateLayering.spellingOf("输入法") shouldBe null
        CandidateLayering.spellingOf("shu,ru") shouldBe null
        CandidateLayering.spellingOf("123") shouldBe null
        CandidateLayering.spellingOf("a".repeat(81)) shouldBe null
    }

    test("音节数：撇号与空格都算分隔，空串为 0") {
        CandidateLayering.syllableCount("shu") shouldBe 1
        CandidateLayering.syllableCount("shū rù fǎ") shouldBe 3
        CandidateLayering.syllableCount("ni'hao'ma") shouldBe 3
        CandidateLayering.syllableCount("ni  hao") shouldBe 2
        CandidateLayering.syllableCount("'a'") shouldBe 1
        CandidateLayering.syllableCount("") shouldBe 0
        CandidateLayering.syllableCount("   ") shouldBe 0
    }

    test("跨度：拼写音节数少于输入音节数才是部分跨度，拿不到拼写一律整跨度") {
        CandidateLayering.spanOf("shu", 3) shouldBe CandidateSpan.PARTIAL
        CandidateLayering.spanOf("shū rù fǎ", 3) shouldBe CandidateSpan.FULL
        // 音节「更多」也算整跨度：多余音节由长度上界管，不由跨度管。
        CandidateLayering.spanOf("ni hao ma", 2) shouldBe CandidateSpan.FULL
        // 没有拼写 → 整跨度（宁可不判）。
        CandidateLayering.spanOf("", 3) shouldBe CandidateSpan.FULL
        CandidateLayering.spanOf("输入法", 3) shouldBe CandidateSpan.FULL
        // 拿不到输入音节数（0）→ 不判。
        CandidateLayering.spanOf("shu", 0) shouldBe CandidateSpan.FULL
    }

    test("shurfa 回归（内联 preedit）：preedit 为空时用原始输入算 3 个音节，单字前缀行沉到整跨度之后") {
        // 内联 preedit 模式（`InlinePreeditMode.COMPOSING_TEXT`）下框架缓存的 composition 是空的，
        // 只有引擎的原始输入还在：没有这条兜底，`inputSyllables` 返回 0，跨度整条不生效，
        // 菜单原序（`数 书 术 📖 📚 输入法`）就是显示序，纠错行 `输入法` 掉到第 6 位。
        val rules = CandidatePolicy.rulesFor(
            "wanxiang",
            "",
            asciiMode = false,
            traditional = false,
            rawInput = "shurfa",
        ).copy(simplified = false, rareDemotion = false)
        rules.inputSyllables shouldBe 3
        val items = listOf(
            row("数", 0, "shu"),
            row("书", 1, "shu"),
            row("术", 2, "shu"),
            row("📖", 3),
            row("📚", 4),
            row("输入法", 5, correction("shurfa", "shu ru fa")),
        )
        val out = CandidatePolicy.apply(items, rules, CandidateGlyphs.EMPTY)
        texts(out) shouldContainExactly listOf("📖", "📚", "输入法", "数", "书", "术")
        // `数/书/术` 只覆盖 1 个音节的拼写 → 部分跨度，全部在整跨度之后；引擎下标不变。
        indexes(out) shouldContainExactly listOf(3, 4, 5, 0, 1, 2)
        out.takeLast(3).forEach { it.span shouldBe CandidateSpan.PARTIAL }
        // 注意 `输入法` 不是第 1：`📖`/`📚` 没有拼写（空注释），按契约「拿不到拼写 → 整跨度」
        // 是整跨度 L0，必然排在整跨度 L2 的纠错行前面。要让纠错行进第一位是层/跨度的契约
        // 变更（或引擎侧排序），不是音节数能决定的。
    }

    test("shurfa 回归：整跨度纠错行排在全部部分跨度行之前") {
        // 夹具照抄实测菜单：5 条 `shu` 行（只覆盖 3 个音节里的 1 个）+ 1 条整跨度纠错行。
        val items = listOf(
            row("数", 0, "shu"),
            row("书", 1, "shu"),
            row("术", 2, "shu"),
            row("📖", 3, "shu"),
            row("📚", 4, "shu"),
            row("输入法", 5, correction("shurfa", "shū rù fǎ")),
        )
        val out = CandidateLayering.apply(items, inputSyllables = 3)
        texts(out) shouldContainExactly listOf("输入法", "数", "书", "术", "📖", "📚")
        // 引擎下标不变，部分跨度内部仍是引擎顺序（不按长度/字形重排）。
        indexes(out) shouldContainExactly listOf(5, 0, 1, 2, 3, 4)
        out.map { it.span } shouldContainExactly listOf(
            CandidateSpan.FULL,
            CandidateSpan.PARTIAL,
            CandidateSpan.PARTIAL,
            CandidateSpan.PARTIAL,
            CandidateSpan.PARTIAL,
            CandidateSpan.PARTIAL,
        )
        out.first().layer shouldBe CandidateLayer.HEAVY
        // 部分跨度一条都没被删掉。
        out.size shouldBe items.size
    }

    test("复合排序：整跨度(L0→L1→L2) 全部在前，部分跨度内部也按 L0→L1→L2") {
        val items = listOf(
            row("熟", 0, correction("shurfa", "shu")), // 部分跨度 + L2（长度不同）
            row("数", 1, "shu"), // 部分跨度 L0
            row("输入法", 2, correction("shurfa", "shū rù fǎ")), // 整跨度 L2
            row("珊瑚绒", 3, "shān hú róng"), // 整跨度 L0（拼写 3 音节 = 输入 3 音节）
        )
        val out = CandidateLayering.apply(items, inputSyllables = 3)
        texts(out) shouldContainExactly listOf("珊瑚绒", "输入法", "数", "熟")
        indexes(out) shouldContainExactly listOf(3, 2, 1, 0)
        out.map { it.layer } shouldContainExactly listOf(
            CandidateLayer.EXACT,
            CandidateLayer.HEAVY,
            CandidateLayer.EXACT,
            CandidateLayer.HEAVY,
        )
        out.map { it.span } shouldContainExactly listOf(
            CandidateSpan.FULL,
            CandidateSpan.FULL,
            CandidateSpan.PARTIAL,
            CandidateSpan.PARTIAL,
        )
    }

    test("部分跨度仍可层内学习：分数只在「同跨度 × 同层」内部调序") {
        val boosted = correction("shurfa", "shurfo") // 同长单字母替换 → L1；1 音节 → 部分
        val neutral = correction("shurfa", "shurfx") // 同上
        val items = listOf(
            row("输入法", 0, correction("shurfa", "shū rù fǎ")), // 整跨度 L2
            row("甲", 1, neutral),
            row("乙", 2, boosted),
        )
        val scores = CorrectionFeedbackScores.ofScores(
            mapOf(CorrectionFeedback.pairOf(boosted)!! to 3.0),
        )
        val out = CandidateLayering.apply(items, scores, inputSyllables = 3)
        // 整跨度行一动不动的排在第一；两条部分跨度 L1 行按学习分数调序（乙 > 甲）。
        texts(out) shouldContainExactly listOf("输入法", "乙", "甲")
        indexes(out) shouldContainExactly listOf(0, 2, 1)
    }

    test("拿不到拼写、拿不到音节数的行都不降组") {
        // 没有拼写（空注释 / 汉字注释 / 数字注释 / 带标点的注释）→ 整跨度 → 不降组。
        val noSpelling = listOf(
            row("工作", 0),
            row("输入法", 1, "输入法"),
            row("3", 2, "12"),
            row("C++", 3, "c++"),
        )
        CandidateLayering.apply(noSpelling, inputSyllables = 3).shouldBeSameInstanceAs(noSpelling)
        // 一条没有拼写的行仍排在部分跨度行之前（它就是整跨度）。
        val mixed = listOf(row("数", 0, "shu"), row("工作", 1))
        texts(CandidateLayering.apply(mixed, inputSyllables = 3)) shouldContainExactly
            listOf("工作", "数")
        // 拿不到输入音节数时整条跨度规则不生效：原样返回。
        val partials = listOf(row("数", 0, "shu"), row("输入法", 1))
        CandidateLayering.apply(partials, inputSyllables = 0).shouldBeSameInstanceAs(partials)
    }

    test("长度上界与跨度判定互不影响（两条规则各自独立开关）") {
        val rules = CandidatePolicy.rulesFor(
            "wanxiang", "shu'r'fa", asciiMode = false, traditional = false,
        )
        rules.inputSyllables shouldBe 3
        rules.maxVisibleChars shouldBe 3
        val items = listOf(
            row("数", 0, "shu"),
            row("输入法", 1, correction("shurfa", "shū rù fǎ")),
        )
        // 只关长度上界：跨度判定照常生效。
        texts(
            CandidatePolicy.apply(items, rules.copy(maxVisibleChars = 0), CandidateGlyphs.EMPTY),
        ) shouldContainExactly listOf("输入法", "数")
        // 只关跨度（拿不到音节数）：顺序退回引擎原序，长度上界仍然保留。
        texts(
            CandidatePolicy.apply(items, rules.copy(inputSyllables = 0), CandidateGlyphs.EMPTY),
        ) shouldContainExactly listOf("数", "输入法")
        // 两个都在：结果与「只关长度上界」相同（跨度不改变长度上界的判定，反之亦然）。
        texts(CandidatePolicy.apply(items, rules, CandidateGlyphs.EMPTY)) shouldContainExactly
            listOf("输入法", "数")
    }

    test("生僻后置不跨跨度组：整跨度的生僻行仍排在部分跨度的常用行之前") {
        val glyphs = CandidateGlyphs(common = CandidateGlyphs.parseCommon("数书术"))
        val items = listOf(
            row("数", 0, "shu"), // 部分跨度，常用
            row("磬", 1), // 整跨度（没有拼写），生僻
            row("书", 2, "shu"), // 部分跨度，常用
        )
        val rules = CandidatePolicy.Rules(
            chineseMode = false,
            simplified = false,
            rareDemotion = true,
            maxVisibleChars = 0,
            inputSyllables = 3,
        )
        texts(CandidatePolicy.apply(items, rules, glyphs)) shouldContainExactly
            listOf("磬", "数", "书")
    }
})
