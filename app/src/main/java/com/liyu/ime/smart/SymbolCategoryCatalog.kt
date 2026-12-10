// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.util.Log

/**
 * 详细符号页的一屏。
 *
 * 一个数据文件就是该分类的一屏，但**一屏最多 [SymbolCategoryCatalog.SCREEN_CAPACITY] 个键**：
 * `other.txt`（48 行）与 `pair.txt`（29 行）装不下一屏，按屏数均分，免得最后剩一屏只有一个键；
 * 27 行的文件（假名、部首、`sequence_number_3`）仍是一屏，第三行因此多出一个符号格
 * （见 [SymbolPadSpec.DETAIL_TAIL_SLOTS]）。
 */
data class SymbolScreen(
    /** 屏 id：`文件名#序号`，翻页后仍能指回数据。 */
    val id: String,
    /** 二级胶囊上那个字：该屏第一个可见字符（跳过变体选择符）。 */
    val label: String,
    val symbols: List<String>,
)

/**
 * 底栏一个分类。
 *
 * [icon] 是键面字形，不是「标点 / 数学」这种文字标签；换行表示第二行（如 `+×\n÷`），
 * 与参考图那枚两行小图标一致。最近使用的时钟是画出来的（[SymbolPadKind.RECENT]），
 * 这里仍留一个时钟字符作无障碍名与回退。
 */
data class SymbolCategory(
    val id: String,
    val title: String,
    val icon: String,
    val screens: List<SymbolScreen>,
)

/**
 * 详细符号页的分类与屏数据，全部来自随包资产 `assets/symbol` 下的 txt。
 *
 * 为什么单独一层：数据是 36 份「一字符一行」的文本，分类/屏/键的切法必须能脱离 Android
 * 单测（[build]），窗口只负责读资产（[load]）与翻页状态。不把 36 份数据抄成 Kotlin 字面量，
 * 换数据文件即可换内容。
 *
 * 分类内容严格互斥，互斥靠**按字符集过滤**（不是再手写一份清单）：
 *  - `中` 只收非 ASCII 字符：数据里混着 `- # @`，那是「英」的内容；
 *  - `英` 只收 ASCII 可见字符：数据里混着 `· … ÷ ¥ €`，那是中文与符号分类的内容；
 *  - `{}` 只收括号与引号：`pair.txt` 里混着 `ʚ ɞ`、`╯ ╰` 这类装饰对，不属于括号；
 *  - `$¥€` 只收 Unicode `Sc`（货币符号）：`currency.txt` 里混着 `{}[]<>`、`§ ¶` 等；
 *  - `+×÷` 不收汉字与括号。
 */
object SymbolCategoryCatalog {
    private const val TAG = "SymbolCategory"
    private const val ASSET_DIR = "symbol"

    /**
     * 一屏最多几个键。
     *
     * 微信每屏 26 个（10 + 10 + 6，第三行还挤着 `123` 与 `⌫`）；但随包数据有 9 个文件是 27 行，
     * 按 26 切会在后面多出一屏只有 1 个键。所以上限取 27：第三行允许放 7 个符号，
     * 其余屏仍是标准的 10 + 10 + 6。
     */
    const val SCREEN_CAPACITY = 27

    /** 最近使用分类的 id；它的内容来自 [com.liyu.data.SymbolHistory]，不在资产里。 */
    const val RECENT_ID = "recent"

    /** 详细符号页打开时选中的分类：中文标点。 */
    const val INITIAL_ID = "zh"

    /** 最近使用的时钟字形（只作无障碍名；键面由 [SymbolPadKind.RECENT] 画线稿）。 */
    const val CLOCK_ICON = "\uD83D\uDD50"

    /** 资产里的一份符号文件：`name` 是不含 `.txt` 的基名。 */
    data class Source(val name: String, val text: String)

    private data class Definition(
        val id: String,
        val title: String,
        val icon: String,
        val files: List<String>,
        val keep: (String) -> Boolean = { true },
    )

