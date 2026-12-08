// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * Symbol menu structure, separate from the four-row layout and scrolling.
 *
 * Root groups come from [ReferenceSymbolCatalogLazy], which reads the shipped catalogue
 * asset. [extraGroups] keeps the existing kaomoji and emoji entry points.
 *
 * Two guarantees live here, because the panel's home row is the only place a family can be
 * entered:
 *  - [homeGroups] always leads with 标点 / 数字 / 数学, even when a device font or a partial
 *    catalogue would otherwise leave one of them out;
 *  - [groups] never returns an empty list. Before this, an unreadable asset made
 *    `groups.first()` throw inside the window constructor, so the symbol panel did not open
 *    at all and none of the three families could be reached.
 */
object ReferenceSymbolCatalog {
    data class Group(val id: String, val label: String, val pages: List<Page>)
    data class Page(val id: String, val label: String, val symbols: List<String>)

    const val defaultGroupId = "punctuation"

    /** Families the home row must always expose, in this order. */
    val coreGroupIds: List<String> = listOf("punctuation", "numbers", "math")

    /** Labels of [coreGroupIds], used when a catalogue renames an id but not the label. */
    private val coreGroupLabels = listOf("标点", "数字", "数学")

    private fun single(id: String, label: String, symbols: List<String>): Group =
        Group(id, label, listOf(Page(id, label, symbols.distinct())))

    /**
     * The characters people actually open 标点 for.
     *
     * The shipped catalogue's own punctuation page leads with vertical and compatibility
     * forms (︐ ︑ ¡ ¿ ⁈), so the panel used to open on marks nobody recognises and read as
     * "there is no punctuation here". This curated page leads the family; the catalogue page
     * stays right behind it, so nothing is lost.
     *
     * The ASCII tail also carries the marks that used to sit on a letter keycap or on the
     * numeric page and no longer do (`&`, `$`, `￥`, `[`, `]`, `{`, `}`): the panel is their
     * only remaining one-tap home, so they stay listed here rather than becoming unreachable.
     */
    private val commonPunctuation: List<String> = listOf(
        "，", "。", "、", "；", "：", "！", "？", "…",
        "—", "·", "～", "“", "”", "‘", "’", "（",
        "）", "《", "》", "〈", "〉", "【", "】", "「",
        "」", "『", "』", ",", ".", "!", "?", ":",
        ";", "\"", "'", "/", "\\", "|", "&", "$",
        "￥", "[", "]", "{", "}",
    )

    /**
     * Digits in the order people pick them: the ASCII row and its full-width twin first,
     * then the separators and the notation that travels with numbers.
     */
    private val commonNumbers: List<String> = listOf(
        "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
        "０", "１", "２", "３", "４", "５", "６", "７", "８", "９",
        ".", ",", ":", "-", "+", "/", "%", "‰",
        "①", "②", "③", "½", "¼", "¾",
    )

    /**
     * Operators first: the catalogue scatters `+ - * / =` across 运算, 其他运算符 and
     * 比较关系, which is why the panel read as "乱七八糟". ASCII operators come first
     * because that is what people paste into formulas, then the typographic twins.
     */
    private val commonMath: List<String> = listOf(
        "+", "-", "*", "/", "=", "≠", "≈", "≤",
        "≥", "±", "×", "÷", "−", "∞", "√", "∑",
        "∏", "∫", "π", "%", "‰", "°", "℃", "⊥",
        "∥", "∠", "∴", "∵", "∝", "∂", "∆", "∅",
        "∈", "∉", "∩", "∪", "⊂", "⊃", "≡", "∼",
    )

    /** Leading page per family, in the order the panel should show it. */
    private val curatedPages: Map<String, Pair<String, List<String>>> = mapOf(
        "punctuation" to ("常用" to commonPunctuation),
        "numbers" to ("常用" to commonNumbers),
        "math" to ("常用" to commonMath),
    )

    private fun curatedPage(id: String): Page? {
        val (label, symbols) = curatedPages[id] ?: return null
        return Page("$id-common", label, symbols)
    }

    /** Page order for one family: the curated page leads, everything else is untouched. */
    private fun pagesOf(lazy: ReferenceSymbolCatalogLazy.Group): List<Page> {
        val pages = lazy.pages.map { Page(it.id, it.label, it.symbols) }
        val curated = curatedPage(lazy.id) ?: return pages
        return listOf(curated) + pages
    }

    /**
     * Last-resort catalogue used only when the shipped asset cannot be read or carries no
     * family. It keeps the panel open and the three core families reachable instead of
     * crashing the window; the real inventory still ships from the asset.
     */
    internal val builtinGroups: List<Group> = listOf(
        single(
            "punctuation", "标点", commonPunctuation,
        ),
        single(
            "numbers", "数字",
            listOf(
                "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
                "０", "１", "２", "３", "４", "５", "６", "７", "８", "９",
                "①", "②", "③", "④", "⑤", "Ⅰ", "Ⅱ", "Ⅲ", "ⅰ", "ⅱ", "½", "¼", "％", "‰",
            ),
        ),
        single(
            "math", "数学",
            listOf(
                "+", "−", "×", "÷", "=", "≠", "≈", "≤", "≥", "±", "∑", "∏", "∞", "√",
                "π", "∫", "∂", "∆", "∅", "∈", "∉", "∩", "∪", "⊂", "⊃", "∠", "⊥", "∥",
                "∴", "∵", "∝", "°", "℃", "％",
            ),
        ),
    )

    /** Maps the lazy loader's families onto the panel model. Pure, so tests can call it. */
    internal fun map(groups: List<ReferenceSymbolCatalogLazy.Group>): List<Group> = groups.map { lazy ->
        Group(lazy.id, lazy.label, pagesOf(lazy))
    }

    /**
     * The twelve roots follow the observed menu, in order.
     *
     * They come from the shipped catalogue asset, which carries 99 groups instead of the
     * 16 pages this file used to hard-code. Groups whose glyphs the device cannot render are
     * restored rather than dropped during the load, so the count is stable across devices.
     */
    val groups: List<Group>
        get() = map(ReferenceSymbolCatalogLazy.groups).ifEmpty { builtinGroups }

    /** Existing emoji/kaomoji entry points stay available without changing the observed root menu. */
    val extraGroups: List<Group> = listOf(
        single("emoticons", "颜文字", SymbolVariants.categories.getValue("颜文字")),
        single("emoji", "Emoji", SymbolVariants.categories.getValue("Emoji")),
    )

    /**
     * Root navigation row: the core families first and always present, then every remaining
     * family in catalogue order. A family missing from [catalog] is filled from
     * [builtinGroups], so 标点 / 数字 / 数学 are one tap away on the first screen.
     */
    internal fun homeGroups(catalog: List<Group>): List<Group> {
        val core = coreGroupIds.mapIndexed { index, id ->
            catalog.firstOrNull { it.id == id }
                ?: catalog.firstOrNull { it.label == coreGroupLabels[index] }
                ?: builtinGroups[index]
        }
        val coreIds = core.mapTo(HashSet()) { it.id }
        return core + catalog.filter { it.id !in coreIds }
    }

    fun homeGroups(): List<Group> = homeGroups(groups)

    fun defaultGroup(): Group = group(defaultGroupId) ?: homeGroups().first()

    fun group(idOrLabel: String): Group? =
        (groups + extraGroups).firstOrNull { it.id == idOrLabel || it.label == idOrLabel }
}
