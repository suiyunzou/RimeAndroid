// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates.popup

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 分页候选窗的行内尺寸：条目按自然宽度、翻页按钮按内容宽度，行内不分摊剩余宽度。
 *
 * 这两条是「行内大片空白」的直接成因（旧值 `MATCH_PARENT` / `flexGrow = 1f`），
 * 用单测钉住，别让它们被改回去。
 */
class PagedCandidateSizingTest : FunSpec({
    test("候选条目横排、竖排都不撑满整行（旧版竖排 MATCH_PARENT 会让短候选右侧全白）") {
        PagedCandidateSizing.candidateFillsLine(horizontal = true) shouldBe false
        PagedCandidateSizing.candidateFillsLine(horizontal = false) shouldBe false
    }

    test("翻页按钮不吃行内剩余宽度（flexGrow = 0，旧版是 1f）") {
        PagedCandidateSizing.paginationFlexGrow() shouldBe 0f
    }
})
