// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.text.Normalizer

/**
 * Order and scroll geometry for the one-row common punctuation strip.
 *
 * [MARKS] is a *shortcut* surface, not the full 标点 inventory: the complete family,
 * including compatibility forms, brackets and the remaining punctuation pages, still lives
 * in [ReferenceSymbolCatalog]. Overlap with that catalogue is intentional — the strip exists so
 * the marks people actually reach for while typing are one sideways flick away on the numeric
 * page, and the panel remains the place to browse everything else.
 *
 * The row is ordered by typing frequency, never by code point: the Chinese forms come first
 * because this is a Chinese IME, then the ASCII half so a second screen of the strip is worth
 * scrolling to. Do not sort this list; the tests pin the leading marks and the ASCII split.
 */
object ReferencePunctuationCatalog {

    /**
     * The strip's ordered inventory, one code point per entry.
     *
     * 中文标点 lead, then the ASCII half. Every entry is a single code point with no
     * whitespace, so a cell can render it with one glyph and TalkBack can name it.
     */
    val MARKS: List<String> = listOf(
        // Chinese marks first: what a Chinese sentence needs, most used leading.
        "，", "。", "、", "？", "！", "：", "；", "“",
        "”", "（", "）", "《", "》", "—", "…", "·",
        "～",
        // The ASCII half: reached by scrolling, not a second mode.
        ",", ".", "?", "!", ":", ";", "\"", "'",
        "(", ")", "-", "/", "\\", "@", "#", "&",
        "*", "+", "=", "%",
    )

    /**
     * 数字页顶部标点条该显示的标点：常用集合减去底部键帽已经能打出的字符。
     *
     * [hidden] 由调用方从当前主题的数字键盘读出来（[NumericPageMarks]），不手写黑名单，
     * 换主题或改布局时自动跟着变。比较用 [fold] 归一化：`？` 与 `?`、`：` 与 `:`
     * 是同一个符号的两个宽度，键盘上有一个，条上就不该再出现另一个。
     *
     * 全被过滤掉时仍返回常用集合：主题把所有标点都摆在键帽上属于极端情况，与其留一条
     * 空栏，不如保持原来的完整列表。
     */
    fun marksExcept(hidden: Set<String>): List<String> {
        if (hidden.isEmpty()) return MARKS
        val blocked = hidden.mapTo(HashSet(), ::fold)
        val kept = MARKS.filter { fold(it) !in blocked }
        return kept.ifEmpty { MARKS }
    }

    /**
     * 归一化一个标点字符，用于「键盘上有没有」的比较。
     *
     * `NFKC` 把全角 ASCII 折成半角（`？`→`?`、`！`→`!`、`：`→`:`、`；`→`;`、`（`→`(`、
     * `）`→`)`、`～`→`~`），中日韩标点（`。`、`、`、`“”`、`《》`、`—`、`·`）本身没有
     * 兼容分解，保持原样。
     *
     * 唯一的例外是中文逗号 `，`（U+FF0C）：它在 Unicode 里确有到 `,` 的兼容分解，
     * 但两者在这条条上的分工不同——条的中文半边放 `，`，ASCII 半边另有一格 `,`。若互认，
     * 数字页键帽上只要有 ASCII 逗号，中文逗号也会被一起滤掉，中文半边就少了最常用的
     * 一格，而这格恰恰是中文输入最需要的。因此 `，` 只和它自己相等。
     */
    fun fold(mark: String): String =
        if (mark == CHINESE_COMMA) mark else Normalizer.normalize(mark, Normalizer.Form.NFKC)

    /**
     * Uniform cell width: the widest mark plus its side padding, clamped to a tap-friendly band.
     *
     * All arguments are already pixels; this function performs no dp conversion so the caller
     * owns density. Widening every cell to the widest mark keeps the strip on a single grid and
     * stops the row from jittering as the eye moves across mixed-width glyphs.
     *
     * Degenerate input must not throw: a non-positive [widestMarkPx] (an unmeasured cell) and an
     * inverted band [maxPx] < [minPx] both fall back to the lower bound.
     */
    fun cellWidthPx(widestMarkPx: Int, horizontalPaddingPx: Int, minPx: Int, maxPx: Int): Int {
        val upper = maxPx.coerceAtLeast(minPx)
        if (widestMarkPx <= 0) return minPx
        return (widestMarkPx + 2 * horizontalPaddingPx).coerceIn(minPx, upper)
    }

    /** 中文逗号：与 ASCII 逗号唯一天然不同的那一对，见 [fold]。 */
    private const val CHINESE_COMMA = "\uFF0C"
}
