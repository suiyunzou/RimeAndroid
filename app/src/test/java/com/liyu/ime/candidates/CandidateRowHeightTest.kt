// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 展开候选窗的行高规则：没有注释的候选只占正文一格，不再留出注释那一行。
 *
 * 参考主题：`candidate_view_height = 28`、`comment_height = 12`（dp @3.0 → 84 / 36 px）。
 */
class CandidateRowHeightTest : FunSpec({
    test("画出了注释：正文格 + 注释带（与旧版固定两行等高一致）") {
        CandidateRowHeight.itemHeightPx(textRowPx = 84, commentPx = 36, commentDrawn = true) shouldBe 120
    }

    test("没有注释：只占正文一格，注释带不留") {
        CandidateRowHeight.itemHeightPx(textRowPx = 84, commentPx = 36, commentDrawn = false) shouldBe 84
    }

    test("无注释的行高严格小于有注释的行高：空白带确实少了") {
        val withComment = CandidateRowHeight.itemHeightPx(84, 36, commentDrawn = true)
        val withoutComment = CandidateRowHeight.itemHeightPx(84, 36, commentDrawn = false)
        (withoutComment < withComment) shouldBe true
        (withComment - withoutComment) shouldBe 36
    }

    test("注释高为 0（主题关掉注释）时两态等高，不留空带") {
        CandidateRowHeight.itemHeightPx(84, 0, commentDrawn = true) shouldBe 84
        CandidateRowHeight.itemHeightPx(84, 0, commentDrawn = false) shouldBe 84
    }

    test("负值不产生负高度（主题解析异常时退回正文格）") {
        CandidateRowHeight.itemHeightPx(-8, 36, commentDrawn = true) shouldBe 36
        CandidateRowHeight.itemHeightPx(-8, -36, commentDrawn = true) shouldBe 0
        CandidateRowHeight.itemHeightPx(84, -36, commentDrawn = true) shouldBe 84
    }

    test("横屏整行候选行（29.5 dp = 89 px）不会因注释被隐藏而矮于正文") {
        CandidateRowHeight.itemHeightPx(textRowPx = 89, commentPx = 36, commentDrawn = false) shouldBe 89
    }
})
