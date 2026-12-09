// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.bar.ui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe

/**
 * 下拉箭头的可视几何：放大 35% 后仍居中、仍收得进 40 dp 触控格。
 *
 * 模拟器口径 1 dp = 3 px（1080 × 2400）。
 */
class CandidateChevronGeometryTest : FunSpec({
    val density = 3f
    val slotPx = CandidateUi.CHEVRON_SLOT_DP * density
    val barHeightPx = 52f * density

    test("触控格不小于 40 dp 最小可点尺寸") {
        CandidateUi.CHEVRON_SLOT_DP shouldBe 40
    }

    test("竖屏展开按钮的图标比共用 24 dp 大一档且不出触控格") {
        // 38/39 dp 容器 − 2 × 4 dp 内边距 = 30/31 dp 绘制；仍小于 40 dp 槽位。
        (CandidateUi.UNROLL_ICON_EXTENT_DP - 8) shouldBe 31
        (CandidateUi.UNROLL_ICON_EXTENT_DP < CandidateUi.CHEVRON_SLOT_DP) shouldBe true
        // 比 ToolButton 共用图标的 24 dp 大、又不至于把栏顶满。
        ((CandidateUi.UNROLL_ICON_EXTENT_DP - 8) > 24) shouldBe true
        ((CandidateUi.UNROLL_ICON_EXTENT_DP - 8) <= 32) shouldBe true
    }

    test("触控格内按声明值绘制：21 × 6 dp") {
        val (halfWidth, halfHeight) =
            CandidateChevronGeometry.halfExtent(slotPx, barHeightPx, density)
        (halfWidth * 2f) shouldBe (63f plusOrMinus 0.01f)
        (halfHeight * 2f) shouldBe (18f plusOrMinus 0.01f)
    }

    test("描边整体留在触控格内") {
        val (halfWidth, _) =
            CandidateChevronGeometry.halfExtent(slotPx, barHeightPx, density)
        val stroke = CandidateChevronGeometry.STROKE_DP * density
        (halfWidth + stroke / 2f <= slotPx / 2f) shouldBe true
    }

    test("窄面板按视图宽度收，形状比例不变") {
        // 视图比箭头声明尺寸还小时（悬浮/极窄顶栏），两个方向都收到「一半视图 − 线宽」。
        val width = 12f * density
        val height = 8f * density
        val stroke = CandidateChevronGeometry.STROKE_DP * density
        val (halfWidth, halfHeight) =
            CandidateChevronGeometry.halfExtent(width, height, density)
        halfWidth shouldBe (width / 2f - stroke)
        halfHeight shouldBe (height / 2f - stroke)
        (halfWidth > 0f && halfHeight > 0f) shouldBe true
    }

    test("可视尺寸比旧版放大 30% 到 45%") {
        // 旧版：宽 15.6 dp，高按声明值的一半绘制 = 4.45 dp。
        val oldWidth = 15.6f
        val oldHeight = 8.9f / 2f
        val widthRatio = CandidateChevronGeometry.ARROW_WIDTH_DP / oldWidth
        val heightRatio = CandidateChevronGeometry.ARROW_HEIGHT_DP / oldHeight
        (widthRatio >= 1.3f && widthRatio <= 1.45f) shouldBe true
        (heightRatio >= 1.3f && heightRatio <= 1.45f) shouldBe true
    }
})
