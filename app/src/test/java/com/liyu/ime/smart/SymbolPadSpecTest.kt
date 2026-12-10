// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.math.abs

/**
 * 符号页：HOME 混合页、DETAIL 详细符号页、分类数据、底栏布局与命中。
 *
 * 分类内容与屏直接读 `app/src/main/assets/symbol` 下的真实数据；底栏的 94 px 格距、可滚、
 * 就地展开的胶囊与两档字号都按微信 4.0.1 的实测规格断言。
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

    /** 底栏顺序：最近使用（空历史）+ 13 个静态分类。 */
    val detailCategories = listOf(
        SymbolCategoryCatalog.recentCategory(emptyList()),
    ) + categories

    test("HOME 四行：数字行、符号行、标点功能行、←/😊/12/34/空格/换行") {
        val home = SymbolPadSpec.HOME
        home.rows.size shouldBe 4
        home.isHome shouldBe true
        home[0].keys.map { it.text } shouldBe "1234567890".map { it.toString() }
        home[1].keys.map { it.text } shouldBe listOf("-", "/", ":", "~", "(", ")", "…", "@", "“", "”")
        home[2].keys.map { it.label } shouldBe listOf("符号", "。", "，", "、", "？", "！", ".", "⌫")
        home[2].keys.first().kind shouldBe SymbolPadKind.DETAIL
        home[3].keys.map { it.kind } shouldBe listOf(
            SymbolPadKind.LETTERS,
            SymbolPadKind.EMOJI,
            SymbolPadKind.NUMBERS,
            SymbolPadKind.SPACE,
            SymbolPadKind.ENTER,
        )
        home[3].keys.map { it.label } shouldBe listOf("←", "😊", "12/34", "空格", "↵")
        home.rows.forEach { row -> row.weights.size shouldBe row.size }
        SymbolPadSpec.homeCommitMarks.containsAll(listOf("。", "，", "、", "？", "！", ".", "-", "/", "1")) shouldBe true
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
            near(boxes.first().left, g.edge) shouldBe true
            near(boxes.last().right, width - g.edge) shouldBe true
            boxes.zipWithNext().forEach { (left, right) -> near(right.left - left.right, g.gapX) shouldBe true }
        }
        val marks = g.row(home, 2)
        near(marks[0].width / marks[1].width, SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true
        near(marks.last().width / marks[1].width, SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true
        val bottom = g.row(home, 3)
        (bottom[3].width > bottom[0].width * 2f) shouldBe true
    }

    test("分类数据：14 个分类顺序与微信一致，屏数按调研表") {
        SymbolCategoryCatalog.categoryIds shouldBe listOf(
            SymbolCategoryCatalog.RECENT_ID,
            "zh", "en", "brackets", "currency", "math", "sequence", "pinyin",
            "kana", "greek", "latin", "phonetic", "radical", "special",
        )
        categories.map { it.id } shouldBe SymbolCategoryCatalog.categoryIds.drop(1)
        // 屏数：中/英/括号/货币/数学/拼音各 1，序号 3、假名 6、希腊 2、拉丁 3、注音 2、部首 3、特殊 5。
        mapOf(
            "zh" to 1, "en" to 1, "brackets" to 1, "currency" to 1, "math" to 1,
            "sequence" to 3, "pinyin" to 1, "kana" to 6, "greek" to 2,
            "latin" to 3, "phonetic" to 2, "radical" to 3, "special" to 5,
        ).forEach { (id, screens) -> category(id).screens.size shouldBe screens }
        // 13 个静态分类合计 30 屏；最近使用（时钟页）按历史动态 0–2 屏，不在其中。
        categories.sumOf { it.screens.size } shouldBe 30
        // 每屏都有符号，屏位图标数 == 屏数。
        categories.forEach { category ->
            category.screens.forEach { screen ->
                (screen.symbols.size in 2..SymbolCategoryCatalog.SCREEN_CAPACITY) shouldBe true
                (screen.label.isEmpty()) shouldBe false
            }
            SymbolCategoryCatalog.screenIcons(category.id).size shouldBe category.screens.size
        }
    }

    test("底栏字形：14 个分类逐个照微信，2×2 小图标用换行分两行") {
        val bar = SymbolPadSpec.detailPage(detailCategories, "zh").categoryBar
        bar.size shouldBe 15
        bar[0].kind shouldBe SymbolPadKind.LETTERS
        bar[0].label shouldBe "←"
        bar[1].kind shouldBe SymbolPadKind.RECENT
        bar[1].text shouldBe SymbolCategoryCatalog.RECENT_ID
        bar.drop(2).map { it.text } shouldBe categories.map { it.id }
        // 未选中时用分类自己的字形：括号 / 货币 / 数学 / 序号 / 特殊都是 2×2。
        bar[2].label shouldBe "中"
        bar[3].label shouldBe "英"
        bar[4].label shouldBe "{ }\n《 》"
        bar[5].label shouldBe "$ ¥\n£ €"
        // 第一行第二枚是等号，不是减号。
        bar[6].label shouldBe "+ =\n× ÷"
        bar[7].label shouldBe "一 二\n三 四"
        bar[8].label shouldBe "ǎ"
        bar[9].label shouldBe "あ"
        bar[10].label shouldBe "Ω"
        bar[11].label shouldBe "Á"
        bar[12].label shouldBe "ㄉ"
        bar[13].label shouldBe "亻"
        bar[14].label shouldBe "△ ○\n□ ♡"
    }

    test("多屏分类的底栏格显示当前屏字形") {
        val sequencePage1 = SymbolPadSpec.detailPage(detailCategories, "sequence", screenIndex = 0)
        sequencePage1.categoryBar[7].label shouldBe "一 二\n三 四"
        sequencePage1.categoryBar[8].label shouldBe "ǎ"
        val sequencePage2 = SymbolPadSpec.detailPage(detailCategories, "sequence", screenIndex = 1)
        sequencePage2.categoryBar[7].label shouldBe "① ②\n③ ④"
        val sequencePage3 = SymbolPadSpec.detailPage(detailCategories, "sequence", screenIndex = 2)
        sequencePage3.categoryBar[7].label shouldBe "1 2\n3 4"

        val greek1 = SymbolPadSpec.detailPage(detailCategories, "greek")
        greek1.categoryBar[10].label shouldBe "Ω"
        val greek2 = SymbolPadSpec.detailPage(detailCategories, "greek", screenIndex = 1)
        greek2.categoryBar[10].label shouldBe "β"
        // 未选中的多屏分类不受别的分类页码影响。
        greek2.categoryBar[7].label shouldBe "一 二\n三 四"
    }

    test("屏位胶囊：子项用每屏字形，数量 == 屏数，收藏时为空") {
        val closed = SymbolPadSpec.detailPage(detailCategories, "sequence")
        closed.screens shouldBe emptyList()
        closed.screenCount shouldBe 3

        val open = SymbolPadSpec.detailPage(detailCategories, "sequence", screensOpen = true)
        open.screens.size shouldBe 3
        open.screens.map { it.label } shouldBe listOf("一 二\n三 四", "① ②\n③ ④", "1 2\n3 4")
        open.screens.map { it.text } shouldBe listOf("0", "1", "2")
        open.screens.all { it.kind == SymbolPadKind.SCREEN } shouldBe true

        // 每个分类的胶囊子项数都等于屏数。
        categories.forEach { category ->
            val page = SymbolPadSpec.detailPage(detailCategories, category.id, screensOpen = true)
            page.screens.size shouldBe if (category.screens.size > 1) category.screens.size else 0
        }
        // 单屏分类永不展开。
        SymbolPadSpec.detailPage(detailCategories, "zh", screensOpen = true).screens shouldBe emptyList()
    }

    test("内容三行：每行按本行键数等分铺满，26/27 走 10+10+6/7") {
        val zh = SymbolPadSpec.detailPage(detailCategories, "zh")
        val zhSymbols = category("zh").screens[0].symbols
        zhSymbols.size shouldBe 26
        (zh[0].size to zh[1].size) shouldBe (10 to 10)
        zh[2].size shouldBe 8
        zh[0].keys.map { it.text } shouldBe zhSymbols.take(10)
        zh[1].keys.map { it.text } shouldBe zhSymbols.subList(10, 20)
        zh[2].keys.first().kind shouldBe SymbolPadKind.NUMBERS
        zh[2].keys.first().label shouldBe "123"
        zh[2].keys.last().kind shouldBe SymbolPadKind.DELETE
        near(zh[2].weights.first(), SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true
        near(zh[2].weights.last(), SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true

        // 27 行的序号第三屏：10 / 10 / 7，第三行 123 + 7 + ⌫ = 9 键。
        val seq3 = SymbolPadSpec.detailPage(detailCategories, "sequence", screenIndex = 2)
        seq3[2].size shouldBe 9
        (seq3[0].size to seq3[1].size) shouldBe (10 to 10)
    }

    test("行分配：26→10/10/6、27→10/10/7、23→8/8/7、7→3/2/2，永不整行空白") {
        SymbolPadSpec.rowCounts(26) shouldBe listOf(10, 10, 6)
        SymbolPadSpec.rowCounts(27) shouldBe listOf(10, 10, 7)
        SymbolPadSpec.rowCounts(23) shouldBe listOf(8, 8, 7)
        SymbolPadSpec.rowCounts(7) shouldBe listOf(3, 2, 2)
        SymbolPadSpec.rowCounts(2) shouldBe listOf(1, 1, 0)
        SymbolPadSpec.rowCounts(0) shouldBe listOf(0, 0, 0)
        (0..27).forEach { count ->
            val rows = SymbolPadSpec.rowCounts(count)
            rows.sum() shouldBe count
            rows.all { it in 0..SymbolPadSpec.SYMBOL_ROW_SIZE } shouldBe true
            if (count >= 3) rows.count { it > 0 } shouldBe 3
            if (count >= 6) rows.all { it >= 2 } shouldBe true
        }
    }

    test("最近使用为空：不展开、显示空态；有历史时按最近顺序") {
        val empty = SymbolPadSpec.detailPage(detailCategories, SymbolCategoryCatalog.RECENT_ID, screensOpen = true)
        empty.screenCount shouldBe 0
        empty.screens shouldBe emptyList()
        empty.emptyHint shouldBe "暂无最近使用"
        empty[0].keys shouldBe emptyList()
        empty[2].size shouldBe 2

        val recent = SymbolCategoryCatalog.recentCategory(listOf("，", "。", "？"))
        recent.screens.size shouldBe 1
        recent.screens[0].label shouldBe "最"
        recent.screens[0].symbols shouldBe listOf("，", "。", "？")
        val page = SymbolPadSpec.detailPage(listOf(recent) + categories, SymbolCategoryCatalog.RECENT_ID)
        page[0].keys.map { it.text } shouldBe listOf("，")
        page[1].keys.map { it.text } shouldBe listOf("。")
        page[2].keys.map { it.text } shouldBe listOf("", "？", "")
        page.emptyHint shouldBe ""
    }

    test("底栏几何：94 px 固定格距、可横向滚动、右端允许裁切") {
        val density = 3f
        val body = 212f * density
        val g = SymbolPadGeometry(1080f, body, density)
        val page = SymbolPadSpec.detailPage(detailCategories, "zh")
        near(g.barCellWidth(), 94f) shouldBe true
        val layout = g.barLayout(page)
        layout.items.size shouldBe 15
        layout.pill shouldBe null
        near(layout.contentWidth, 15f * 94f) shouldBe true
        // 不是等分铺满：总宽超出屏宽，右端被裁。
        (layout.contentWidth > 1080f) shouldBe true
        (layout.items.last().box.right > 1080f) shouldBe true
        // 滚动上限 = 内容宽 - 可视宽。
        near(g.barMaxScroll(page), 15f * 94f - (1080f - g.edge * 2)) shouldBe true
        (g.barMaxScroll(page) > 0f) shouldBe true
        // 底栏在内容区下沿之下，图标垂直居中。
        val bar = layout.items.first().box
        near(bar.top, g.contentHeight(page)) shouldBe true
        near(bar.bottom, body) shouldBe true
        layout.items.zipWithNext().forEach { (left, right) ->
            near(right.box.left - left.box.left, 94f) shouldBe true
        }
        // 滚动后的布局整体左移。
        val scrolled = g.barLayout(page, 100f)
        near(scrolled.items.first().box.left, g.edge - 100f) shouldBe true
    }

    test("屏位胶囊就地展开：占据分类格、右侧整体右推，是同一行的一条胶囊") {
        val density = 3f
        val body = 212f * density
        val g = SymbolPadGeometry(1080f, body, density)
        val collapsed = SymbolPadSpec.detailPage(detailCategories, "sequence")
        val closed = g.barLayout(collapsed)
        val expanded = SymbolPadSpec.detailPage(detailCategories, "sequence", screensOpen = true)
        val open = g.barLayout(expanded)

        // 序号是第 8 格（下标 7）：胶囊占掉这一格，右侧分类右推。
        val pinyinClosed = closed.items.first { it.key.text == "pinyin" }.box.left
        val pinyinOpen = open.items.first { it.key.text == "pinyin" }.box.left
        (pinyinOpen > pinyinClosed) shouldBe true
        // 三屏：胶囊宽 = 3 格 + 左右内缩；被替代的格子只占 1 格。
        val pill = open.pill ?: error("展开时应有胶囊")
        val pillPad = SymbolPadGeometry.PILL_PADDING_DP * density
        near(pill.width, 3f * 94f + 2f * pillPad) shouldBe true
        // 胶囊与分类栏同一行：完全落在底栏带内。
        (pill.top >= g.contentHeight(collapsed)) shouldBe true
        (pill.bottom <= body) shouldBe true
        // 子项各占一格，顺序 == 屏序。
        val subItems = open.items.filter { it.screenIndex >= 0 }
        subItems.size shouldBe 3
        subItems.map { it.key.label } shouldBe listOf("一 二\n三 四", "① ②\n③ ④", "1 2\n3 4")
        subItems.zipWithNext().forEach { (left, right) ->
            near(right.box.left - left.box.left, 94f) shouldBe true
        }
        // 右侧第一格的起点 = 胶囊右沿。
        near(open.items.first { it.key.text == "pinyin" }.box.left, pill.right) shouldBe true
        // 展开后内容更宽，滚动上限变大。
        (g.barMaxScroll(expanded) > g.barMaxScroll(collapsed)) shouldBe true
    }

    test("命中：内容键、底栏格（可滚动）、胶囊子项与内缩区") {
        val density = 3f
        val body = 212f * density
        val g = SymbolPadGeometry(1080f, body, density)
        val page = SymbolPadSpec.detailPage(detailCategories, "zh")

        val first = g.row(page, 0).first()
        g.hit(page, first.centerX, first.centerY) shouldBe SymbolPadHit(SymbolPadZone.CONTENT, 0, 0)
        val row0 = g.row(page, 0)
        g.hit(page, (row0[0].right + row0[1].left) / 2f, row0[0].centerY) shouldBe null

        // 分类格：第 3 格中心（滚动 0）。
        val layout = g.barLayout(page)
        val bar3 = layout.items[3].box
        g.hit(page, bar3.centerX, bar3.centerY) shouldBe SymbolPadHit(SymbolPadZone.BAR, 3)
        // 滚动 200 px 后，同一屏幕位置落到更靠后的格子。
        val scrolled = g.barLayout(page, 200f)
        val bar3Scroll = scrolled.items[3].box
        g.hit(page, bar3Scroll.centerX, bar3Scroll.centerY, 200f) shouldBe
            SymbolPadHit(SymbolPadZone.BAR, 3)

        // 胶囊子项与内缩区。
        val open = SymbolPadSpec.detailPage(detailCategories, "sequence", screensOpen = true)
        val openLayout = g.barLayout(open)
        val sub = openLayout.items.first { it.screenIndex == 1 }.box
        g.hit(open, sub.centerX, sub.centerY) shouldBe SymbolPadHit(SymbolPadZone.SUBMENU, 1)
        val pill = openLayout.pill ?: error("展开时应有胶囊")
        g.hit(open, pill.left + 2f, pill.centerY) shouldBe SymbolPadHit(SymbolPadZone.SUBMENU, -1)

        g.hit(page, -1f, 0f) shouldBe null
        g.hit(page, 0f, body - 1f) shouldBe null
    }

    test("两档字号：内容 13 sp、底栏单行 14 sp、两行图标 6.5 sp，同一档只有一个字号") {
        val d = 3f // 微信实测那台屏的密度：1 dp = 3 px。

        // HOME 自己那几档不参与 DETAIL，保持原值。
        SymbolPadView.SYMBOL_SP shouldBe 19f
        SymbolPadView.LABEL_SP shouldBe 20f
        SymbolPadView.FUNCTION_SP shouldBe 15f

        // 内容档（DETAIL 唯一一档）：13 sp × 3 = 39 px 字身，`【` 这类全高标点墨迹约
        // 37–38 px，落在 36–38 px 一档；没有任何描边/加粗参数。
        near(SymbolPadView.DETAIL_SYMBOL_SP, 13f) shouldBe true
        near(SymbolPadView.DETAIL_SYMBOL_SP * d, 39f) shouldBe true

        // 底栏第一档（单行字形）：14 sp × 3 = 42 px，`中`/`英` 墨迹约 39–40 px。
        near(SymbolPadView.BAR_ICON_SP, 14f) shouldBe true
        near(SymbolPadView.BAR_ICON_SP * d, 42f) shouldBe true

        // 底栏第二档（两行小图标）共用一个字号：6.5 sp × 3 = 19.5 px，行距 22 px。
        near(SymbolPadView.BAR_STACK_SP, 6.5f) shouldBe true
        near(SymbolPadView.BAR_STACK_SP * d, 19.5f) shouldBe true
        near(SymbolPadView.STACK_LINE_PITCH_DP * d, 22f) shouldBe true

        // 两档必须分开：底栏单行 > 内容 > 两行小图标。
        (SymbolPadView.BAR_ICON_SP > SymbolPadView.DETAIL_SYMBOL_SP) shouldBe true
        (SymbolPadView.DETAIL_SYMBOL_SP > SymbolPadView.BAR_STACK_SP) shouldBe true

        // 线稿尺寸与几何不随字号改：时钟 44 px、返回箭头 36 px、格距 94 px、选中圆 76–80 px。
        near(SymbolPadView.CLOCK_DP * d, 44f) shouldBe true
        near(SymbolPadView.BAR_BACK_DP * d, 36f) shouldBe true
        near(SymbolPadSpec.BAR_CELL_DP * d, 94f) shouldBe true
        (SymbolPadView.PLATE_DP * d >= 76f) shouldBe true
        (SymbolPadView.PLATE_DP * d <= 80f) shouldBe true
    }

    test("无描边：字形只走 FILL，不按墨迹反解字号，也没有描边常量") {
        val source = listOf(
            File("src/main/java/com/liyu/ime/smart/SymbolPadView.kt"),
            File("../app/src/main/java/com/liyu/ime/smart/SymbolPadView.kt"),
            File("app/src/main/java/com/liyu/ime/smart/SymbolPadView.kt"),
        ).firstOrNull { it.isFile }
            ?: error("找不到 SymbolPadView.kt（工作目录 ${File(".").absolutePath}）")
        val text = source.readText()

        // 上一版的两个病根：统一描边加粗、按墨迹高反解字号。
        (text.contains("FILL_AND_STROKE")) shouldBe false
        (text.contains("getTextBounds")) shouldBe false
        (text.contains("DETAIL_STROKE")) shouldBe false
        (text.contains("isFakeBoldText")) shouldBe false
        (text.contains("Typeface.DEFAULT_BOLD")) shouldBe false

        // 内容字形与分类字形各只有一个档位字号，函数体里不测量、不回缩，只用 FILL。
        val glyph = text.substringAfter("private fun drawGlyph(").substringBefore("private fun drawClock(")
        (glyph.contains("measureText")) shouldBe false
        (glyph.contains("Style.FILL")) shouldBe true
        (glyph.contains("BAR_ICON_SP")) shouldBe true
        (glyph.contains("BAR_STACK_SP")) shouldBe true
        val detail = detailBody(text)
        (detail.contains("measureText")) shouldBe false
        (detail.contains("Style.FILL")) shouldBe true
        (detail.contains("paint.textSize = sizeSp * scaledDensity")) shouldBe true

        (text.contains("const val DETAIL_SYMBOL_SP")) shouldBe true
        (text.contains("const val BAR_ICON_SP")) shouldBe true
        (text.contains("const val BAR_STACK_SP")) shouldBe true
    }

    test("底栏字色：主题墨色混进主题底色得到微信那一档浅灰，深色主题同比例") {
        val ink = 0xFF1E1E1E.toInt()
        val backdrop = 0xFFD1D3D9.toInt()
        val bar = SymbolPadSpec.barInk(ink, backdrop)
        // 微信底栏实测 ≈ #606166，±6 以内；且明显比内容墨色浅、比底色深。
        (abs(((bar shr 16) and 0xFF) - 0x60) <= 6) shouldBe true
        (abs(((bar shr 8) and 0xFF) - 0x61) <= 6) shouldBe true
        (abs((bar and 0xFF) - 0x66) <= 6) shouldBe true
        ((bar and 0xFF) > (ink and 0xFF)) shouldBe true
        ((bar and 0xFF) < (backdrop and 0xFF)) shouldBe true

        // 不写死 #606166：深色主题按同一比例混出来是「比墨色暗、比底色亮」的深灰。
        val darkInk = 0xFFE8E8EA.toInt()
        val darkBack = 0xFF1B1C1F.toInt()
        val darkBar = SymbolPadSpec.barInk(darkInk, darkBack)
        ((darkBar and 0xFF) < (darkInk and 0xFF)) shouldBe true
        ((darkBar and 0xFF) > (darkBack and 0xFF)) shouldBe true
        // 纯函数：同输入同输出。
        (SymbolPadSpec.barInk(ink, backdrop) == bar) shouldBe true
    }

    test("几何：主题侧边距补偿后可见左右边距与字母页一致") {
        val density = 3f
        val body = 212f * density
        val inset = 9f
        val g = SymbolPadGeometry(1080f - inset * 2, body, density, inset)
        val boxes = g.row(SymbolPadSpec.HOME, 0)
        near(boxes.first().left + inset, ReferenceQwertyGeometry.EDGE * density) shouldBe true
        near(boxes.first().left, 10.5f) shouldBe true
        val full = SymbolPadGeometry(1080f, body, density)
        near(boxes.first().width, full.row(SymbolPadSpec.HOME, 0).first().width) shouldBe true
        near(full.edge - g.edge, inset) shouldBe true
    }

    test("分类过滤不再做差集：中页 26 字含 ASCII 连字符、货币页 26 字照数据") {
        // 微信 4.0.1 的详细面板就是原样展示数据文件，早期「互斥过滤」已取消。
        category("zh").screens.flatMap { it.symbols } shouldContain "-"
        category("currency").screens.flatMap { it.symbols } shouldContain "{"
        category("math").screens.flatMap { it.symbols } shouldContain "+"
        category("en").screens.flatMap { it.symbols } shouldContain "&"
    }
})

/** 取出 `drawDetailLabel` 的函数体：源文件里紧接其后的函数是 `drawCategoryBar`。 */
private fun detailBody(source: String): String =
    source.substringAfter("private fun drawDetailLabel(").substringBefore("private fun drawCategoryBar(")
