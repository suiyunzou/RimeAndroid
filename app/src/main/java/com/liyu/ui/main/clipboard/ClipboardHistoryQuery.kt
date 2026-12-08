/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.ui.main.clipboard

import com.google.re2j.Pattern
import com.google.re2j.PatternSyntaxException
import com.liyu.data.db.DatabaseBean
import java.util.Calendar
import java.util.TimeZone

/** Search is pure and runs off the UI thread; match offsets remain UTF-16 offsets for Android spans. */
internal object ClipboardHistoryQuery {
    enum class Period { ALL, TODAY, WEEK }
    data class Options(
        val text: String = "", val regex: Boolean = false, val caseSensitive: Boolean = false,
        val pinnedOnly: Boolean = false, val period: Period = Period.ALL,
    )
    data class Span(val start: Int, val end: Int)
    data class Match(val bean: DatabaseBean, val spans: List<Span>)
    data class Result(val matches: List<Match>, val error: String? = null)
    data class CalendarDays(val yesterday: Long, val today: Long, val tomorrow: Long)

    private fun midnight(time: Long, zone: TimeZone): Calendar = Calendar.getInstance(zone).apply {
        timeInMillis = time
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }

    fun calendarDays(now: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): CalendarDays {
        val date = midnight(now, zone)
        val today = date.timeInMillis
        date.add(Calendar.DAY_OF_YEAR, -1)
        val yesterday = midnight(date.timeInMillis, zone).timeInMillis
        val next = midnight(now, zone).apply { add(Calendar.DAY_OF_YEAR, 1) }
        return CalendarDays(yesterday, today, midnight(next.timeInMillis, zone).timeInMillis)
    }

    fun searchableText(bean: DatabaseBean): String = bean.text.orEmpty()

    fun filter(
        records: List<DatabaseBean>, options: Options, now: Long = System.currentTimeMillis(),
        zone: TimeZone = TimeZone.getDefault(), keepGoing: () -> Boolean = { true },
    ): Result {
        val query = options.text
        val pattern = if (options.regex && query.isNotEmpty()) {
            val error = validateRegex(query, options.caseSensitive)
            if (error != null) return Result(emptyList(), error)
            try {
                Pattern.compile(query, if (options.caseSensitive) 0 else Pattern.CASE_INSENSITIVE).also {
                    if (it.programSize() > 20_000) return Result(emptyList(), "表达式过于复杂，请简化后重试")
                }
            } catch (error: PatternSyntaxException) {
                return Result(emptyList(), "正则表达式有误：${error.description}")
            } catch (_: StackOverflowError) {
                return Result(emptyList(), "表达式嵌套过深，请简化后重试")
            } catch (_: IllegalArgumentException) {
                return Result(emptyList(), "该表达式不受支持，请检查写法")
            }
        } else null
        val today = midnight(now, zone)
        val earliest = when (options.period) {
            Period.ALL -> Long.MIN_VALUE
            Period.TODAY -> today.timeInMillis
            Period.WEEK -> midnight(today.apply { add(Calendar.DAY_OF_YEAR, -6) }.timeInMillis, zone).timeInMillis
        }
        val matches = ArrayList<Match>()
        for (bean in records) {
            if (!keepGoing()) break
            if (options.pinnedOnly && !bean.pinned) continue
            if (bean.time < earliest) continue
            val value = searchableText(bean)
            val ranges = ArrayList<Span>()
            var found = query.isEmpty()
            if (pattern != null) {
                val matcher = pattern.matcher(value)
                while (ranges.size < 64 && matcher.find()) {
                    found = true
                    if (matcher.end() > matcher.start()) ranges.add(Span(matcher.start(), matcher.end()))
                    else break
                }
            } else if (query.isNotEmpty()) {
                var start = 0
                while (ranges.size < 64 && start <= value.length) {
                    val index = value.indexOf(query, start, ignoreCase = !options.caseSensitive)
                    if (index < 0) break
                    ranges.add(Span(index, index + query.length))
                    found = true
                    start = index + query.length
                }
            }
            if (found) matches.add(Match(bean, ranges))
        }
        return Result(matches.sortedWith(compareByDescending<Match> { it.bean.pinned }.thenByDescending { it.bean.time }.thenByDescending { it.bean.id }))
    }

    fun group(bean: DatabaseBean, days: CalendarDays = calendarDays()): String {
        if (bean.pinned) return "置顶"
        return when (bean.time) {
            in days.today until days.tomorrow -> "今天"
            in days.yesterday until days.today -> "昨天"
            else -> "更早"
        }
    }

    /**
     * RE2/J 1.8 has an upstream case-fold compilation loop for U+1C80–U+1C88
     * (google/re2j#215, #168). Never hand those modes to the compiler.
     * Aa/case-sensitive mode supports the Unicode classes without entering case folding.
     */
    fun validateRegex(query: String, caseSensitive: Boolean): String? {
        if (query.length > 512) return "表达式过长，请控制在 512 字符以内"
        if (Regex("""\(\?[imsU-]*i[imsU-]*[:)]""").containsMatchIn(query)) {
            return "请使用 Aa 按钮切换大小写，不支持表达式内的 i 标志"
        }
        var escaped = false
        var inClass = false
        var classFirst = false
        var classCanNegate = false
        var depth = 0
        // Conservatively inspect every literal range boundary, including a leading ] or [.
        // A partial character-class parser must never let a range crossing the buggy Unicode
        // block reach RE2/J. Quoted/escaped range-like text can use Aa (or keyword mode).
        val unsafeRange = (1 until query.lastIndex).any { index ->
            if (query[index] != '-') false else {
                val before = query.codePointBefore(index)
                val after = query.codePointAt(index + 1)
                minOf(before, after) <= 0x1C88 && maxOf(before, after) >= 0x1C80
            }
        }
        for (character in query) {
            if (escaped) { escaped = false; if (inClass) classFirst = false; continue }
            if (character == '\\') { escaped = true; continue }
            when {
                inClass -> {
                    if (character == '^' && classFirst && classCanNegate) classCanNegate = false
                    else if (character == ']' && !classFirst) inClass = false
                    else { classFirst = false; classCanNegate = false }
                }
                character == '[' -> { inClass = true; classFirst = true; classCanNegate = true }
                character == '(' -> { depth++; if (depth > 24) return "表达式嵌套过深，请简化后重试" }
                character == ')' -> depth--
            }
        }
        if (!caseSensitive && (unsafeRange || query.any { it.code in 0x1C80..0x1C88 } ||
                listOf("\\p", "\\P", "\\x", "\\u").any { it in query })) {
            return "该 Unicode 表达式请开启 Aa 后检索"
        }
        return null
    }
}
