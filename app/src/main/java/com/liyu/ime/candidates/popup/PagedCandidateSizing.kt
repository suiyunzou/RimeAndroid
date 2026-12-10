// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates.popup

/**
 * 分页候选窗（[PagedCandidatesUi]，常显候选面板 / 外接键盘的候选窗）的行内尺寸规则。
 *
 * 两条都在修同一类「空白」：
 * - 候选条目用**自然宽度**。竖排时旧值是 `MATCH_PARENT`，一条两个字的候选也会被撑到
 *   面板宽度，正文后面跟着一大片与内容无关的空白。
 * - 翻页按钮只占**自己的内容宽度**。旧值 `flexGrow = 1f` 让它在「一页不满一行」时吃掉
 *   行内剩余宽度，箭头被推到最右端，中间留出一条空档；箭头紧贴最后一枚候选即可。
 *
 * 剩下的一份宽度属于列表本身（`CandidatesView` 里 RecyclerView 铺满面板），不再分摊给
 * 任何一枚条目——`flexGrow` 均分行宽正是 4.3 节记下的旧「空白」成因。
 *
 * 这里只回答「要不要」，Android/Flexbox 的常量由调用方给，单测才能脱离设备跑。
 */
object PagedCandidateSizing {
    /**
     * 候选条目是否撑满整行（`MATCH_PARENT`）。
     *
     * 横排、竖排都不撑：条目按自然宽度排，短候选后面不再拖白。
     */
    fun candidateFillsLine(@Suppress("UNUSED_PARAMETER") horizontal: Boolean): Boolean = false

    /**
     * 翻页按钮的 `flexGrow`：0 = 只占内容宽度，不吃行内剩余宽度。
     */
    fun paginationFlexGrow(): Float = 0f
}