    /**
     * 底栏 11 个分类（`←` 之后），顺序照微信：最近 / 中 / 英 / 括号 / 货币 / 数学 /
     * 数字序号 / 拼音 / 假名 / 希腊 / 特殊符号。
     *
     * 希腊与特殊符号拆成两格：`greek_1/2` 是纯希腊字母，`special_1..5` 是图形、箭头、装饰、
     * 棋子与音符，混在一格就不是「内容单一类」了；拆开后每一格各自单一，底栏仍是 12 格
     * （`←` + 11），恰好是参考图的格数。
     */
    private val DEFINITIONS: List<Definition> = listOf(
        Definition(
            id = "zh",
            title = "中文标点",
            icon = "中",
            files = listOf("chinese"),
            keep = ::isChineseMark,
        ),
        Definition(
            id = "en",
            title = "英文符号",
            icon = "英",
            files = listOf("english_common", "english"),
            keep = ::isAsciiMark,
        ),
        Definition(
            id = "brackets",
            title = "括号引号",
            icon = "{ }",
            files = listOf("parentheses", "pair"),
            keep = ::isBracket,
        ),
        Definition(
            id = "currency",
            title = "货币符号",
            icon = "$¥\n€",
            files = listOf("currency"),
            keep = ::isCurrency,
        ),
        Definition(
            id = "math",
            title = "数学符号",
            icon = "+×\n÷",
            files = listOf("math", "other"),
            keep = ::isMathMark,
        ),
        Definition(
            id = "numbers",
            title = "数字序号",
            icon = "一二\n三",
            files = listOf("sequence_number_1", "sequence_number_2", "sequence_number_3"),
        ),
        Definition(
            id = "pinyin",
            title = "拼音注音",
            icon = "ǎ",
            files = listOf(
                "pinyin",
                "latin_1", "latin_2", "latin_3",
                "phonetica_1", "phonetica_2",
                "radical_1", "radical_2", "radical_3",
            ),
        ),
        Definition(
            id = "kana",
            title = "日文假名",
            icon = "あ",
            files = listOf(
                "japanese_hiragana_1", "japanese_hiragana_2", "japanese_hiragana_3",
                "japanese_katakana_1", "japanese_katakana_2", "japanese_katakana_3",
            ),
        ),
        Definition(
            id = "greek",
            title = "希腊字母",
            icon = "Ω",
            files = listOf("greek_1", "greek_2"),
        ),
        Definition(
            id = "symbols",
            title = "特殊符号",
            icon = "✦",
            files = listOf("special_1", "special_2", "special_3", "special_4", "special_5"),
        ),
    )

    /** 底栏图标顺序（不含 `←`）：最近使用在前，其余照 [DEFINITIONS]。 */
    val categoryIds: List<String> = listOf(RECENT_ID) + DEFINITIONS.map { it.id }

    /** 最近使用分类：内容来自历史，屏数与资产分类同一套切法。 */
    fun recentCategory(history: List<String>): SymbolCategory = SymbolCategory(
        id = RECENT_ID,
        title = "最近使用",
        icon = CLOCK_ICON,
        screens = screens("recent", history),
    )

    /**
     * 把读到的资产文本切成分类与屏。纯函数：单测直接喂 [Source] 列表，不碰 Android。
     *
     * 缺文件的分类整格消失（资产缺一份不该让整页打不开）；分类内符号被过滤空也同样消失。
     */
    fun build(sources: List<Source>): List<SymbolCategory> {
        val byName = sources.associateBy { it.name }
        return DEFINITIONS.mapNotNull { definition ->
            val screens = definition.files.flatMap { file ->
                val text = byName[file]?.text ?: return@flatMap emptyList()
                screens(file, parse(text).filter(definition.keep))
            }
            if (screens.isEmpty()) {
                null
            } else {
                SymbolCategory(definition.id, definition.title, definition.icon, screens)
            }
        }
    }

    /** 从随包资产读 36 份符号文件；一份都读不到时退回内置的少量常用标点，页面照常打得开。 */
    fun load(context: Context): List<SymbolCategory> {
        val sources = DEFINITIONS.flatMap { it.files }.distinct().mapNotNull { name ->
            runCatching {
                context.assets.open("$ASSET_DIR/$name.txt").bufferedReader().use {
                    Source(name, it.readText())
                }
            }.getOrElse {
                Log.w(TAG, "缺少符号数据 $ASSET_DIR/$name.txt", it)
                null
            }
        }
        return build(sources).ifEmpty { fallback() }
    }

