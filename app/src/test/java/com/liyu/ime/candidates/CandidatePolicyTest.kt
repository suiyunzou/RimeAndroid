// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.liyu.core.CandidateContext
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.CompositionProto
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs

class CandidatePolicyTest : FunSpec({
    fun row(text: String, index: Int) = IndexedCandidate(index, CandidateProto(text, "", ""))

    fun texts(items: List<IndexedCandidate>) = items.map { it.candidate.text }

    fun indexes(items: List<IndexedCandidate>) = items.map { it.index }

    /** 三个繁体形 + 若干常用简体形的最小字形表（不含生僻字）。 */
    val glyphs = CandidateGlyphs(
        traditionalToSimplified = CandidateGlyphs.parseTraditionalToSimplified(
            "窩\t窝\n請\t请\n臥\t卧\n",
        ),
        common = CandidateGlyphs.parseCommon("窝请卧我握沃清轻楚"),
    )

    test("A 纯拉丁判定：整条只有 ASCII 字母/数字/空格/连字符/撇号算纯拉丁") {
        listOf("work", "won", "world", "women", "AK47", "3D", "Wi-Fi", "A", "a", "hello world", "it's")
            .forEach { CandidatePolicy.isPureLatinCandidate(it) shouldBe true }
    }

    test("A 纯拉丁判定：带其他字符、没有字母、空串都保守保留") {
        listOf("", " ", "C++", "U.S.", "中文abc", "+", "😀", "12:34", "℃", "e@mail", "《book》")
            .forEach { CandidatePolicy.isPureLatinCandidate(it) shouldBe false }
        CandidatePolicy.isPureLatinCandidate("2026") shouldBe false
    }

    test("中文组合判定：非 ascii 模式下的拼音字母组合") {
        CandidatePolicy.isChineseComposition("wanxiang", "wo", false) shouldBe true
        CandidatePolicy.isChineseComposition("wanxiang", "wo'ke", false) shouldBe true
        CandidatePolicy.isChineseComposition("luna_pinyin", "ni hao", false) shouldBe true
        CandidatePolicy.isChineseComposition("wanxiang", "wo\u2038", false) shouldBe true
    }

    test("中文组合判定：ascii 模式、空组合、数字、汉字、标点都不算") {
        CandidatePolicy.isChineseComposition("wanxiang", "wo", true) shouldBe false
        CandidatePolicy.isChineseComposition("wanxiang", "", false) shouldBe false
        CandidatePolicy.isChineseComposition("wanxiang", "12", false) shouldBe false
        CandidatePolicy.isChineseComposition("wanxiang", "你好", false) shouldBe false
        CandidatePolicy.isChineseComposition("wanxiang", "wo,", false) shouldBe false
    }

    test("中文组合判定：拉丁方案与空方案不算中文输入") {
        CandidatePolicy.isChineseComposition("wanxiang_english", "wo", false) shouldBe false
        CandidatePolicy.isChineseComposition("", "wo", false) shouldBe false
        CandidatePolicy.isChineseComposition(".default", "wo", false) shouldBe false
    }

    test("B 字形判定：命中繁体表即繁体，简体字不命中") {
        CandidatePolicy.containsTraditional("窩", glyphs) shouldBe true
        CandidatePolicy.containsTraditional("这个請", glyphs) shouldBe true
        CandidatePolicy.containsTraditional("我握沃", glyphs) shouldBe false
        CandidatePolicy.containsTraditional("", glyphs) shouldBe false
    }

    test("C 生僻判定：常用字全命中才算常用，一个生僻字即为生僻") {
        CandidatePolicy.isRareCandidate("清楚", glyphs) shouldBe false
        CandidatePolicy.isRareCandidate("罄", glyphs) shouldBe true
        CandidatePolicy.isRareCandidate("清楚罄", glyphs) shouldBe true
    }

    test("C 生僻判定：没有 CJK 字形、或繁体形对应的简体形常用时都不算生僻") {
        listOf("", "work", "😀", "12:34", "C++").forEach {
            CandidatePolicy.isRareCandidate(it, glyphs) shouldBe false
        }
        CandidatePolicy.isRareCandidate("請", glyphs) shouldBe false
    }

    test("字形表缺失时 B/C 退化为不过滤、不分区") {
        CandidatePolicy.containsTraditional("窩", CandidateGlyphs.EMPTY) shouldBe false
        CandidatePolicy.isRareCandidate("罄", CandidateGlyphs.EMPTY) shouldBe false
    }

    test("规则构造：简体中文、繁体、ascii 三种状态") {
        CandidatePolicy.rulesFor("wanxiang", "wo", asciiMode = false, traditional = false) shouldBe
            CandidatePolicy.Rules(chineseMode = true, simplified = true, rareDemotion = true)
        CandidatePolicy.rulesFor("wanxiang", "wo", asciiMode = false, traditional = true) shouldBe
            CandidatePolicy.Rules(chineseMode = true, simplified = false, rareDemotion = true)
        CandidatePolicy.rulesFor("wanxiang", "wo", asciiMode = true, traditional = false) shouldBe
            CandidatePolicy.Rules(chineseMode = false, simplified = true, rareDemotion = true)
    }

    test("apply A：中文模式丢掉纯拉丁候选，顺序与引擎下标不变") {
        val items = listOf(row("我", 0), row("work", 1), row("握", 2), row("won", 3), row("沃", 4))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.rulesFor("wanxiang", "wo", asciiMode = false, traditional = false)
                .copy(simplified = false, rareDemotion = false),
            glyphs,
        )
        texts(applied) shouldContainExactly listOf("我", "握", "沃")
        indexes(applied) shouldContainExactly listOf(0, 2, 4)
    }

    test("apply B：简体模式丢掉繁体候选，index 不因过滤而前移") {
        val items = listOf(row("窩", 0), row("窝", 1), row("臥", 2), row("卧", 3))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules(chineseMode = false, simplified = true, rareDemotion = false),
            glyphs,
        )
        texts(applied) shouldContainExactly listOf("窝", "卧")
        indexes(applied) shouldContainExactly listOf(1, 3)
    }

    test("apply C：生僻字稳定后置，两段内部相对顺序不变") {
        val items = listOf(row("我", 0), row("罄", 1), row("握", 2), row("磬", 3), row("沃", 4))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules(chineseMode = false, simplified = false, rareDemotion = true),
            glyphs,
        )
        texts(applied) shouldContainExactly listOf("我", "握", "沃", "罄", "磬")
        indexes(applied) shouldContainExactly listOf(0, 2, 4, 1, 3)
    }

    test("apply C：全常用或全生僻时不重排，直接返回原列表") {
        val allCommon = listOf(row("我", 0), row("握", 1))
        CandidatePolicy.apply(
            allCommon,
            CandidatePolicy.Rules(chineseMode = false, simplified = false, rareDemotion = true),
            glyphs,
        ).shouldBeSameInstanceAs(allCommon)
        val allRare = listOf(row("罄", 0), row("磬", 1))
        CandidatePolicy.apply(
            allRare,
            CandidatePolicy.Rules(chineseMode = false, simplified = false, rareDemotion = true),
            glyphs,
        ).shouldBeSameInstanceAs(allRare)
    }

    test("规则全关时原样返回，不复制列表") {
        val items = listOf(row("work", 0), row("窩", 1), row("罄", 2))
        CandidatePolicy.apply(items, CandidatePolicy.Rules.NONE, glyphs).shouldBeSameInstanceAs(items)
    }

    test("引擎高亮行（空格提交的那一行）永不过滤") {
        val items = listOf(row("work", 0), row("我", 1), row("won", 2))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules(chineseMode = true, simplified = false, rareDemotion = false),
            glyphs,
            highlightedIndex = 0,
        )
        texts(applied) shouldContainExactly listOf("work", "我")
        indexes(applied) shouldContainExactly listOf(0, 1)
    }

    test("合成行（index = -1）不会被高亮位 -1 误判为高亮行") {
        val items = listOf(IndexedCandidate.synthetic("+"), row("work", 0), row("我", 1))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules(chineseMode = true, simplified = false, rareDemotion = false),
            glyphs,
            highlightedIndex = -1,
        )
        texts(applied) shouldContainExactly listOf("+", "我")
        applied.first().isSynthetic shouldBe true
    }

    test("合成行的纯拉丁候选保留：英文词候选是本地插进来的，不按引擎规则过滤") {
        val items = listOf(
            IndexedCandidate.replacing("ChatGPT"),
            IndexedCandidate.replacing("我的iPhone"),
            row("work", 0),
            row("我", 1),
        )
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules(chineseMode = true, simplified = false, rareDemotion = false),
            glyphs,
            highlightedIndex = -1,
        )
        // 引擎的 "work" 仍被丢掉；两条本地行一条纯拉丁、一条中英混排都留下。
        texts(applied) shouldContainExactly listOf("ChatGPT", "我的iPhone", "我")
        applied.first().dropsComposition shouldBe true
    }

    test("字形表缺失时只有不依赖资产的规则生效") {
        val items = listOf(row("work", 0), row("窩", 1), row("罄", 2))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules(chineseMode = true, simplified = true, rareDemotion = true),
            CandidateGlyphs.EMPTY,
        )
        texts(applied) shouldContainExactly listOf("窩", "罄")
    }

    test("整屏候选都被过滤时退回原列表，候选栏不会变空白") {
        val items = listOf(row("work", 0), row("won", 1), row("world", 2))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules(chineseMode = true, simplified = false, rareDemotion = false),
            glyphs,
            highlightedIndex = -1,
        )
        applied.shouldBeSameInstanceAs(items)
    }

    test("空列表直接返回") {
        CandidatePolicy.apply(
            emptyList(),
            CandidatePolicy.Rules(chineseMode = true, simplified = true, rareDemotion = true),
            glyphs,
        ) shouldBe emptyList()
    }

    test("D 空内容判定：空串、空白、零宽与格式字符、独立组合记号都算画不出来") {
        listOf(
            "",
            " ",
            "\u3000", // 全角空格
            "\u200b", // 零宽空格
            "\u200d", // ZWJ
            "\ufe0f", // 变体选择符
            "\u00ad", // 软连字符
            "\u0301", // 独立组合尖音符
            "\u200d\ufe0f\u3000",
        ).forEach { text ->
            CandidatePolicy.hasVisibleText(text) shouldBe false
        }
    }

    test("D 空内容判定：只要有一个可画字符就算有内容") {
        listOf("我", "a", "1", "+", "😀", "我\u200d", "wo", "C++", "12:34", "℃").forEach { text ->
            CandidatePolicy.hasVisibleText(text) shouldBe true
        }
    }

    test("D 空内容行不进显示列表，引擎下标不前移") {
        val items = listOf(row("窝", 0), row("", 1), row("我气", 2), row(" ", 3), row("窝气", 4))
        val applied = CandidatePolicy.apply(items, CandidatePolicy.Rules.NONE, glyphs)
        texts(applied) shouldContainExactly listOf("窝", "我气", "窝气")
        indexes(applied) shouldContainExactly listOf(0, 2, 4)
    }

    test("D 全是空内容行时返回空列表，不被「整屏过滤兜底」放回空白") {
        val items = listOf(row("", 0), row("\u200b", 1), row(" ", 2))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules(chineseMode = true, simplified = true, rareDemotion = true),
            glyphs,
        )
        applied shouldBe emptyList()
    }

    test("D 空内容行即使被引擎高亮也不显示（空格提交仍按引擎下标）") {
        val items = listOf(row("窝", 0), row("\u200b", 1), row("我气", 2))
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules(chineseMode = true, simplified = false, rareDemotion = false),
            glyphs,
            highlightedIndex = 1,
        )
        texts(applied) shouldContainExactly listOf("窝", "我气")
        indexes(applied) shouldContainExactly listOf(0, 2)
    }

    test("D 没有空内容行时保持原列表实例（规则全关路径不复制）") {
        val items = listOf(row("窝", 0), row("我气", 1))
        CandidatePolicy.apply(items, CandidatePolicy.Rules.NONE, glyphs)
            .shouldBeSameInstanceAs(items)
    }

    test("D 分页路径：visiblePositions 返回保留下来的页内下标") {
        // 分页候选窗的候选下标是页内下标（CandidateSelection.page），空内容行删掉后
        // 位置与下标不再相等，所以这条路径只能拿「保留哪些下标」，不能拿新列表。
        CandidatePolicy.visiblePositions(listOf("窝", "", "我气", " ", "窝气")) shouldContainExactly
            listOf(0, 2, 4)
    }

    test("D 分页路径：没有空内容行时一个下标都不丢") {
        CandidatePolicy.visiblePositions(listOf("窝", "我气", "work")) shouldContainExactly listOf(0, 1, 2)
        CandidatePolicy.visiblePositions(emptyList()) shouldBe emptyList()
    }

    test("D 分页路径：整页都是空内容时返回空下标表（箭头行仍由视图自己补）") {
        CandidatePolicy.visiblePositions(listOf("", " ", "\u200b", "\u3000\ufe0f")) shouldBe emptyList()
    }

    test("D 分页路径与候选条共用同一条空内容规则") {
        val texts = listOf("窝", "\u200d", "我气", "\u0301", "窝气")
        val positions = CandidatePolicy.visiblePositions(texts)
        val strip = CandidatePolicy.apply(
            texts.mapIndexed { index, text -> row(text, index) },
            CandidatePolicy.Rules.NONE,
            glyphs,
        )
        indexes(strip) shouldContainExactly positions
        texts(strip) shouldContainExactly positions.map { texts[it] }
    }

    test("过滤不丢引擎下标：collect 传入的 start 仍决定 index") {
        val context = CandidateContext(CompositionProto(preedit = "wo"), "wanxiang")
        val collected = CandidateDeduplicator.collect(
            arrayOf(
                CandidateProto("work", "", ""),
                CandidateProto("我", "", ""),
                CandidateProto("won", "", ""),
                CandidateProto("握", "", ""),
            ),
            start = 32,
            context = context,
        )
        val applied = CandidatePolicy.apply(
            collected,
            CandidatePolicy.rulesFor("wanxiang", "wo", asciiMode = false, traditional = false)
                .copy(simplified = false, rareDemotion = false),
            glyphs,
        )
        indexes(applied) shouldContainExactly listOf(33, 35)
    }

    test("组合顺序：先过滤、再生僻后置、最后表情下限") {
        val items = listOf(
            row("😀", 0),
            row("wor", 1),
            row("罄", 2),
            row("我", 3),
            row("握", 4),
            row("沃", 5),
        )
        val visible = CandidatePolicy.apply(
            items,
            CandidatePolicy.rulesFor("wanxiang", "wo", asciiMode = false, traditional = false)
                .copy(simplified = false),
            glyphs,
        )
        // 过滤掉纯拉丁的 "wor"，生僻的 "罄" 落到最后。
        texts(visible) shouldContainExactly listOf("😀", "我", "握", "沃", "罄")
        val display = CandidateOrdering.applyEmojiFloor(visible)
        // 表情不会占据前三位，且下标集合不变。
        display.take(CandidateOrdering.MIN_TEXT_BEFORE_EMOJI).forEach {
            CandidatePresentation.isEmojiOnly(it.candidate.text) shouldBe false
        }
        indexes(display).sorted() shouldBe indexes(visible).sorted()
    }
})
