// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe

class SymbolPinyinCandidatesTest : FunSpec({
    // Monday, 2026-03-09 08:05:07: fixed so the date/time rows are reproducible.
    val now = SymbolPinyinCandidates.ClockSnapshot(
        year = 2026, month = 3, day = 9, hour = 8, minute = 5, second = 7, dayOfWeek = 1,
    )

    test("math pinyin yields its symbol") {
        SymbolPinyinCandidates.suggest("jiahao", now) shouldContainExactly listOf("+")
        SymbolPinyinCandidates.suggest("denghao", now) shouldContainExactly listOf("=")
        SymbolPinyinCandidates.suggest("xiaoyudengyu", now) shouldContainExactly listOf("≤")
    }

    test("punctuation pinyin yields full-width first, then half-width") {
        SymbolPinyinCandidates.suggest("wenhao", now) shouldContainExactly listOf("？", "?")
        SymbolPinyinCandidates.suggest("wenhao", now) shouldContain "？"
        SymbolPinyinCandidates.suggest("tanhao", now) shouldContain "！"
        SymbolPinyinCandidates.suggest("juhao", now) shouldContainExactly listOf("。", ".")
    }

    test("time words yield the current time") {
        SymbolPinyinCandidates.suggest("shijian", now) shouldContainExactly listOf("08:05", "08:05:07")
        SymbolPinyinCandidates.suggest("xianzai", now).first() shouldBe "08:05"
        // The default clock still produces a well-formed HH:mm.
        val live = SymbolPinyinCandidates.suggest("shijian").first()
        live.matches(Regex("\\d{2}:\\d{2}")) shouldBe true
    }

    test("date and weekday words yield today's date") {
        SymbolPinyinCandidates.suggest("jintian", now) shouldContainExactly listOf("2026-03-09", "3月9日")
        SymbolPinyinCandidates.suggest("riqi").first().matches(Regex("\\d{4}-\\d{2}-\\d{2}")) shouldBe true
        SymbolPinyinCandidates.suggest("xingqi", now) shouldContainExactly listOf("星期一")
        SymbolPinyinCandidates.suggest("xingqiji", now) shouldContainExactly listOf("星期一")
    }

    test("ordinary pinyin and empty input suggest nothing") {
        SymbolPinyinCandidates.suggest("nihao", now) shouldBe emptyList()
        SymbolPinyinCandidates.suggest("", now) shouldBe emptyList()
        SymbolPinyinCandidates.suggest("   ", now) shouldBe emptyList()
        // Whole-string match only: no prefix/suffix bleed into normal typing.
        SymbolPinyinCandidates.suggest("jiahaore", now) shouldBe emptyList()
        SymbolPinyinCandidates.suggest("haojiahao", now) shouldBe emptyList()
    }

    test("case and syllabic separators are normalized") {
        SymbolPinyinCandidates.normalize("Ni'Hao") shouldBe "nihao"
        SymbolPinyinCandidates.normalize("ni hao") shouldBe "nihao"
        SymbolPinyinCandidates.suggest("JiaHao", now) shouldContainExactly listOf("+")
        SymbolPinyinCandidates.suggest("JIA'HAO", now) shouldContainExactly listOf("+")
        // The apostrophe is dropped before the table lookup.
        SymbolPinyinCandidates.suggest("wen'hao", now) shouldContainExactly listOf("？", "?")
    }

    test("never more than three rows per input") {
        val inputs = listOf("wenhao", "tanhao", "juhao", "douhao", "fenhao", "maohao", "shijian", "jintian", "xingqi")
        inputs.forEach {
            SymbolPinyinCandidates.suggest(it, now).size shouldBeLessThanOrEqual SymbolPinyinCandidates.MAX_SUGGESTIONS
        }
    }

    test("injection needs a live pinyin composition") {
        // Empty composition: idle prediction must stay untouched.
        SymbolPinyinCandidates.shouldInject(0, null, "wanxiang") shouldBe false
        SymbolPinyinCandidates.shouldInject(0, "", "wanxiang") shouldBe false
        // Live composition in a known pinyin schema.
        SymbolPinyinCandidates.shouldInject(6, "jiahao", "wanxiang") shouldBe true
        SymbolPinyinCandidates.shouldInject(6, "jiahao", "luna_pinyin") shouldBe true
        // Unknown schema: fall back to "preedit is letters only".
        SymbolPinyinCandidates.shouldInject(6, "jiahao", "custom_schema") shouldBe true
        SymbolPinyinCandidates.shouldInject(2, "ni'hao", "custom_schema") shouldBe true
        SymbolPinyinCandidates.shouldInject(2, "你好", "custom_schema") shouldBe false
        // No preedit means there is no string to match, even when length is set.
        SymbolPinyinCandidates.shouldInject(3, null, "wanxiang") shouldBe false
    }
    // 日期/时间候选是工具行：全拼问「今天」时它不该占前两条，缩写更不该触发。
    test("clock queries are date/time tool rows, abbreviations are not") {
        SymbolPinyinCandidates.isClockQuery("jintian") shouldBe true
        SymbolPinyinCandidates.isClockQuery("riqi") shouldBe true
        SymbolPinyinCandidates.isClockQuery("shijian") shouldBe true
        SymbolPinyinCandidates.isClockQuery("xingqi") shouldBe true
        SymbolPinyinCandidates.isClockQuery("jt") shouldBe false
        SymbolPinyinCandidates.isClockQuery("jintianqu") shouldBe false
        SymbolPinyinCandidates.isClockQuery("jiahao") shouldBe false
        SymbolPinyinCandidates.isClockQuery("") shouldBe false
    }
})
