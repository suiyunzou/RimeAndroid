// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates.unrolled

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe

/**
 * 展开候选窗的间距规则：条目按自然宽度排，格间距只负责把正文间距补到下限。
 */
class UnrolledCandidateSpacingTest : FunSpec({
    test("参考主题的 8 dp 内边距已经够宽，不再叠加格间距") {
        // 参考主题 candidate_padding = 8 dp：2 × 8 正好等于下限。
        UnrolledCandidateSpacing.extraGapDp(8) shouldBe 0
    }

    test("内边距小于下限时补到 16 dp") {
        // 主题缺省 candidate_padding = 0：整段 16 dp 都由格间距给出。
        UnrolledCandidateSpacing.extraGapDp(0) shouldBe 16
        UnrolledCandidateSpacing.extraGapDp(4) shouldBe 8
        UnrolledCandidateSpacing.extraGapDp(7) shouldBe 2
    }

    test("内边距超过下限时不反向压缩条目") {
        UnrolledCandidateSpacing.extraGapDp(12) shouldBe 0
        UnrolledCandidateSpacing.extraGapDp(40) shouldBe 0
    }

    test("异常负值按 0 处理") {
        UnrolledCandidateSpacing.extraGapDp(-8) shouldBe 16
    }

    test("任何主题的正文间距都不低于紧凑候选条基准") {
        (-4..24).forEach { padding ->
            val total = 2 * padding.coerceAtLeast(0) + UnrolledCandidateSpacing.extraGapDp(padding)
            total shouldBeGreaterThanOrEqual UnrolledCandidateSpacing.MIN_ITEM_GAP_DP
        }
    }
})
