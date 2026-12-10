// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.math.abs

/**
 * 符号页：HOME 混合页、DETAIL 详细符号页、分类数据、几何与命中。
 *
 * 分类内容与屏直接读 `app/src/main/assets/symbol` 下的 36 份真实数据，所以「中里没有 ASCII」
 * 「数学里没有汉字」「一二三三屏」这类互斥断言盯的是随包数据本身，而不是测试里另编的一份。
 * 运行时 [SymbolPadView] 只负责把这份数据画出来。
 */
class SymbolPadSpecTest : FunSpec({
    fun near(actual: Float, expected: Float) = abs(actual - expected) < 0.01f

    fun sourceDir(): File {
        val candidates = listOf(
            File("src/main/assets/symbol"),
            File("../app/src/main/assets/symbol"),
            File("app/src/main/assets/symbol"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("找不到符号资产目录（工作目录 ${File(".").absolutePath}）")
    }

    fun assetSources(): List<SymbolCategoryCatalog.Source> = sourceDir()
        .listFiles { file -> file.extension == "txt" }
        .orEmpty()
        .sortedBy { it.name }
        .map { SymbolCategoryCatalog.Source(it.nameWithoutExtension, it.readText()) }

    val categories = SymbolCategoryCatalog.build(assetSources())

    fun category(id: String): SymbolCategory =
        categories.firstOrNull { it.id == id } ?: error("分类 $id 不存在")

    /** 底栏顺序与 [SymbolCategoryCatalog.categoryIds] 一致，只是最近使用由窗口现取。 */
    val detailCategories = listOf(
        SymbolCategoryCatalog.recentCategory(emptyList()),
    ) + categories

    test("HOME 四行：数字行、符号行、标点功能行、←/😊/12/34/空格/换行") {
        val home = SymbolPadSpec.HOME
        home.rows.size shouldBe 4
        home.isHome shouldBe true
        home[0].keys.map { it.text } shouldBe "1234567890".map { it.toString() }
        home[0].keys.all { it.kind == SymbolPadKind.COMMIT } shouldBe true
        home[1].keys.map { it.text } shouldBe listOf("-", "/", ":", "~", "(", ")", "…", "@", "“", "”")
        home[2].keys.map { it.label } shouldBe listOf("符号", "。", "，", "、", "？", "！", ".", "⌫")
        home[2].keys.map { it.kind } shouldBe listOf(
            SymbolPadKind.DETAIL,
            SymbolPadKind.COMMIT,
            SymbolPadKind.COMMIT,
            SymbolPadKind.COMMIT,
            SymbolPadKind.COMMIT,
            SymbolPadKind.COMMIT,
            SymbolPadKind.COMMIT,
            SymbolPadKind.DELETE,
        )
        home[3].keys.map { it.kind } shouldBe listOf(
            SymbolPadKind.LETTERS,
            SymbolPadKind.EMOJI,
            SymbolPadKind.NUMBERS,
            SymbolPadKind.SPACE,
            SymbolPadKind.ENTER,
        )
        home[3].keys.map { it.label } shouldBe listOf("←", "😊", "12/34", "空格", "↵")
        // 每行权重个数与键数一致，几何才能铺满。
        home.rows.forEach { row -> row.weights.size shouldBe row.size }
        // 标点条差集的数据来源：首页能直接上屏的字符。
        SymbolPadSpec.homeCommitMarks.containsAll(listOf("。", "，", "、", "？", "！", ".", "-", "/", "1", "0")) shouldBe true
        SymbolPadSpec.homeCommitMarks.contains("⌫") shouldBe false
    }

    test("HOME 几何：四行等高、每行铺满左右边距，与 26 键同一套边距") {
        val density = 3f
        val width = 1080f
        val body = 212f * density
        val g = SymbolPadGeometry(width, body, density)
        val home = SymbolPadSpec.HOME
        near(g.pitch(home) * SymbolPadGeometry.HOME_ROWS, body) shouldBe true
        near(g.capHeight(home), g.pitch(home) - g.gapY) shouldBe true
        near(g.edge, ReferenceQwertyGeometry.EDGE * density) shouldBe true
        (0 until SymbolPadGeometry.HOME_ROWS).forEach { index ->
            val boxes = g.row(home, index)
            boxes.size shouldBe home[index].size
            near(boxes.first().left, g.edge) shouldBe true
            near(boxes.last().right, width - g.edge) shouldBe true
            boxes.zipWithNext().forEach { (left, right) -> near(right.left - left.right, g.gapX) shouldBe true }
            boxes.forEach { box ->
                near(box.height, g.capHeight(home)) shouldBe true
                near(box.top, index * g.pitch(home) + g.gapY / 2f) shouldBe true
            }
        }
        val digits = g.row(home, 0)
        digits.all { near(it.width, digits.first().width) } shouldBe true
        val marks = g.row(home, 2)
        marks.size shouldBe 8
        // 参考图实测比例 135:113:135 → 「符号」与 ⌫ 各 1.2 格，六个标点等宽。
        near(marks[0].width / marks[1].width, SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true
        near(marks.last().width / marks[1].width, SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true
        marks.subList(1, 7).all { near(it.width, marks[1].width) } shouldBe true
        // 底行按自己的权重铺满：空格吃掉剩余宽度。
        val bottom = g.row(home, 3)
        near(bottom.first().left, g.edge) shouldBe true
        near(bottom.last().right, width - g.edge) shouldBe true
        (bottom[3].width > bottom[0].width * 2f) shouldBe true
    }

    test("分类数据：11 个分类、顺序照参考图，最近使用排第一") {
        SymbolCategoryCatalog.categoryIds shouldBe listOf(
            SymbolCategoryCatalog.RECENT_ID,
            "zh", "en", "brackets", "currency", "math",
            "numbers", "pinyin", "kana", "greek", "symbols",
        )
        categories.map { it.id } shouldBe SymbolCategoryCatalog.categoryIds.drop(1)
        // 每个分类至少一屏；屏内至少 2 个键（均分不会切出单键屏）、最多 26 个。
        categories.forEach { category ->
            (category.screens.isNotEmpty()) shouldBe true
            category.screens.forEach { screen ->
                (screen.symbols.size in 2..SymbolCategoryCatalog.SCREEN_CAPACITY) shouldBe true
            }
            // 胶囊标签是分类内的屏序号，从 1 连到屏数，永远可读。
            category.screens.map { it.label } shouldBe
                (1..category.screens.size).map { it.toString() }
        }
    }

    test("分类内容互斥：中无 ASCII、英纯 ASCII、数学无汉字无括号、货币只收 Sc") {
        val zh = category("zh")
        zh.screens.size shouldBe 1
        zh.screens.flatMap { it.symbols }.forEach { symbol ->
            symbol.any { it.code in 0x21..0x7e } shouldBe false
        }
        zh.screens.flatMap { it.symbols } shouldContain "，"

        val en = category("en")
        en.screens.size shouldBe 2
        en.screens.flatMap { it.symbols }.forEach { symbol ->
            symbol.all { it.code in 0x21..0x7e } shouldBe true
        }
        // 数据文件里混进中文/全角符号的行被挡掉（`·` 与 `…` 属于中文分类）。
        en.screens.flatMap { it.symbols } shouldContain "\\"
        (en.screens.any { "·" in it.symbols }) shouldBe false

        val math = category("math")
        math.screens.size shouldBe 3
        math.screens.flatMap { it.symbols }.forEach { symbol ->
            symbol.none { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } shouldBe true
            symbol.none { it in "()[]{}<>（）［］｛｝【】〖〗《》〈〉「」『』〔〕“”‘’«»‹›" } shouldBe true
        }
        math.screens.flatMap { it.symbols }.containsAll(listOf("+", "×", "÷", "≠", "≈")) shouldBe true

        val currency = category("currency")
        currency.screens.size shouldBe 1
        currency.screens.flatMap { it.symbols }.forEach { symbol ->
            symbol.all { Character.getType(it.code) == Character.CURRENCY_SYMBOL.toInt() } shouldBe true
        }
        currency.screens.flatMap { it.symbols }.containsAll(listOf("$", "¥", "€", "£")) shouldBe true

        val brackets = category("brackets")
        brackets.screens.size shouldBe 2
        brackets.screens.flatMap { it.symbols }.forEach { symbol ->
            symbol.any { it in "()[]{}<>（）［］｛｝【】〖〗《》〈〉「」『』〔〕“”‘’«»‹›" } shouldBe true
        }
        // 成对文件一行是两个字符，原样当一格，没有被拆成两个键。
        brackets.screens.flatMap { it.symbols } shouldContain "“ ”"
    }

    test("一二三 4 屏、假名 12 屏：27 行文件按 14 + 13 均分") {
        val numbers = category("numbers")
        // 26 / 26 / 14 / 13：`sequence_number_3` 的 27 行被均分，不留单键屏。
        numbers.screens.map { it.symbols.size } shouldBe listOf(26, 26, 14, 13)
        numbers.screens.map { it.label } shouldBe listOf("1", "2", "3", "4")
        numbers.screens[0].symbols.first() shouldBe "㈠"
        numbers.screens[0].symbols.last() shouldBe "Ⅻ"
        numbers.screens[1].symbols.first() shouldBe "①"
        numbers.screens[2].symbols.first() shouldBe "⁰"
        numbers.screens[3].symbols.first() shouldBe "₄"

        category("kana").screens.size shouldBe 12
        category("kana").screens.first().symbols.first() shouldBe "あ"
        category("greek").screens.size shouldBe 2
        category("greek").screens.first().symbols.first() shouldBe "Α"
        category("symbols").screens.size shouldBe 5
        // 带变体选择符的组合原样保留，不按 Char 拆。
        category("symbols").screens.flatMap { it.symbols } shouldContain "◀︎"
        category("pinyin").screens.size shouldBe 11
        category("pinyin").screens.first().symbols shouldContain "ā"
    }

    test("超过一屏的数据文件按屏数均分，不留单键空屏") {
        val long = (1..48).map { "s$it" }
        val screens = SymbolCategoryCatalog.screens("other", long)
        screens.size shouldBe 2
        screens.map { it.symbols.size } shouldBe listOf(24, 24)
        screens.map { it.id } shouldBe listOf("other#0", "other#1")

        val odd = SymbolCategoryCatalog.screens("pair", (1..29).map { "p$it" })
        odd.size shouldBe 2
        odd.map { it.symbols.size } shouldBe listOf(15, 14)

        // 27 行不再是一屏：均分成 14 + 13，不会出现 1 个键的屏。
        val overflow = SymbolCategoryCatalog.screens("one", (1..27).map { "x$it" })
        overflow.size shouldBe 2
        overflow.map { it.symbols.size } shouldBe listOf(14, 13)
        overflow.forEach { (it.symbols.size >= 2) shouldBe true }

        // 空数据没有屏（最近使用为空时就是这种形态）。
        SymbolCategoryCatalog.screens("none", emptyList()) shouldBe emptyList()
    }

    test("详细符号页：三行按本页符号数均分，第三行 123 + 本行符号 + ⌫") {
        val page = SymbolPadSpec.detailPage(detailCategories, "zh")
        page.mode shouldBe SymbolPadMode.DETAIL
        page.rows.size shouldBe 3
        page.selectedCategoryId shouldBe "zh"
        page.screenCount shouldBe 1
        // 23 个中文标点：8 / 8 / 7（不是 10/10/3，否则行尾留一个大洞）。
        val zh = category("zh").screens[0].symbols
        page[0].keys.map { it.text } shouldBe zh.take(8)
        page[1].keys.map { it.text } shouldBe zh.subList(8, 16)
        page[2].size shouldBe 9
        page[2].keys[1].text shouldBe zh[16]
        page[2].keys.first().kind shouldBe SymbolPadKind.NUMBERS
        page[2].keys.first().label shouldBe "123"
        page[2].keys.last().kind shouldBe SymbolPadKind.DELETE
        page[2].keys.last().label shouldBe "⌫"
        near(page[2].weights.first(), SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true
        near(page[2].weights.last(), SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true
        // 三行都不留空行、也不留空键。
        page.rows.forEach { row -> (row.size > 0) shouldBe true }

        // 底栏：← 与 11 个分类，等分整行。
        page.categoryBar.size shouldBe 12
        page.categoryBar.first().kind shouldBe SymbolPadKind.LETTERS
        page.categoryBar[1].kind shouldBe SymbolPadKind.RECENT
        page.categoryBar[1].text shouldBe SymbolCategoryCatalog.RECENT_ID
        page.categoryBar.drop(2).map { it.text } shouldBe categories.map { it.id }
        page.categoryBar[2].label shouldBe "中"
        // 两行小图标用换行表达第二行，不是「标点/数学」这种文字标签。
        page.categoryBar.first { it.text == "math" }.label shouldBe "+×\n÷"
        page.categoryBar.first { it.text == "currency" }.label shouldBe "$¥\n€"
    }

    test("行分配：26→10/10/6、23→8/8/7、7→3/2/2，永远不留整行空白") {
        SymbolPadSpec.rowCounts(26) shouldBe listOf(10, 10, 6)
        SymbolPadSpec.rowCounts(23) shouldBe listOf(8, 8, 7)
        SymbolPadSpec.rowCounts(25) shouldBe listOf(9, 8, 8)
        SymbolPadSpec.rowCounts(20) shouldBe listOf(7, 7, 6)
        SymbolPadSpec.rowCounts(7) shouldBe listOf(3, 2, 2)
        SymbolPadSpec.rowCounts(5) shouldBe listOf(2, 2, 1)
        SymbolPadSpec.rowCounts(3) shouldBe listOf(1, 1, 1)
        // 少于 3 个：一行一个，剩余行留空（最近使用才有一两个键时的极端情况）。
        SymbolPadSpec.rowCounts(2) shouldBe listOf(1, 1, 0)
        SymbolPadSpec.rowCounts(1) shouldBe listOf(1, 0, 0)
        SymbolPadSpec.rowCounts(0) shouldBe listOf(0, 0, 0)
        // 任何符号数下，三行之和都等于符号数、没有一行超过 10。
        (0..26).forEach { count ->
            val rows = SymbolPadSpec.rowCounts(count)
            rows.sum() shouldBe count
            rows.all { it in 0..SymbolPadSpec.SYMBOL_ROW_SIZE } shouldBe true
        }
        // 3 个以上时三行都参与排版（没有整行空白），6 个以上时没有一行只剩 1 个键。
        (3..26).forEach { count ->
            val rows = SymbolPadSpec.rowCounts(count)
            rows.count { it > 0 } shouldBe 3
            if (count >= 6) rows.all { it >= 2 } shouldBe true
        }
    }

    test("详细符号页：稀疏分类铺满三行，屏序号越界被夹住") {
        // 货币只有 7 个：3 / 2 / 2，第三行 123 + 2 + ⌫，不再整行空白。
        val currency = SymbolPadSpec.detailPage(detailCategories, "currency")
        val marks = category("currency").screens[0].symbols
        currency[0].keys.map { it.text } shouldBe marks.take(3)
        currency[1].keys.map { it.text } shouldBe marks.subList(3, 5)
        currency[2].keys.map { it.text } shouldBe listOf("", marks[5], marks[6], "")
        currency[2].size shouldBe 4

        // 27 行文件被均分后，一二三有 4 屏；越界夹到最后一屏。
        val page = SymbolPadSpec.detailPage(detailCategories, "numbers", screenIndex = 2)
        page.screenIndex shouldBe 2
        page.screenCount shouldBe 4
        // 14 个符号的一屏：5 / 5 / 4，第三行 123 + 4 + ⌫。
        page[0].size shouldBe 5
        page[1].size shouldBe 5
        page[2].size shouldBe 6

        val clamped = SymbolPadSpec.detailPage(detailCategories, "numbers", screenIndex = 99)
        clamped.screenIndex shouldBe 3
        // 未知分类退回初始分类；空分类列表也不崩。
        SymbolPadSpec.detailPage(detailCategories, "nope").selectedCategoryId shouldBe "zh"
        val empty = SymbolPadSpec.detailPage(emptyList(), "zh")
        empty.categoryBar.size shouldBe 1
        empty.categoryBar.single().kind shouldBe SymbolPadKind.LETTERS
        empty.emptyHint shouldBe "符号数据缺失"
    }

    test("最近使用为空：不弹胶囊、显示空态，上屏后按最近顺序排") {
        val empty = SymbolPadSpec.detailPage(detailCategories, SymbolCategoryCatalog.RECENT_ID, screensOpen = true)
        empty.screenCount shouldBe 0
        empty.screens shouldBe emptyList()
        empty.emptyHint shouldBe "暂无最近使用"
        // 空态没有符号键，第三行仍只有 123 与 ⌫。
        empty[0].keys shouldBe emptyList()
        empty[1].keys shouldBe emptyList()
        empty[2].size shouldBe 2

        val recent = SymbolCategoryCatalog.recentCategory(listOf("，", "。", "？"))
        recent.screens.size shouldBe 1
        recent.screens[0].symbols shouldBe listOf("，", "。", "？")
        val page = SymbolPadSpec.detailPage(listOf(recent) + categories, SymbolCategoryCatalog.RECENT_ID)
        // 3 个符号：1 / 1 / 1，三行都参与排版，不留空白行。
        page[0].keys.map { it.text } shouldBe listOf("，")
        page[1].keys.map { it.text } shouldBe listOf("。")
        page[2].keys.map { it.text } shouldBe listOf("", "？", "")
        page.emptyHint shouldBe ""
    }

    test("二级胶囊：屏数 >1 才展开，标签是屏序号，选中屏有序号") {
        val closed = SymbolPadSpec.detailPage(detailCategories, "numbers")
        closed.screens shouldBe emptyList()

        val open = SymbolPadSpec.detailPage(detailCategories, "numbers", screenIndex = 1, screensOpen = true)
        open.screens.size shouldBe 4
        open.screens.map { it.label } shouldBe listOf("1", "2", "3", "4")
        open.screens.map { it.text } shouldBe listOf("0", "1", "2", "3")
        open.screens.all { it.kind == SymbolPadKind.SCREEN } shouldBe true

        // 只有一屏的分类不弹：中文标点。
        SymbolPadSpec.detailPage(detailCategories, "zh", screensOpen = true).screens shouldBe emptyList()
    }

    test("DETAIL 几何：三行 + 分类栏高度和等于整块正文，底栏等分铺满") {
        val density = 3f
        val width = 1080f
        val body = 212f * density
        val g = SymbolPadGeometry(width, body, density)
        val page = SymbolPadSpec.detailPage(detailCategories, "zh")
        // 分类栏比符号行矮（0.8）：三行符号 + 一条栏正好是正文。
        near(g.contentHeight(page) + g.barHeight(page), body) shouldBe true
        near(g.barHeight(page) / g.pitch(page), SymbolPadGeometry.CATEGORY_BAR_RATIO) shouldBe true
        near(g.capHeight(page), g.pitch(page) - g.gapY) shouldBe true

        // 三行符号都从左边距铺到右边距，行内缝一致（行内键数随本页符号数变化）。
        (0 until SymbolPadGeometry.CONTENT_ROWS).forEach { index ->
            val boxes = g.row(page, index)
            (boxes.isNotEmpty()) shouldBe true
            near(boxes.first().left, g.edge) shouldBe true
            near(boxes.last().right, width - g.edge) shouldBe true
            boxes.zipWithNext().forEach { (left, right) -> near(right.left - left.right, g.gapX) shouldBe true }
        }
        // 第三行 9 键：123 与 ⌫ 各 1.2 格，其余符号等宽。
        val last = g.row(page, 2)
        near(last.first().width / last[1].width, SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true
        near(last.last().width / last[1].width, SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true

        // 底栏 12 格等分，从左边距铺到右边距、格间无缝。
        val cells = g.barCells(page.categoryBar.size)
        cells.size shouldBe 12
        near(cells.first().left, g.edge) shouldBe true
        near(cells.last().right, width - g.edge) shouldBe true
        cells.all { near(it.width, cells.first().width) } shouldBe true
        near(cells.first().top, g.contentHeight(page)) shouldBe true
        near(cells.first().bottom, body) shouldBe true
    }

    test("二级胶囊几何：锚在选中分类上方、整条夹在边距内且互不重叠") {
        val density = 3f
        val width = 1080f
        val body = 212f * density
        val g = SymbolPadGeometry(width, body, density)
        val page = SymbolPadSpec.detailPage(detailCategories, "numbers", screenIndex = 0, screensOpen = true)
        val chips = g.screenChips(page)
        chips.size shouldBe 4
        chips.forEach { chip ->
            (chip.left >= g.edge) shouldBe true
            (chip.right <= width - g.edge) shouldBe true
            near(chip.bottom, g.contentHeight(page) - g.gapY * .25f) shouldBe true
            (chip.width > 0f && chip.height > 0f) shouldBe true
        }
        chips.zipWithNext().forEach { (left, right) ->
            near(right.left - left.right, SymbolPadGeometry.CHIP_GAP_DP * density) shouldBe true
        }

        // 屏数多时不会顶出键盘：11 屏的拼音分类。
        val pinyin = SymbolPadSpec.detailPage(detailCategories, "pinyin", screensOpen = true)
        val many = g.screenChips(pinyin)
        many.size shouldBe 11
        (many.first().left >= g.edge) shouldBe true
        (many.last().right <= width - g.edge) shouldBe true
        many.zipWithNext().forEach { (left, right) -> (right.left >= left.right) shouldBe true }
    }

    test("命中：符号键、底栏格、二级胶囊与空隙/页外") {
        val density = 3f
        val body = 212f * density
        val g = SymbolPadGeometry(1080f, body, density)
        val page = SymbolPadSpec.detailPage(detailCategories, "zh")

        val first = g.row(page, 0).first()
        g.hit(page, first.centerX, first.centerY) shouldBe SymbolPadHit(SymbolPadZone.CONTENT, 0, 0)

        // 行内键缝不参与命中。
        val row0 = g.row(page, 0)
        val gapX = (row0[0].right + row0[1].left) / 2f
        g.hit(page, gapX, row0[0].centerY) shouldBe null

        // 空态（最近使用没有历史）没有符号键，第三行只剩 123 与 ⌫。
        val empty = SymbolPadSpec.detailPage(detailCategories, SymbolCategoryCatalog.RECENT_ID)
        g.hit(empty, 500f, g.pitch(empty) / 2f) shouldBe null

        val bar = g.barCells(page.categoryBar.size)
        g.hit(page, bar[3].centerX, bar[3].centerY) shouldBe SymbolPadHit(SymbolPadZone.BAR, 3)

        // 胶囊浮在分类栏上方，优先于内容键。
        val open = SymbolPadSpec.detailPage(detailCategories, "numbers", screensOpen = true)
        val chip = g.screenChips(open)[1]
        g.hit(open, chip.centerX, chip.centerY) shouldBe SymbolPadHit(SymbolPadZone.SUBMENU, 1)

        // 胶囊条的底色与缝自己吃掉触摸，不穿透到下面的符号键。
        val pill = g.screenChipPill(open) ?: error("展开时应有胶囊条外框")
        val chipGap = chip.right + SymbolPadGeometry.CHIP_GAP_DP * density / 2f
        g.hit(open, chipGap, chip.centerY) shouldBe SymbolPadHit(SymbolPadZone.SUBMENU, -1)

        g.hit(page, -1f, 0f) shouldBe null
        g.hit(page, 0f, body - 1f) shouldBe null
    }

    test("几何：主题侧边距补偿后可见左右边距与字母页一致") {
        val density = 3f
        val body = 212f * density
        // 键盘内容视图被主题 padding（3 dp）内缩 9 px：视图 1062 px 从屏幕 x=9 起。
        val inset = 9f
        val g = SymbolPadGeometry(1080f - inset * 2, body, density, inset)
        val boxes = g.row(SymbolPadSpec.HOME, 0)
        // 可见键帽左边 = 26 键边距（6.5 dp = 19.5 px），不再被 padding 顶到 28 px。
        near(boxes.first().left + inset, ReferenceQwertyGeometry.EDGE * density) shouldBe true
        near(boxes.first().left, 10.5f) shouldBe true
        // 内缩补偿后键宽与「键盘占满屏幕」的 26 键口径一致（不是被内缩后的窄版）。
        val full = SymbolPadGeometry(1080f, body, density)
        near(boxes.first().width, full.row(SymbolPadSpec.HOME, 0).first().width) shouldBe true
        near(full.edge - g.edge, inset) shouldBe true
    }
})
