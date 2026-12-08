/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.ui.main.clipboard

import com.liyu.data.db.DatabaseBean
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.longs.shouldBeLessThan
import java.util.Calendar
import java.util.TimeZone

class ClipboardHistoryQueryTest : FunSpec({
    val zone = TimeZone.getTimeZone("Asia/Taipei")
    fun instant(zone: TimeZone, year: Int, month: Int, day: Int, hour: Int = 0) =
        Calendar.getInstance(zone).apply { clear(); set(year, month - 1, day, hour, 0, 0) }.timeInMillis
    val now = instant(zone, 2026, 11, 16, 12)
    val today = ClipboardHistoryQuery.calendarDays(now, zone)
    fun text(id: Int, value: String, pinned: Boolean = false, time: Long = now) =
        DatabaseBean(id = id, text = value, pinned = pinned, time = time)

    test("keyword case mode and ordinary Chinese search preserve original match offsets") {
        val records = listOf(text(1, "你好 Alpha"), text(2, "你好 alpha"), text(3, "再见"))
        ClipboardHistoryQuery.filter(records, ClipboardHistoryQuery.Options(text = "你好")).matches.size shouldBe 2
        ClipboardHistoryQuery.filter(records, ClipboardHistoryQuery.Options(text = "Alpha")).matches.size shouldBe 2
        ClipboardHistoryQuery.filter(records, ClipboardHistoryQuery.Options(text = "Alpha", caseSensitive = true)).matches.map { it.bean.id } shouldBe listOf(1)
        val hit = ClipboardHistoryQuery.filter(listOf(text(4, "🙂编号42")), ClipboardHistoryQuery.Options(text = "\\d+", regex = true)).matches.single()
        hit.spans shouldBe listOf(ClipboardHistoryQuery.Span(4, 6))
    }

    test("pinned and date filters compose") {
        val records = listOf(text(1, "验收文本", true), text(2, "验收草稿", true),
            text(3, "验收文本", false, now - 86_400_000),
            text(4, "旧验收", true, now - 8 * 86_400_000L))
        val options = ClipboardHistoryQuery.Options(text = "验收",
            pinnedOnly = true, period = ClipboardHistoryQuery.Period.TODAY)
        ClipboardHistoryQuery.filter(records, options, now, zone).matches.map { it.bean.id } shouldBe listOf(2, 1)
        ClipboardHistoryQuery.filter(records, options.copy(pinnedOnly = false, period = ClipboardHistoryQuery.Period.WEEK), now, zone)
            .matches.map { it.bean.id } shouldBe listOf(2, 1, 3)
        ClipboardHistoryQuery.filter(records, options.copy(pinnedOnly = false, period = ClipboardHistoryQuery.Period.ALL), now, zone)
            .matches.map { it.bean.id } shouldBe listOf(2, 1, 4, 3)
    }

    test("fixed today yesterday and earlier groups use local calendar days") {
        ClipboardHistoryQuery.group(text(1, "", true), today) shouldBe "置顶"
        ClipboardHistoryQuery.group(text(2, ""), today) shouldBe "今天"
        ClipboardHistoryQuery.group(text(3, "", time = now - 86_400_000), today) shouldBe "昨天"
        ClipboardHistoryQuery.group(text(4, "", time = now - 8 * 86_400_000L), today) shouldBe "更早"
    }

    test("calendar-day grouping and seven-day filters follow DST instead of fixed 24-hour offsets") {
        val ny = TimeZone.getTimeZone("America/New_York")
        val noon = instant(ny, 2026, 3, 8, 12)
        val start = instant(ny, 2026, 3, 8)
        val weekStart = instant(ny, 2026, 3, 2)
        val days = ClipboardHistoryQuery.calendarDays(noon, ny)
        ClipboardHistoryQuery.group(text(1, "", time = start - 1), days) shouldBe "昨天"
        ClipboardHistoryQuery.group(text(2, "", time = start), days) shouldBe "今天"
        val records = listOf(text(1, "", time = weekStart - 1), text(2, "", time = weekStart))
        ClipboardHistoryQuery.filter(records, ClipboardHistoryQuery.Options(period = ClipboardHistoryQuery.Period.WEEK), noon, ny)
            .matches.map { it.bean.id } shouldBe listOf(2)
        // This historical DST transition skipped midnight itself; previous/next days still start at 00:00.
        val saoPaulo = TimeZone.getTimeZone("America/Sao_Paulo")
        val missingMidnight = ClipboardHistoryQuery.calendarDays(instant(saoPaulo, 2018, 11, 4, 12), saoPaulo)
        missingMidnight.yesterday shouldBe instant(saoPaulo, 2018, 11, 3)
        missingMidnight.today shouldBe instant(saoPaulo, 2018, 11, 4, 1)
        missingMidnight.tomorrow shouldBe instant(saoPaulo, 2018, 11, 5)
    }

    test("invalid and unsupported regex report an error without throwing") {
        for (pattern in listOf("(", "[", "(a)\\1")) {
            ClipboardHistoryQuery.filter(listOf(text(1, "a")), ClipboardHistoryQuery.Options(text = pattern, regex = true)).error.shouldNotBeNull()
        }
    }

    test("ordinary Chinese character classes stay available without enabling Aa") {
        for (pattern in listOf("[中文]", "[一-龥]+", "^(?:你|您)好$")) {
            ClipboardHistoryQuery.validateRegex(pattern, false).shouldBeNull()
        }
        ClipboardHistoryQuery.filter(listOf(text(1, "中文")), ClipboardHistoryQuery.Options(text = "[中文]+", regex = true)).matches.size shouldBe 1
        ClipboardHistoryQuery.filter(listOf(text(1, "你好")), ClipboardHistoryQuery.Options(text = "^(?:你|您)好$", regex = true)).matches.size shouldBe 1
    }

    test("upstream Unicode case-fold hang samples are blocked before compilation and work in Aa mode") {
        for (code in 0x1C80..0x1C88) {
            val rune = code.toChar().toString()
            for (pattern in listOf(rune, "[$rune]", "[0-$rune]", "[^$rune]*", "$rune*")) {
                ClipboardHistoryQuery.validateRegex(pattern, false).shouldNotBeNull()
                ClipboardHistoryQuery.validateRegex(pattern, true).shouldBeNull()
                ClipboardHistoryQuery.filter(listOf(text(1, rune)), ClipboardHistoryQuery.Options(text = pattern, regex = true, caseSensitive = true)).error.shouldBeNull()
            }
        }
        for (pattern in listOf("[^0-\uFFFD]*", "[a-中]", "\\p{L}+", "\\x{1c80}")) {
            ClipboardHistoryQuery.validateRegex(pattern, false).shouldNotBeNull()
            ClipboardHistoryQuery.filter(listOf(text(1, "中文ᲀ")), ClipboardHistoryQuery.Options(text = pattern, regex = true, caseSensitive = true)).error.shouldBeNull()
        }
    }

    test("inline case-fold flags cannot bypass Aa safety checks") {
        for (pattern in listOf("(?i)ᲀ", "(?si:abc)", "(?-i:abc)", "(?mi)[0-中]")) {
            ClipboardHistoryQuery.validateRegex(pattern, true).shouldNotBeNull()
            ClipboardHistoryQuery.validateRegex(pattern, false).shouldNotBeNull()
        }
    }

    test("literal leading closing and opening brackets cannot bypass the Unicode range guard") {
        // These are validation-only in insensitive mode: never compile a known hanging input.
        for (pattern in listOf("[]-\uFFFD]", "[^]-\uFFFD]", "[[-\uFFFD]", "[\\]-\uFFFD]", "[a-😀]")) {
            ClipboardHistoryQuery.validateRegex(pattern, false).shouldNotBeNull()
            ClipboardHistoryQuery.validateRegex(pattern, true).shouldBeNull()
        }
        ClipboardHistoryQuery.filter(listOf(text(1, "]")),
            ClipboardHistoryQuery.Options(text = "[]-\uFFFD]", regex = true, caseSensitive = true)).matches.size shouldBe 1
        // Keyword mode does not compile or reinterpret literal regex-looking clipboard text.
        ClipboardHistoryQuery.filter(listOf(text(2, "[]-\uFFFD]")),
            ClipboardHistoryQuery.Options(text = "[]-\uFFFD]")).matches.size shouldBe 1
    }

    test("nested repetition search remains bounded on a long nonmatching clipboard record") {
        val started = System.nanoTime()
        val result = ClipboardHistoryQuery.filter(listOf(text(1, "a".repeat(200_000) + "!")),
            ClipboardHistoryQuery.Options(text = "(a+)+$", regex = true))
        result.error.shouldBeNull()
        result.matches.size shouldBe 0
        ((System.nanoTime() - started) / 1_000_000).shouldBeLessThan(5_000L)
    }

    test("only the recorded text is searchable") {
        // Image rows kept their legacy columns in the entity, but nothing reads or indexes them.
        val bean = DatabaseBean(id = 1, type = DatabaseBean.BeanType.IMAGE, imagePath = "private-storage-secret.png",
            imageName = "验收图片.png", imageMime = "image/png")
        ClipboardHistoryQuery.searchableText(bean) shouldBe ""
        ClipboardHistoryQuery.filter(listOf(bean), ClipboardHistoryQuery.Options(text = "private-storage")).matches.size shouldBe 0
    }
})
