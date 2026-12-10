// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

/**
 * 候选条目的高度规则：**正文格 + 只在实际画出注释时才多出的那一行**。
 *
 * 旧版把「正文 + 注释」两行的高度钉死成条目高度（展开窗里是
 * `theme.candidateViewHeight + theme.commentHeight`），注释被隐藏（iOS 风格、
 * 窄面板缩字号、候选本身没有注释）时那一行仍然占着，条目下方多出一条与内容无关的
 * 空白带；展开窗一行行叠起来看，就是字与字之间「发空」。
 *
 * 这里只做加法，不碰 Android 的类型：像素/ dp 由调用方换算，单测才能脱离设备跑。
 */
object CandidateRowHeight {
    /**
     * 条目高度（px）。
     *
     * @param textRowPx 正文格高度（含主题内边距，px）。
     * @param commentPx 注释行高度（`theme.comment_height`，px）；`commentDrawn` 为 false 时不计。
     * @param commentDrawn 这一枚当前是否真的画出了注释（见 [CandidateItemUi.commentVisible]）。
     */
    fun itemHeightPx(textRowPx: Int, commentPx: Int, commentDrawn: Boolean): Int {
        val base = textRowPx.coerceAtLeast(0)
        if (!commentDrawn) return base
        return base + commentPx.coerceAtLeast(0)
    }
}
