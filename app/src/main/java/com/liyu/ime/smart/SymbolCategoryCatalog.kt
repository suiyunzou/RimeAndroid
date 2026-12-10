// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.util.Log

/**
 * 详细符号页的一屏。
 *
 * 一个数据文件就是该分类的一屏，一屏最多 [SymbolCategoryCatalog.SCREEN_CAPACITY] 个符号；
 * 超过时按屏数均分（目前没有超过 27 行的文件，规则留着兜底）。
 */
data class SymbolScreen(
    /** 屏 id：`文件名#序号`，翻页后仍能指回数据。 */
    val id: String,
    /** 屏位胶囊上这一屏的代表字形（微信那套 `①②/③④`、`12/34`，不是序号）。 */
    val label: String,
    val symbols: List<String>,
)

/**
 * 底栏一个分类。
 *
 * [icon] 是**未选中**时底栏格上的字形簇；[icons] 是每一屏的代表字形（顺序 = 屏序）。
 * 选中多屏分类后，底栏格显示当前屏的 [icons]；展开时每一枚子项也用它。
 *
 * 字形簇用 `\n` 分行、行内用空格分列（`+ =\n× ÷` 就是微信那枚 2×2 小图标）；最近使用的
 * 时钟是画出来的（[SymbolPadKind.RECENT]），[icon] 只作无障碍名与回退。
 */
data class SymbolCategory(
    val id: String,
    val title: String,
    val icon: String,
    val icons: List<String>,
    val screens: List<SymbolScreen>,
)

/**
 * 详细符号页的分类与屏数据，全部来自随包资产 `assets/symbol` 下的 txt。
 *
 * 分类与数据文件的对应关系照微信输入法 4.0.1 的详细符号面板：`english_common`、`pair`、
 * `other`、`t26_*`、`t9_*` 属于 123 混合页，不参与这里的 14 个分类。
 *
 * 为什么单独一层：数据是「一字符一行」的文本，分类/屏/键的切法必须能脱离 Android 单测
 * （[build]），窗口只负责读资产（[load]）与翻页状态。
 */
object SymbolCategoryCatalog {
    private const val TAG = "SymbolCategory"
    private const val ASSET_DIR = "symbol"

