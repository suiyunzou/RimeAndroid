/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe

/**
 * 横屏形态的纯几何与记忆逻辑：面板宽度、高度预算、分割换算与形态循环。
 */
class LandscapeShapeGeometryTest : FunSpec({

    fun letters(
        width: Int = 2400,
        rowHeight: Int = 159,
        rows: Int = 4,
        count: Int = 10,
    ): List<KeyBox> = buildList {
        for (row in 0 until rows) {
            for (column in 0 until count) {
                val w = width / count
                add(KeyBox(column * w, row * rowHeight, w, rowHeight))
            }
        }
    }

    test("横屏按键区 = 面板 − 顶栏 − 底部留白：224 dp 面板里正好 4 行 32 dp 键帽") {
        // 全宽：主题 keyboard_height_land 224 dp = 672 px，顶栏 52 dp = 156 px，
        // 导航留白 24 dp = 72 px → 按键区 444 px，正好 4×96 + 3×20。
        val panel = 224 * 3
        val bar = 52 * 3
        val bottom = 24 * 3
        val body = LandscapeShapeGeometry.bodyHeight(panel, bar, bottom)
        body shouldBe 444
        body shouldBe 4 * 32 * 3 + 3 * 20
        (bar + body + bottom) shouldBe panel

        // 悬浮：236 dp = 708 px，顶栏 69 dp = 207 px，面板内留白 16 dp = 48 px → 453 px，
        // 正好 4×96 + 3×23。
        val floatPanel = LandscapeShapeGeometry.FLOATING_PANEL_HEIGHT_DP * 3
        val floatBar = 69 * 3
        val floatBottom = LandscapeShapeGeometry.FLOATING_BOTTOM_INSET_DP * 3
        val floatBody = LandscapeShapeGeometry.bodyHeight(floatPanel, floatBar, floatBottom)
        floatPanel shouldBe 708
        floatBody shouldBe 4 * 32 * 3 + 3 * 23
        (floatBar + floatBody + floatBottom) shouldBe floatPanel
    }

    test("悬浮面板宽度取「屏宽 35%」与「宽度上限 278 dp」的较小值，并且居中") {
        // 横屏 2400×1080、两侧留白 90 px：35% 屏宽是 840，竖屏键盘 1080 + 180 = 1260，
        // 面板按较小的 840 取——键位按竖屏 10 列设计，比竖屏还宽只会把按键摊胖。
        // （真机调用点还会传 maxWidthPx = 278 dp = 834 px 封顶，见 InputView。）
        val screen = 2400
        val height = 1080
        val side = 90
        val panel = LandscapeShapeGeometry.floatingPanelWidth(screen, height, side)
        panel shouldBe screen * LandscapeShapeGeometry.FLOATING_WIDTH_PERCENT / 100
        val left = LandscapeShapeGeometry.floatingPanelLeft(screen, panel)
        left shouldBe (screen - panel) / 2
        // 左右留白对称，面板外区域能透出应用。
        (screen - panel - left) shouldBe left

        // 屏宽不够 35% 时仍按比例；屏比竖屏键盘还窄时最多整屏宽。
        LandscapeShapeGeometry.floatingPanelWidth(1000, 1600, 24) shouldBe
            1000 * LandscapeShapeGeometry.FLOATING_WIDTH_PERCENT / 100
        LandscapeShapeGeometry.floatingPanelWidth(320, 480, 0) shouldBe
            320 * LandscapeShapeGeometry.FLOATING_WIDTH_PERCENT / 100
        LandscapeShapeGeometry.floatingPanelWidth(0, 0, 0) shouldBeGreaterThan 0
    }

    test("悬浮面板等比缩放：宽度与高度同比例，比例夹在上下限内") {
        val base = 1008
        val baseHeight = 594
        LandscapeShapeGeometry.floatingScaledWidth(base, 1f, 2400) shouldBe base
        LandscapeShapeGeometry.floatingScaledWidth(base, 1.5f, 2400) shouldBe 1512
        LandscapeShapeGeometry.floatingScaledWidth(base, 0.75f, 2400) shouldBe 756
        // 越界比例夹回上下限，不会缩成一条线或撑出屏幕（1008 × 0.7 = 706，× 1.6 = 1613）。
        LandscapeShapeGeometry.floatingScaledWidth(base, 0.1f, 2400) shouldBe 706
        LandscapeShapeGeometry.floatingScaledWidth(base, 9f, 2400) shouldBe 1613
        LandscapeShapeGeometry.floatingScaledWidth(base, 9f, 1200) shouldBe 1200
        // 高度与宽度同比例：放大 1.2 倍两者都乘 1.2。
        LandscapeShapeGeometry.floatingScaledHeight(baseHeight, 1.2f) shouldBe 713
        LandscapeShapeGeometry.floatingScaledHeight(baseHeight, 1f) shouldBe baseHeight
    }

    /** 分栏基准：视觉中缝 145 dp × 3.0（435 px）− 键帽内边距 18 px = 面板缝 417 px。 */
    val splitBase = LandscapeShapeGeometry.SPLIT_GAP_DP * 3 - 18

    test("分栏中缝 145 dp：两块键帽之间 435 px，两半等宽且贴住两侧") {
        // 屏宽 2400、主题 keyboard_padding_land 25 dp（75 px）→ 键盘可用宽度 2250。
        val keyboardWidth = 2400 - 2 * 75
        val split = LandscapeShapeGeometry.splitGeometry(keyboardWidth, 100, splitBase)
        split.gap shouldBe 417
        // 键帽之间那条灰通道 = 面板缝 + 两侧键帽各自缩进的半个间距 = 435 px（≫ 旧的 176 px）。
        (split.gap + 18) shouldBe 435
        // 两块面板各取 (2250 − 417) / 2 = 916，中间剩 418（比缝宽 1 px，偶数化取整）；
        (split.panelWidth * 2 + split.gap) shouldBeGreaterThan keyboardWidth - 2
        (split.panelWidth * 2 + split.gap) shouldBeLessThan keyboardWidth + 1
        // 每半 5 列：键距 183 px、键帽 165 px。目标半键 155 px 与中缝 435 px 不能同时成立
        // （10×155 + 9×17 + 435 + 2×84 = 2289 < 2400），按「中缝优先」取中缝，键宽跟随铺满。
        val pitch = (keyboardWidth - split.gap) / 10
        pitch shouldBe 183
        (pitch - 18) shouldBe 165
    }

    test("分割比例 0–200% 单调加宽空隙，且两半永远留得下按键") {
        val screen = 2400
        var previous = -1
        listOf(0, 10, 50, 100, 150, 200).forEach { percent ->
            val split = LandscapeShapeGeometry.splitGeometry(screen, percent, splitBase)
            split.gap shouldBeGreaterThan previous
            previous = split.gap
            // 两半 + 缝正好铺满，最多 1px 取整误差；面板再窄也不会是 0。
            (split.gap + split.panelWidth * 2) shouldBeLessThan screen + 1
            (split.gap + split.panelWidth * 2) shouldBeGreaterThan screen - 2
            split.panelWidth shouldBeGreaterThan 0
            split.gap shouldBeLessThan screen
        }
        // 0 表示不分割；100% 就是基准面板缝本身。
        LandscapeShapeGeometry.splitGeometry(screen, 0, splitBase).gap shouldBe 0
        LandscapeShapeGeometry.splitGeometry(screen, 100, splitBase).gap shouldBe splitBase
        // 超范围的比例夹回 200%，缝也不会吃掉整块键盘。
        LandscapeShapeGeometry.splitGeometry(screen, 500, splitBase) shouldBe
            LandscapeShapeGeometry.splitGeometry(screen, LandscapeShapeGeometry.SPLIT_PERCENT_MAX, splitBase)
        LandscapeShapeGeometry.splitGeometry(screen, 200, splitBase).gap shouldBeLessThan
            screen * LandscapeShapeGeometry.SPLIT_GAP_MAX_PERCENT / 100 + 1
    }

    test("同一比例下键盘铺出的缝与窗口面板用的缝是同一个值") {
        // 与 Keyboard.kt 的分割布局同构：内容宽度 = 可用宽度 − 缝，权重 100 铺满，
        // 权重累计过半时插入缝。测的是「两处算出来的缝相等」这条单一事实来源。
        fun keyboardRow(width: Int, percent: Int, weights: List<Float> = List(10) { 10f }): List<KeyBox> {
            val gap = LandscapeShapeGeometry.splitGap(width, percent, splitBase)
            val oneWeight = (width - gap).toFloat() / 100f
            var x = 0
            var accumulated = 0f
            var inserted = false
            return buildList {
                weights.forEach { weight ->
                    val px = (weight * oneWeight).toInt()
                    accumulated += weight
                    if (percent > 0 && !inserted && accumulated > 50f) {
                        inserted = true
                        x += gap
                    }
                    add(KeyBox(x, 0, px, 100))
                    x += px
                }
            }
        }

        listOf(320, 1080, 2400, 2401).forEach { width ->
            listOf(0, 10, 40, 100, 160, 200).forEach { percent ->
                val row = keyboardRow(width, percent)
                // 键盘铺出来的缝（相邻键之间的空档）——窗口与缺口读的就是这个值。
                val keyboardGap = LandscapeShapeGeometry.splitGap(width, percent, splitBase)
                val layoutGap = row.zipWithNext { a, b -> b.x - (a.x + a.width) }.max()
                layoutGap shouldBe keyboardGap
                // 窗口侧的唯一来源：同一比例经同一函数必须算出同一个缝。
                LandscapeShapeGeometry.splitGeometry(width, percent, splitBase).gap shouldBe keyboardGap
                // 面板由这个缝反推：两块面板 + 缝正好铺满，中间不会多出空白。
                val panel = LandscapeShapeGeometry.splitPanelWidth(width, keyboardGap)
                (panel * 2 + keyboardGap) shouldBeLessThan width + 1
                (panel * 2 + keyboardGap) shouldBeGreaterThan width - 2
                // 内容 + 缝 = 整幅宽度：两侧都贴边，中间没有多余空白。
                row.maxOf { it.x + it.width } shouldBeLessThan width + 1
                row.maxOf { it.x + it.width } shouldBeGreaterThan width - 11
                // 每枚键至少 1px，且不出屏幕。
                row.forEach {
                    it.width shouldBeGreaterThan 0
                    it.x shouldBeGreaterThan -1
                    (it.x + it.width) shouldBeLessThan width + 1
                }
            }
        }
    }

    test("面板宽度按键盘可用宽度反推，不是按屏宽（横屏 30 dp 留白的回归）") {
        // 真机口径：屏宽 2400、密度 3、主题 keyboard_padding_land = 30 dp → 两侧各 90，
        // 键盘视图（按键区）只有 2220。窗口必须拿 2220 反推面板，拿 2400 会各多出 90。
        val screen = 2400
        val side = 90
        val keyboardWidth = screen - 2 * side
        val gap = LandscapeShapeGeometry.splitGap(keyboardWidth, 100, splitBase)
        val half = LandscapeShapeGeometry.splitPanelWidth(keyboardWidth, gap)
        val row = LandscapeShapeGeometry.splitRows(letters(width = keyboardWidth), keyboardWidth, half)

        // 键盘坐标系：两半各贴住自己那一侧，中间只剩一个缝。
        row.groupBy { it.y }.values.forEach { r ->
            r.minOf { it.hitLeft } shouldBe 0
            r.maxOf { it.hitRight } shouldBe keyboardWidth
        }
        // 面板坐标系（surface）里各加上一个留白，缺口的左右边界正好是两半的内边界。
        val gapStart = (screen - gap) / 2
        (side + half - gapStart) shouldBe 0
        (side + (keyboardWidth - half) - (screen - gapStart)) shouldBe 0
        // 旧算法（用屏宽当键盘宽度）在这里会多挤出一个留白：左半最后一列被缺口切掉、
        // 右半整体推出视图右边界，正是「中间一条透明带盖住按键」的样子。
        val byScreenWidth = LandscapeShapeGeometry.splitPanelWidth(screen, gap)
        (side + byScreenWidth - gapStart) shouldBe side
    }

    test("分割后按键全部保留，且没有任何按键跨过中间空隙") {
        val screen = 2400
        val split = LandscapeShapeGeometry.splitGeometry(screen, 100, splitBase)
        val boxes = letters(width = screen)
        val result = LandscapeShapeGeometry.splitRows(boxes, screen, split.panelWidth)

        result shouldHaveSize boxes.size
        val gapStart = split.panelWidth
        val gapEnd = screen - split.panelWidth
        // 奇数宽度下两块面板各 991，中间实际剩 418（缝宽 417，+1 为取整）。
        (gapEnd - gapStart) shouldBeGreaterThan split.gap - 1
        (gapEnd - gapStart) shouldBeLessThan split.gap + 2
        result.forEach { box ->
            val hitLeft = box.hitLeft
            val hitRight = box.hitRight
            // 命中区域整体落在左半或右半，中间空隙里没有按键。
            val insideLeft = hitLeft >= 0 && hitRight <= gapStart
            val insideRight = hitLeft >= gapEnd && hitRight <= screen
            (insideLeft || insideRight) shouldBe true
        }
        // 每行左右两半都贴边：最左键从左边缘开始，最右键到屏幕右边缘结束。
        result.groupBy { it.y }.values.forEach { row ->
            row.minOf { it.hitLeft } shouldBe 0
            row.maxOf { it.hitRight } shouldBe screen
        }
        // 分割只动横向：行高与纵向位置一个不动，面板上方不会多出空白条。
        result.zip(boxes).forEach { (after, before) ->
            after.y shouldBe before.y
            after.height shouldBe before.height
        }
    }

    test("分割后同一半内相邻按键的命中区域不重叠也不留缝") {
        val screen = 2400
        val split = LandscapeShapeGeometry.splitGeometry(screen, 100, splitBase)
        val gap = split.gap
        val half = split.panelWidth
        val result = LandscapeShapeGeometry.splitRows(letters(width = screen), screen, half)
        result.groupBy { it.y }.values.forEach { row ->
            val ordered = row.sortedBy { it.x }
            ordered.zipWithNext().forEach { (left, right) ->
                val delta = right.hitLeft - left.hitRight
                // 同一半内必须严丝合缝（取整误差也算错）；跨过中间的相邻对正好差一个空隙。
                (delta == 0 || delta == gap || delta == gap + 1) shouldBe true
            }
        }
    }

    test("功能行权重的两半各自填满自己的面板") {
        val screen = 2400
        val split = LandscapeShapeGeometry.splitGeometry(screen, 100, splitBase)
        val half = split.panelWidth
        // shift 15% + 123 15% + 空格 50% + 回车 20%
        val actionRow = listOf(
            KeyBox(0, 477, 360, 159),
            KeyBox(360, 477, 360, 159),
            KeyBox(720, 477, 1200, 159),
            KeyBox(1920, 477, 480, 159),
        )
        val result = LandscapeShapeGeometry.splitRows(actionRow, screen, half)
        result shouldHaveSize 4
        val left = result.filter { it.hitRight <= half }
        val right = result.filter { it.hitLeft >= screen - half }
        left shouldHaveSize 2
        right shouldHaveSize 2
        left.minOf { it.hitLeft } shouldBe 0
        left.maxOf { it.hitRight } shouldBe half
        right.minOf { it.hitLeft } shouldBe screen - half
        right.maxOf { it.hitRight } shouldBe screen
        // 缝里没有任何按键的命中区域。
        result.all { it.hitRight <= half || it.hitLeft >= screen - half } shouldBe true
    }

    test("高度预算把面板压在 55% 以内，且不放大紧凑主题") {
        val screenHeight = 1080
        val header = 141
        val bottom = 18
        val budget = LandscapeShapeGeometry.bodyBudget(screenHeight, header, bottom, naturalBody = 636)
        (header + bottom + budget) shouldBe screenHeight * 55 / 100
        // 自然高度更小时原样保留。
        LandscapeShapeGeometry.bodyBudget(screenHeight, header, bottom, naturalBody = 200) shouldBe 200
        // 极端小屏也不返回负数或超过屏高。
        val tiny = LandscapeShapeGeometry.bodyBudget(320, 300, 18, naturalBody = 600)
        tiny shouldBeGreaterThan 0
        tiny shouldBeLessThan 321
        // 55% 连候选栏都放不下时，以屏幕剩下的空间为准，绝不回退成整屏 55%（旧实现会溢出）。
        val crowded = LandscapeShapeGeometry.bodyBudget(1080, 700, 60, naturalBody = Int.MAX_VALUE)
        (700 + 60 + crowded) shouldBeLessThan 1081
        // 「按上限」语义：传 Int.MAX_VALUE 时正好用满 55%。
        LandscapeShapeGeometry.bodyBudget(1080, header, bottom, naturalBody = Int.MAX_VALUE) shouldBe
            (screenHeight * 55 / 100 - header - bottom)
    }

    test("悬浮面板的位置换算：横向居中、纵向贴底，拖到头也不出屏幕") {
        val rangeX = 840
        LandscapeShapeGeometry.floatingTranslationX(0.5f, rangeX) shouldBe 0f
        LandscapeShapeGeometry.floatingTranslationX(0f, rangeX) shouldBe -rangeX / 2f
        LandscapeShapeGeometry.floatingTranslationX(1f, rangeX) shouldBe rangeX / 2f
        LandscapeShapeGeometry.floatingRatioX(0f, rangeX) shouldBe 0.5f
        // 越界比例夹回 0..1。
        LandscapeShapeGeometry.floatingTranslationX(2f, rangeX) shouldBe rangeX / 2f

        val rangeY = 300
        LandscapeShapeGeometry.floatingTranslationY(0f, rangeY) shouldBe 0f
        LandscapeShapeGeometry.floatingTranslationY(1f, rangeY) shouldBe -rangeY.toFloat()
        LandscapeShapeGeometry.floatingRatioY(-rangeY.toFloat(), rangeY) shouldBe 1f
        LandscapeShapeGeometry.floatingRatioY(0f, rangeY) shouldBe 0f
        // 没有行程时不会算出 NaN 或负数。
        LandscapeShapeGeometry.floatingRatioX(0f, 0) shouldBe 0.5f
        LandscapeShapeGeometry.floatingRatioY(0f, 0) shouldBe 0f
        LandscapeShapeGeometry.floatingTranslationY(1f, 0) shouldBe 0f
    }

    test("悬浮面板纵向行程被状态栏与留白挡住") {
        // 面板顶在 y=400、状态栏 60、留白 24：最多还能往上走 316。
        LandscapeShapeGeometry.floatingVerticalRange(400, 60, 24) shouldBe 316
        // 屏幕太矮时给 0，拖不动也不会拖出屏幕。
        LandscapeShapeGeometry.floatingVerticalRange(40, 60, 24) shouldBe 0
    }

    test("按键区等比缩放后高度总和等于目标高度，且每行至少 1px") {
        val boxes = letters(width = 2400, rowHeight = 159, rows = 4)
        val scaled = LandscapeShapeGeometry.scaleHeights(boxes, currentHeight = 636, targetBody = 360)
        scaled.maxOf { it.y + it.height } shouldBe 360
        scaled.all { it.height >= 1 } shouldBe true
        // 目标更高时不放大。
        LandscapeShapeGeometry.scaleHeights(boxes, 636, 700) shouldBe boxes
    }

    test("形态记忆读写与循环切换") {
        LandscapeShape.fromPref(null) shouldBe LandscapeShape.NORMAL
        LandscapeShape.fromPref("floating") shouldBe LandscapeShape.FLOATING
        LandscapeShape.fromPref("split") shouldBe LandscapeShape.SPLIT
        LandscapeShape.fromPref("没有这个形态") shouldBe LandscapeShape.NORMAL
        LandscapeShapeState.next(LandscapeShape.NORMAL) shouldBe LandscapeShape.FLOATING
        LandscapeShapeState.next(LandscapeShape.FLOATING) shouldBe LandscapeShape.SPLIT
        LandscapeShapeState.next(LandscapeShape.SPLIT) shouldBe LandscapeShape.NORMAL
        LandscapeShape.entries.forEach {
            LandscapeShape.fromPref(it.prefValue) shouldBe it
        }
    }
})
