// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.math.abs

/**
 * 设置页预览的几何：自适应缩放（[PreviewFit]）与九宫格底排行（[T9PreviewBottomRow]）。
 *
 * 用户报的两个现象——「效果预览播放中键盘过窄、按键重叠」「九宫格底排符号键高度/背景异常」
 * ——都是纯几何问题，这里直接验算「内容完整落在父给的空间里」与「键帽不越出底排行」。
 */
class SmartKeyboardPreviewGeometryTest :
    FunSpec({
        test("父给的高度比自然高度矮：等比缩小后内容完整落在视图内、居中") {
            val designWidth = 1152f
            val designHeight = 873f
            val placement = PreviewFit.place(viewWidth = 1080f, viewHeight = 450f, designWidth = designWidth, designHeight = designHeight)
            // 高度是瓶颈：按高度缩放，宽度因此留白。
            placement.scale shouldBe (450f / designHeight)
            (designWidth * placement.scale <= 1080f + 0.01f) shouldBe true
            (designHeight * placement.scale <= 450f + 0.01f) shouldBe true
            // 偏移为正、左右居中。
            (placement.offsetY >= 0f) shouldBe true
            (placement.offsetX >= 0f) shouldBe true
            (abs(placement.offsetX - (1080f - designWidth * placement.scale) / 2f) < 0.01f) shouldBe true
            (abs(placement.offsetY - (450f - designHeight * placement.scale) / 2f) < 0.01f) shouldBe true
        }

        test("父给的宽度是瓶颈：按宽度铺满，高度留白") {
            val placement = PreviewFit.place(viewWidth = 1200f, viewHeight = 2000f, designWidth = 1152f, designHeight = 873f)
            placement.scale shouldBe (1200f / 1152f)
            (873f * placement.scale <= 2000f) shouldBe true
            (abs(placement.offsetX) < 0.01f) shouldBe true
        }

        test("退化输入不会算出负缩放或 NaN") {
            val placement = PreviewFit.place(0f, 450f, 1152f, 873f)
            placement.scale shouldBe 0f
            placement.offsetX shouldBe 0f
            placement.offsetY shouldBe 0f
            PreviewFit.place(1080f, 450f, 0f, 873f).scale shouldBe 0f
        }

        test("WRAP_CONTENT 的自然高度按宽度等比") {
            PreviewFit.naturalHeight(designWidthPx = 1152f, designHeightPx = 873f, widthPx = 1152) shouldBe 873
            PreviewFit.naturalHeight(designWidthPx = 1152f, designHeightPx = 873f, widthPx = 576) shouldBe 437
            PreviewFit.naturalHeight(designWidthPx = 0f, designHeightPx = 873f, widthPx = 576) shouldBe 0
        }

        test("字母页内容高度 = 正文 + 候选条 + 底栏") {
            PreviewFit.qwertyDesignHeightDp(bodyDp = 212f, candidateDp = 43f, footerDp = 36f) shouldBe 291f
            PreviewFit.qwertyDesignHeightDp(bodyDp = 212f, candidateDp = 0f, footerDp = 0f) shouldBe 212f
        }

        test("九宫格底排：默认所有格子同高，行高与运行时口径一致（52 dp）") {
            val density = 3f
            val metrics = T9PreviewBottomRow.metrics(
                config = T9LayoutConfig(),
                density = density,
                bodyTop = 100f,
                bodyBottom = 1000f,
            )
            metrics.bandHeight shouldBe T9LayoutConfig.ACTION_HEIGHT * density
            metrics.bandBottom shouldBe 1000f
            metrics.bandTop shouldBe 1000f - T9LayoutConfig.ACTION_HEIGHT * density
            metrics.cellHeights.distinct().size shouldBe 1
            metrics.cellHeights.first() shouldBe T9LayoutConfig.ACTION_HEIGHT * density
        }

        test("九宫格底排：单格拉高只让整行的行顶移动，没有键帽长到行外") {
            val density = 3f
            val raised = T9LayoutConfig(bottomHeights = listOf(0, 80, 0, 0, 0))
            val metrics = T9PreviewBottomRow.metrics(raised, density, bodyTop = 100f, bodyBottom = 1000f)
            // 行高取「最高那一格」（80 被 maxVisibleBottomHeight 收到 73）。
            metrics.bandHeight shouldBe 73f * density
            metrics.heightOf(1) shouldBe 73f * density
            metrics.heightOf(0) shouldBe T9LayoutConfig.ACTION_HEIGHT * density
            // 每一格都贴行底、不超过行顶。
            (0 until T9LayoutConfig.BOTTOM_CELLS.size).forEach { cell ->
                val top = metrics.bandBottom - metrics.heightOf(cell)
                (top >= metrics.bandTop - 0.01f) shouldBe true
                (top + metrics.heightOf(cell) <= metrics.bandBottom + 0.01f) shouldBe true
            }
            (metrics.bandHeight <= (1000f - 100f) * T9PreviewBottomRow.MAX_BAND_SHARE + 0.01f) shouldBe true
        }

        test("极端高度：底排行最多占正文一半，格子跟着收在行内") {
            val density = 3f
            val extreme = T9LayoutConfig(bottomHeights = listOf(96, 96, 96, 96, 96))
            val metrics = T9PreviewBottomRow.metrics(extreme, density, bodyTop = 100f, bodyBottom = 400f)
            (metrics.bandHeight <= 150f + 0.01f) shouldBe true
            metrics.cellHeights.forEach { it shouldBe metrics.bandHeight }
            (metrics.bandTop >= 100f - 0.01f) shouldBe true
        }
    })