    /**
     * 一屏最多几个键。
     *
     * 微信每屏 26 个（10 + 10 + 6，第三行还挤着 `123` 与 `⌫`）；数据里 27 行的文件
     * （假名、部首、`sequence_number_3`）正好一屏 `10 + 10 + 7`。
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
        /** 未选中时底栏格的字形簇。 */
        val icon: String,
        /** 每一屏的代表字形；数量必须等于数据切出的屏数（单测断言）。 */
        val icons: List<String>,
        val files: List<String>,
    )

    /**
     * 底栏 14 个分类（`←` 之后），顺序照微信：最近 / 中 / 英 / 括号 / 货币 / 数学 /
     * 序号 / 拼音 / 假名 / 希腊 / 拉丁 / 注音 / 部首 / 特殊。
     *
     * 字形簇都是 2×2（`\n` 分行、行内空格分列）或单字，不是「标点 / 数学」这类文字标签。
     * 多屏分类的 [Definition.icons] 与屏一一对应，底栏会显示当前屏的那一枚。
     */
    private val DEFINITIONS: List<Definition> = listOf(
        Definition("zh", "中文标点", "中", listOf("中"), listOf("chinese")),
        Definition("en", "英文标点", "英", listOf("英"), listOf("english")),
        Definition(
            "brackets",
            "括号引号",
            "{ }\n《 》",
            listOf("{ }\n《 》"),
            listOf("parentheses"),
        ),
        Definition(
            "currency",
            "货币符号",
            "$ ¥\n£ €",
            listOf("$ ¥\n£ €"),
            listOf("currency"),
        ),
        Definition(
            "math",
            "数学符号",
            "+ =\n× ÷",
            listOf("+ =\n× ÷"),
            listOf("math"),
        ),
        Definition(
            "sequence",
            "数字序号",
            "一 二\n三 四",
            listOf("一 二\n三 四", "① ②\n③ ④", "1 2\n3 4"),
            listOf("sequence_number_1", "sequence_number_2", "sequence_number_3"),
        ),
        Definition("pinyin", "拼音声调", "ǎ", listOf("ǎ"), listOf("pinyin")),
        Definition(
            "kana",
            "日文假名",
            "あ",
            listOf("あ", "な", "が", "サ", "ヲ", "ガ"),
            listOf(
                "japanese_hiragana_1", "japanese_hiragana_2", "japanese_hiragana_3",
                "japanese_katakana_1", "japanese_katakana_2", "japanese_katakana_3",
            ),
        ),
        Definition("greek", "希腊字母", "Ω", listOf("Ω", "β"), listOf("greek_1", "greek_2")),
        Definition(
            "latin",
            "拉丁字母",
            "Á",
            listOf("Á", "ä", "Æ"),
            listOf("latin_1", "latin_2", "latin_3"),
        ),
        Definition(
            "phonetic",
            "注音符号",
            "ㄉ",
            listOf("ㄅ", "ㄆ"),
            listOf("phonetica_1", "phonetica_2"),
        ),
        Definition(
            "radical",
            "汉字部首",
            "亻",
            listOf("廴", "廾", "尢"),
            listOf("radical_1", "radical_2", "radical_3"),
        ),
        Definition(
            "special",
            "特殊符号",
            "△ ○\n□ ♡",
            listOf("☆", "©", "❀", "♛", "✳"),
            listOf("special_1", "special_2", "special_3", "special_4", "special_5"),
        ),
    )

    /** 底栏图标顺序（不含 `←`）：最近使用在前，其余照 [DEFINITIONS]。 */
    val categoryIds: List<String> = listOf(RECENT_ID) + DEFINITIONS.map { it.id }

    /** 最近使用最多两屏（容量 54），屏位用「最 / 近」两个字。 */
    private val RECENT_ICONS: List<String> = listOf("最", "近")

    /** 最近使用分类：内容来自历史，屏位图标与静态分类同一套规则。 */
    fun recentCategory(history: List<String>): SymbolCategory {
        val screens = screens("recent", history)
        return SymbolCategory(
            id = RECENT_ID,
            title = "最近使用",
            icon = CLOCK_ICON,
            icons = RECENT_ICONS,
            screens = screens.mapIndexed { index, screen ->
                screen.copy(label = RECENT_ICONS.getOrNull(index) ?: firstVisible(screen.symbols))
            },
        )
    }

    /**
     * 分类定义里配的屏位图标（顺序 = 屏序）。
     *
     * 单测用它断言「图标数 == 数据切出的屏数」，数据文件行数变动时先在这里失败，
     * 而不是在界面上出现一枚没有图标、退回首字的屏位。
     */
    fun screenIcons(categoryId: String): List<String> =
        DEFINITIONS.firstOrNull { it.id == categoryId }?.icons.orEmpty()

    /**
     * 把读到的资产文本切成分类与屏。纯函数：单测直接喂 [Source] 列表，不碰 Android。
     *
     * 缺文件的分类整格消失（资产缺一份不该让整页打不开）；屏位图标缺省时退回该屏首个可见字符。
     */
    fun build(sources: List<Source>): List<SymbolCategory> {
        val byName = sources.associateBy { it.name }
        return DEFINITIONS.mapNotNull { definition ->
            val screens = definition.files.flatMap { file ->
                val text = byName[file]?.text ?: return@flatMap emptyList()
                screens(file, parse(text))
            }
            if (screens.isEmpty()) {
                null
            } else {
                SymbolCategory(
                    definition.id,
                    definition.title,
                    definition.icon,
                    definition.icons,
                    screens.mapIndexed { index, screen ->
                        screen.copy(
                            label = definition.icons.getOrNull(index) ?: firstVisible(screen.symbols),
                        )
                    },
                )
            }
        }
    }

    /** 从随包资产读符号文件；一份都读不到时退回内置的少量常用标点，页面照常打得开。 */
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
     * 一字符一行：按行切，**不按字符拆**。
     *
     * `◀︎`、`︎●` 这类带变体选择符的组合按 `Char` 拆会变成两个没法上屏的键；空行只是文件尾。
     */
    internal fun parse(text: String): List<String> =
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()

    /**
     * 一个文件切成一到多屏。
     *
     * 超过 [SCREEN_CAPACITY] 时按屏数**均分**，不按固定容量直切，否则末尾会剩一屏只有一两个键。
     */
    fun screens(name: String, symbols: List<String>): List<SymbolScreen> {
        if (symbols.isEmpty()) return emptyList()
        val count = (symbols.size + SCREEN_CAPACITY - 1) / SCREEN_CAPACITY
        val size = (symbols.size + count - 1) / count
        return symbols.chunked(size).mapIndexed { index, chunk ->
            SymbolScreen("$name#$index", (index + 1).toString(), chunk)
        }
    }

    /**
     * 一屏第一个能看见的字符，供屏位图标兜底。
     *
     * `◀︎`、`︎●` 这类组合以变体选择符或零宽连接符开头，直接取首字符会得到一枚看不见的格子。
     */
    private fun firstVisible(symbols: List<String>): String {
        val value = symbols.firstOrNull().orEmpty()
        var offset = 0
        while (offset < value.length) {
            val codePoint = value.codePointAt(offset)
            if (codePoint != VARIATION_TEXT && codePoint != VARIATION_EMOJI && codePoint != ZWJ) {
                return String(Character.toChars(codePoint))
            }
            offset += Character.charCount(codePoint)
        }
        return "·"
    }

    /** 资产全丢时的兜底：一屏中文标点，页面能开、能上屏，不让键盘变空白。 */
    private fun fallback(): List<SymbolCategory> = listOf(
        SymbolCategory(
            id = "zh",
            title = "中文标点",
            icon = "中",
            icons = listOf("中"),
            screens = screens(
                "fallback",
                listOf("，", "。", "、", "？", "！", "：", "；", "“", "”", "（", "）", "《", "》", "…", "—"),
            ),
        ),
    )

    /** 组合字符里的零宽连接与变体选择符：它们没有自己的字形，不能当屏位图标。 */
    private const val ZWJ = 0x200D
    private const val VARIATION_TEXT = 0xFE0E
    private const val VARIATION_EMOJI = 0xFE0F
}