    /**
     * 一屏一字符：按行切，**不按字符拆**。
     *
     * `pair.txt` 的一行是成对的两个字符（`“ ”`），`special_*.txt` 里有 `◀︎`、`︎●` 这类带变体
     * 选择符的组合，按 `Char` 拆会把它们拆成两个没法上屏的键。空行只是文件尾的换行。
     */
    internal fun parse(text: String): List<String> =
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()

    /**
     * 一个文件切成一到多屏。
     *
     * 超过 [SCREEN_CAPACITY] 时按屏数**均分**（48 → 24 + 24，29 → 15 + 14），不按固定 27 切，
     * 否则末尾会剩一屏只有两三个键。
     */
    fun screens(name: String, symbols: List<String>): List<SymbolScreen> {
        if (symbols.isEmpty()) return emptyList()
        val count = (symbols.size + SCREEN_CAPACITY - 1) / SCREEN_CAPACITY
        val size = (symbols.size + count - 1) / count
        return symbols.chunked(size).mapIndexed { index, chunk ->
            SymbolScreen("$name#$index", chipLabel(chunk, index), chunk)
        }
    }

    /** 胶囊上那个字：跳过 `◀︎`、`︎●` 前面的变体选择符与零宽连接符，否则格子是空的。 */
    private fun chipLabel(symbols: List<String>, index: Int): String {
        val first = symbols.firstOrNull().orEmpty()
        var offset = 0
        while (offset < first.length) {
            val codePoint = first.codePointAt(offset)
            if (codePoint != VARIATION_TEXT && codePoint != VARIATION_EMOJI && codePoint != ZWJ) {
                return String(Character.toChars(codePoint))
            }
            offset += Character.charCount(codePoint)
        }
        return (index + 1).toString()
    }

    /** ASCII 可见字符：英文分类只收这一档。 */
    private fun isAsciiMark(value: String): Boolean =
        value.isNotEmpty() && value.all { it.code in ASCII_START..ASCII_END }

    /** 中文分类一个 ASCII 字符都不收，避免和「英」重复。 */
    private fun isChineseMark(value: String): Boolean =
        value.isNotEmpty() && value.none { it.code in ASCII_START..ASCII_END }

    /** 括号分类：整串只能是括号/引号与分隔空格，`ʚ ɞ` 这类装饰对不算。 */
    private fun isBracket(value: String): Boolean =
        value.any { it in BRACKET_CHARS } && value.all { it.isWhitespace() || it in BRACKET_CHARS }

    /** 货币分类：每个码位都必须是 Unicode 的货币符号（`Sc`）。 */
    private fun isCurrency(value: String): Boolean {
        if (value.isEmpty()) return false
        var offset = 0
        while (offset < value.length) {
            val codePoint = value.codePointAt(offset)
            if (Character.getType(codePoint) != Character.CURRENCY_SYMBOL.toInt()) return false
            offset += Character.charCount(codePoint)
        }
        return true
    }

    /** 数学分类不收汉字与括号（`other.txt` 里的 `￥ ① ♀` 仍是符号，保留）。 */
    private fun isMathMark(value: String): Boolean =
        value.isNotEmpty() &&
            value.none { it in BRACKET_CHARS } &&
            value.none { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }

    /** 资产全丢时的兜底：一屏中文标点，页面能开、能上屏，不让键盘变空白。 */
    private fun fallback(): List<SymbolCategory> = listOf(
        SymbolCategory(
            id = "zh",
            title = "中文标点",
            icon = "中",
            screens = screens(
                "fallback",
                listOf("，", "。", "、", "？", "！", "：", "；", "“", "”", "（", "）", "《", "》", "…", "—"),
            ),
        ),
    )

    private const val ASCII_START = 0x21
    private const val ASCII_END = 0x7e
    private const val ZWJ = 0x200D
    private const val VARIATION_TEXT = 0xFE0E
    private const val VARIATION_EMOJI = 0xFE0F

    /** 括号与引号：ASCII 半角、全角与书名号一套，数学分类拿它做排除项。 */
    private val BRACKET_CHARS: Set<Char> = (
        "()[]{}<>（）［］｛｝【】〖〗《》〈〉「」『』〔〕“”‘’«»‹›"
        ).toSet()
}
