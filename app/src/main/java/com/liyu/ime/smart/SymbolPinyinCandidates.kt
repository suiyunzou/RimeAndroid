// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.util.Calendar
import java.util.Locale

/**
 * 拼音符号 / 当前时间候选。
 *
 * 只在「整串精确匹配」时给出建议：`jiahao` 命中 `+`，`jiahaore` 什么都不给。
 * 这样不会把正常打字的候选污染成符号，也不需要额外的开关。
 *
 * 返回顺序即展示顺序，最多 [MAX_SUGGESTIONS] 条；调用方（紧凑候选条）把它们
 * 作为不可分页的本地候选插在最前面。
 */
object SymbolPinyinCandidates {
    /** 同一输入最多给几条，避免挤占候选栏。 */
    const val MAX_SUGGESTIONS = 3

    private val SYMBOLS: Map<String, List<String>> = buildMap {
        // 数学符号
        put("jiahao", listOf("+"))
        put("jianhao", listOf("-"))
        put("chenghao", listOf("×"))
        put("chuhao", listOf("÷"))
        put("denghao", listOf("="))
        put("budenghao", listOf("≠"))
        put("yuedenghao", listOf("≈"))
        put("xiaoyudengyu", listOf("≤"))
        put("dayudengyu", listOf("≥"))
        // 标点：先全角，再半角，方便直接插入中文或英文语境
        put("wenhao", listOf("？", "?"))
        put("tanhao", listOf("！", "!"))
        put("juhao", listOf("。", "."))
        put("douhao", listOf("，", ","))
        put("fenhao", listOf("；", ";"))
        put("maohao", listOf("：", ":"))
        put("shengluehao", listOf("…"))
        put("shuangyinhao", listOf("“”"))
        put("danyinhao", listOf("‘’"))
        put("kuohao", listOf("（）"))
        put("zhongkuohao", listOf("【】"))
        put("shuminghao", listOf("《》"))
        put("lianjiehao", listOf("-"))
        put("xiahuaxian", listOf("_"))
        put("xinghao", listOf("*"))
        put("jinghao", listOf("#"))
        put("aite", listOf("@"))
        put("baifenhao", listOf("%"))
    }

    private val TIME_WORDS: Set<String> = setOf("shijian", "xianzai")
    private val DATE_WORDS: Set<String> = setOf("riqi", "jintian")
    private val WEEKDAY_WORDS: Set<String> = setOf("xingqi", "xingqiji")

    /** 方案名提示；命中即视为拼音方案，否则退化为「preedit 是否全为字母」。 */
    private val PINYIN_SCHEMA_HINTS = listOf(
        "pinyin", "wanxiang", "luna", "flypy", "double_pinyin", "rime_ice", "terra_pinyin",
    )

    /**
     * 本机时间快照。
     *
     * 刻意不用 `java.time`：本工程 `minSdk = 21` 且未开启 core library desugaring，
     * `java.time` 在 Android 5–7 上会在类加载阶段抛 `NoClassDefFoundError`。
     * `Calendar` 从 API 1 就存在，代价只是一次字段读取。
     */
    data class ClockSnapshot(
        val year: Int,
        val month: Int,
        val day: Int,
        val hour: Int,
        val minute: Int,
        val second: Int,
        /** ISO 星期：1=周一 … 7=周日。 */
        val dayOfWeek: Int,
    )

    /** 默认时钟；[nowMillis] 可注入，便于单测。 */
    fun snapshot(nowMillis: Long = System.currentTimeMillis()): ClockSnapshot {
        val calendar = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val isoDayOfWeek = when (val day = calendar.get(Calendar.DAY_OF_WEEK)) {
            Calendar.SUNDAY -> 7
            else -> day - 1
        }
        return ClockSnapshot(
            year = calendar.get(Calendar.YEAR),
            month = calendar.get(Calendar.MONTH) + 1,
            day = calendar.get(Calendar.DAY_OF_MONTH),
            hour = calendar.get(Calendar.HOUR_OF_DAY),
            minute = calendar.get(Calendar.MINUTE),
            second = calendar.get(Calendar.SECOND),
            dayOfWeek = isoDayOfWeek,
        )
    }

    /**
     * 当前输入的符号 / 时间建议。
     *
     * [now] 注入是为了单测可复现；排序即展示顺序，最多 [MAX_SUGGESTIONS] 条。
     */
    fun suggest(input: String, now: ClockSnapshot = snapshot()): List<String> {
        val key = normalize(input)
        if (key.isEmpty()) return emptyList()
        val suggestions = when {
            key in TIME_WORDS -> listOf(clock(now, withSeconds = false), clock(now, withSeconds = true))
            key in DATE_WORDS -> listOf(isoDate(now), monthDay(now))
            key in WEEKDAY_WORDS -> listOf(weekday(now))
            else -> SYMBOLS[key].orEmpty()
        }
        return suggestions.take(MAX_SUGGESTIONS)
    }

    /** 只要小写字母：`Ni'Hao`、`ni hao`、`ni-hao` 都归一成 `nihao`。 */
    fun normalize(input: String): String = input.lowercase(Locale.ROOT).filter { it in 'a'..'z' }

    /**
     * 这一串输入问的是不是「现在的日期/时间/星期」。
     *
     * 这类候选是**工具行**，不是同音词：`jintian` 的第一顺位应该是「今天」，
     * 不是 `2026-12-05`。调用方据此把它们排到精确词之后（见
     * `CompactCandidateDelegate.publish`），符号候选不受影响。
     */
    fun isClockQuery(input: String): Boolean {
        val key = normalize(input)
        return key.isNotEmpty() && (key in TIME_WORDS || key in DATE_WORDS || key in WEEKDAY_WORDS)
    }

    /**
     * 这一帧候选是否该注入符号 / 时间。
     *
     * 空 composition 的联想候选不注入；非拼音方案只有在 preedit 全是字母
     * （允许 `'` 与空格作音节分隔）时才当作拼音输入处理。
     */
    fun shouldInject(compositionLength: Int, preedit: String?, schemaId: String): Boolean {
        if (compositionLength <= 0 && preedit.isNullOrEmpty()) return false
        val preview = preedit.orEmpty().trim()
        // 没有 preedit 就没有输入串可匹配；单凭 length 无法归一化拼音。
        if (preview.isEmpty()) return false
        val schema = schemaId.lowercase(Locale.ROOT)
        if (PINYIN_SCHEMA_HINTS.any { schema.contains(it) }) return true
        return preview.all { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' || it == ' ' }
    }

    private fun clock(now: ClockSnapshot, withSeconds: Boolean): String = buildString {
        append(pad2(now.hour))
        append(':')
        append(pad2(now.minute))
        if (withSeconds) {
            append(':')
            append(pad2(now.second))
        }
    }

    private fun isoDate(now: ClockSnapshot): String =
        "${now.year}-${pad2(now.month)}-${pad2(now.day)}"

    /** `M月d日` 不补零，贴近中文书写习惯。 */
    private fun monthDay(now: ClockSnapshot): String = "${now.month}月${now.day}日"

    /** [ClockSnapshot.dayOfWeek] 是 ISO 序：1=周一 … 7=周日。 */
    private fun weekday(now: ClockSnapshot): String = "星期" + WEEKDAY_CHARS[now.dayOfWeek % 7]

    private fun pad2(value: Int): String = if (value < 10) "0$value" else value.toString()

    private const val WEEKDAY_CHARS = "日一二三四五六"
}
