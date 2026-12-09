/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.bar.ui

/**
 * 「展开候选」下拉箭头（[CandidateDropdownChevron]）的可视几何。
 *
 * 纯数值、不碰 Android API，供单测直接核对「放大后仍居中、仍收得进触控格」。
 */
object CandidateChevronGeometry {
    /** 箭头可视宽度（dp）：15.6 → 21.0（+35%）。 */
    const val ARROW_WIDTH_DP = 21f

    /** 箭头可视高度（dp）：4.45 → 6.0（+35%，旧版按声明值的一半绘制）。 */
    const val ARROW_HEIGHT_DP = 6f

    /** 线宽（dp）：随可视尺寸同比 1.8 → 2.4，仍是单色细线稿。 */
    const val STROKE_DP = 2.4f

    /**
     * V 形的半宽与半高（px）。
     *
     * 正常尺寸下就是 [ARROW_WIDTH_DP] / [ARROW_HEIGHT_DP] 的一半；视图比箭头还窄时
     * 收到「一半视图尺寸 − 线宽」，保证描边整体留在视图内、形状比例不变。
     */
    fun halfExtent(
        widthPx: Float,
        heightPx: Float,
        density: Float,
    ): Pair<Float, Float> {
        val stroke = STROKE_DP * density
        val halfWidth = minOf(ARROW_WIDTH_DP * density / 2f, widthPx / 2f - stroke)
        val halfHeight = minOf(ARROW_HEIGHT_DP * density / 2f, heightPx / 2f - stroke)
        return halfWidth to halfHeight
    }
}
