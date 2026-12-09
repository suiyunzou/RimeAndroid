// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.math.abs

/**
 * 符号整键盘页：首页键位、分类页、几何与命中。
 *
 * 布局是用户重点（「注意宽度」「不允许左窄右宽」），所以几何部分逐行验算「每行都从左边距
 * 铺到右边距、同一行等宽键真的等宽」；运行时 [SymbolPadView] 只负责把这份数据画出来。
 */
class SymbolPadSpecTest : FunSpec({
    fun near(actual: Float, expected: Float) = abs(actual - expected) < 0.01f

    fun group(id: String, label: String, symbols: List<String>) = ReferenceSymbolCatalog.Group(
        id = id,
        label = label,
        pages = listOf(ReferenceSymbolCatalog.Page(id, label, symbols)),
    )

    val catalog = listOf(
        group("punctuation", "标点", (1..40).map { "p$it" }),
        group("numbers", "数字", (0..9).map { "n$it" }),
        group("math", "数学", listOf("+", "-", "*", "/", "=")),
        group("arrows", "箭头", (1..25).map { "a$it" }),
        group("shapes", "图形", (1..25).map { "s$it" }),
        group("latin", "拉丁", (1..25).map { "l$it" }),
        group("fonts", "字体", (1..25).map { "f$it" }),
        group("signs", "标志娱乐", (1..25).map { "g$it" }),
    )

    test("首页四行：数字行、符号行、标点功能行、←/😊/12/34/空格/换行") {
        val home = SymbolPadSpec.HOME
        home.rows.size shouldBe 4
        home.isHome shouldBe true
        home[0].keys.map { it.text } shouldBe "1234567890".map { it.toString() }
        home[0].keys.all { it.kind == SymbolPadKind.COMMIT } shouldBe true
        home[1].keys.map { it.text } shouldBe listOf("-", "/", ":", "~", "(", ")", "…", "@", "“", "”")
        home[2].keys.map { it.label } shouldBe listOf("符号", "。", "，", "、", "？", "！", ".", "⌫")
        home[2].keys.map { it.kind } shouldBe listOf(
            SymbolPadKind.SYMBOL_CATEGORY,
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

    test("几何：每行都从左边距铺到右边距，等宽键真的等宽") {
        val density = 3f
        val width = 1080f
        val body = 212f * density
        val g = SymbolPadGeometry(width, body, density)
        val home = SymbolPadSpec.HOME
        // 四行正好是整页正文，行高与 26 键同一套（正文 / 4，键帽减一条行缝）。
        near(g.rowPitch * SymbolPadGeometry.ROWS, body) shouldBe true
        near(g.capHeight, g.rowPitch - g.gapY) shouldBe true
        near(g.edge, ReferenceQwertyGeometry.EDGE * density) shouldBe true
        // 十键行的标准键宽：与 26 键字母键同宽（1080 px 屏上 93.3 px）。
        val standardUnit = (width - g.edge * 2 - g.gapX * 9) / 10
        (0 until SymbolPadGeometry.ROWS).forEach { index ->
            val boxes = g.row(home, index)
            boxes.size shouldBe home[index].size
            // 左边距、右边距都与 26 键相同，行内没有多余留白。
            near(boxes.first().left, g.edge) shouldBe true
            near(boxes.last().right, width - g.edge) shouldBe true
            // 行内每一道缝都是同一个 gapX：任何一个键之前都不会攒出一段宽窄不同的空档。
            boxes.zipWithNext().forEach { (left, right) ->
                near(right.left - left.right, g.gapX) shouldBe true
            }
            boxes.forEach { box ->
                near(box.height, g.capHeight) shouldBe true
                near(box.top, index * g.rowPitch + g.gapY / 2f) shouldBe true
            }
        }
        // 数字行 / 符号行十键等宽：不再出现「左窄右宽」。
        val digits = g.row(home, 0)
        near(digits.first().width, standardUnit) shouldBe true
        digits.all { near(it.width, digits.first().width) } shouldBe true
        digits.zipWithNext().forEach { (left, right) -> near(right.left - left.right, g.gapX) shouldBe true }
        val symbols = g.row(home, 1)
        symbols.all { near(it.width, symbols.first().width) } shouldBe true
        // 底行按自己的权重铺满：空格吃掉剩余宽度，比回字母页那格宽得多，整行不溢出。
        val bottom = g.row(home, 3)
        near(bottom.first().left, g.edge) shouldBe true
        near(bottom.last().right, width - g.edge) shouldBe true
        (bottom[3].width > bottom[0].width * 2f) shouldBe true
    }

    test("标点行八键铺满：符号与 ⌫ 各 1.2 格，⌫ 贴右，行内不留空档") {
        val density = 3f
        val width = 1080f
        val g = SymbolPadGeometry(width, 212f * density, density)
        val home = SymbolPadSpec.HOME
        val marks = g.row(home, 2)
        marks.size shouldBe 8
        // 首尾贴边，相邻缝都是同一个 gapX：⌫ 之前不再有那一段约 156 px 的空洞。
        near(marks.first().left, g.edge) shouldBe true
        near(marks.last().right, width - g.edge) shouldBe true
        marks.zipWithNext().forEach { (left, right) -> near(right.left - left.right, g.gapX) shouldBe true }
        // 参考图实测比例 135:113:135 → 「符号」与 ⌫ 各 1.2 格，六个标点等宽。
        near(marks[0].width / marks[1].width, SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true
        near(marks.last().width / marks[1].width, SymbolPadSpec.FUNCTION_KEY_WEIGHT) shouldBe true
        marks.subList(1, 7).all { near(it.width, marks[1].width) } shouldBe true
        // 标点比十键标准宽：这一行只有八个键，键帽因此被拉宽（参考图 113 px vs 数字 94 px）。
        val digits = g.row(home, 0)
        (marks[1].width > digits.first().width * 1.1f) shouldBe true
        // 宽度差最大也只有 1.2 倍，不会出现「一个键顶两个」的宽窄不均。
        (marks.maxOf { it.width } / marks.minOf { it.width } < 1.21f) shouldBe true
    }

    test("几何：命中按行/列返回，空隙与页外落空") {
        val density = 3f
        val g = SymbolPadGeometry(1080f, 212f * density, density)
        val home = SymbolPadSpec.HOME
        val first = g.row(home, 0).first()
        g.hit(home, first.centerX, first.centerY) shouldBe SymbolPadHit(0, 0)
        val back = g.row(home, 3).first()
        g.hit(home, back.centerX, back.centerY) shouldBe SymbolPadHit(3, 0)
        g.hit(home, -1f, 0f) shouldBe null
        g.hit(home, 0f, 212f * density - 1f) shouldBe null
        // 行缝里不接触摸。
        g.hit(home, 500f, g.rowPitch - 1f) shouldBe null
    }

    test("分类页：‹ + 七个分类 + ⌫ 一行，两行符号，底行不变") {
        val categories = SymbolPadSpec.categories(catalog)
        categories.map { it.label } shouldBe listOf("标点", "数字", "数学", "箭头", "图形", "拉丁", "字体")
        // 「标志娱乐」不在参考图的七类里，不占分类键。
        categories.any { it.id == "signs" } shouldBe false
        // 分类名下的符号是全量（分屏看），不是只留第一屏。
        categories.first { it.id == "punctuation" }.symbols.size shouldBe 40
        categories.first { it.id == "math" }.symbols shouldBe listOf("+", "-", "*", "/", "=")
        SymbolPadSpec.categoryPageCount(catalog, "punctuation") shouldBe 2
        SymbolPadSpec.categoryPageCount(catalog, "math") shouldBe 1
        SymbolPadSpec.categoryPageCount(catalog, "nope") shouldBe 1

        val page = SymbolPadSpec.categoryPage(catalog, "math")
        page.rows.size shouldBe 4
        page.categoryId shouldBe "math"
        page.isHome shouldBe false
        page.pageIndex shouldBe 0
        page.pageCount shouldBe 1
        page[0].keys.first().kind shouldBe SymbolPadKind.HOME
        page[0].keys.last().kind shouldBe SymbolPadKind.DELETE
        page[0].keys.count { it.kind == SymbolPadKind.CATEGORY } shouldBe 7
        page[0].keys.filter { it.kind == SymbolPadKind.CATEGORY }.map { it.text } shouldBe
            SymbolPadSpec.CATEGORY_IDS
        page[1].keys.map { it.text } shouldBe listOf("+", "-", "*", "/", "=", "", "", "", "", "")
        page[2].keys.all { it.text.isEmpty() } shouldBe true
        // 空键补齐但权重仍是十格：整行不会被拉宽。
        page[1].weights.size shouldBe 10
        // 未知分类退回第一个家族，页面照常打得开。
        SymbolPadSpec.categoryPage(catalog, "nope").categoryId shouldBe "punctuation"
        // 目录为空时也不崩：分类页退回首页的内容。
        SymbolPadSpec.categories(emptyList()) shouldBe emptyList()
    }

    test("分类页分屏：左右滑动换一屏，序号夹在有效范围内") {
        val first = SymbolPadSpec.categoryPage(catalog, "punctuation", 0)
        val second = SymbolPadSpec.categoryPage(catalog, "punctuation", 1)
        first.pageIndex shouldBe 0
        second.pageIndex shouldBe 1
        first.pageCount shouldBe 2
        second.pageCount shouldBe 2
        first[1].keys.take(3).map { it.text } shouldBe listOf("p1", "p2", "p3")
        // 第二屏从第 21 个符号开始，只剩 20 个。
        second[1].keys.take(3).map { it.text } shouldBe listOf("p21", "p22", "p23")
        // 越界：负数与超出都夹到最近的有效屏。
        SymbolPadSpec.categoryPage(catalog, "punctuation", -3).pageIndex shouldBe 0
        SymbolPadSpec.categoryPage(catalog, "punctuation", 9).pageIndex shouldBe 1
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

    test("分类页符号不足十格时空键不参与命中") {
        val density = 3f
        val g = SymbolPadGeometry(1080f, 212f * density, density)
        val page = SymbolPadSpec.categoryPage(catalog, "math")
        // math 只有 5 个符号：第 6..10 格是空键。
        val boxes = g.row(page, 1)
        g.hit(page, boxes[4].centerX, boxes[4].centerY) shouldBe SymbolPadHit(1, 4)
        g.hit(page, boxes[5].centerX, boxes[5].centerY) shouldBe null
    }

    test("分类页首行按权重铺满：七个分类不挤压，⌫ 不被推到中间") {
        val density = 3f
        val g = SymbolPadGeometry(1080f, 212f * density, density)
        val page = SymbolPadSpec.categoryPage(catalog, "punctuation")
        val head = g.row(page, 0)
        head.size shouldBe 9
        // 9 个键铺满左右边距之间：首尾贴边，相邻缝都是同一个 gapX。
        near(head.first().left, g.edge) shouldBe true
        near(head.last().right, 1080f - g.edge) shouldBe true
        head.zipWithNext().forEach { (left, right) -> near(right.left - left.right, g.gapX) shouldBe true }
        // ‹ 与 ⌫ 仍是 1.2 格宽，七个分类等宽。
        near(head.first().width / head[1].width, 1.2f) shouldBe true
        head.subList(1, 8).all { near(it.width, head[1].width) } shouldBe true
        near(head.last().width / head[1].width, 1.2f) shouldBe true
    }
})
