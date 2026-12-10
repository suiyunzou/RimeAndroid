/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.candidates.unrolled.window

import android.view.Gravity
import android.view.ViewGroup
import androidx.core.view.updateLayoutParams
import androidx.transition.Slide
import androidx.transition.Transition
import com.google.android.flexbox.AlignItems
import com.google.android.flexbox.FlexboxLayoutManager
import com.google.android.flexbox.FlexWrap
import com.google.android.flexbox.JustifyContent
import com.liyu.ime.candidates.CandidateViewHolder
import com.liyu.ime.candidates.unrolled.PagingCandidateViewAdapter
import com.liyu.ime.candidates.unrolled.UnrolledCandidateLayout
import com.liyu.ime.candidates.unrolled.UnrolledCandidateSpacing
import com.liyu.ime.candidates.unrolled.decoration.FlexboxHorizontalDecoration
import com.liyu.ime.window.BoardWindow
import org.kodein.di.DI
import splitties.dimensions.dp
import splitties.views.dsl.core.wrapContent

class FlexboxUnrolledCandidateWindow(di: DI) : BaseUnrolledCandidateWindow(di) {
    override fun exitAnimation(nextWindow: BoardWindow): Transition = Slide().apply {
        slideEdge = Gravity.TOP
    }

    override val adapter by lazy {
        object : PagingCandidateViewAdapter(scope) {
            override fun onCreateViewHolder(
                parent: ViewGroup,
                viewType: Int,
            ): CandidateViewHolder = super.onCreateViewHolder(parent, viewType).apply {
                itemView.apply {
                    minimumWidth = dp(40)
                    // 创建时先按**正文一格**定高；真正的行高在 onBindViewHolder 里按
                    // 「这一枚是否画出了注释」重算（见 CandidateRowHeight）。
                    val itemHeight = dp(theme.style.candidateViewHeight)
                    layoutParams =
                        FlexboxLayoutManager
                            .LayoutParams(wrapContent, itemHeight)
                            .apply {
                                // 条目按**自然宽度**排：`flexGrow` 会把一行等分成若干格，
                                // 短候选（如 `@gmail.com`）后面就被拖出一大片空白。
                                // `flexShrink = 0` 保留：挤压会把长候选压窄、被自动缩放糊掉。
                                flexGrow = 0f
                                flexShrink = 0f
                            }
                }
            }

            override fun onBindViewHolder(
                holder: CandidateViewHolder,
                position: Int,
            ) {
                super.onBindViewHolder(holder, position)
                // 行高按实际内容：没有注释的候选不留注释那一行，否则整行下方就是一条
                // 与内容无关的空白带（旧版固定 candidateViewHeight + commentHeight）。
                // 空位（占位符为 null）不重绑，沿用它上一次的绑定结果，不在这里改高度。
                if (getItem(position) != null) {
                    holder.itemView.updateLayoutParams<FlexboxLayoutManager.LayoutParams> {
                        height = holder.ui.itemHeightPx
                    }
                }
                bindCandidateUiViewHolder(holder)
            }
        }
    }

    override val layoutManager by lazy {
        FlexboxLayoutManager(context).apply {
            flexWrap = FlexWrap.WRAP
            // 左对齐：不再平摊行内空白，也不再让单条目行居中（末行只有一枚候选时
            // `SPACE_AROUND` 会把它推到面板中央）。
            justifyContent = JustifyContent.FLEX_START
            alignItems = AlignItems.FLEX_START
        }
    }

    /**
     * 相邻候选之间的格间距（px）。
     *
     * 每枚候选自己已经带 `2 × candidate_padding` 的左右内边距；这里只把两者相加后
     * 补足到 [UnrolledCandidateSpacing.MIN_ITEM_GAP_DP]——即竖屏紧凑候选条的正文间距，
     * 展开窗与横条观感一致。主题把 `candidate_padding` 调小（缺省就是 0）时条目也不会粘住。
     */
    private val itemGap: Int
        get() = context.dp(UnrolledCandidateSpacing.extraGapDp(theme.style.candidatePadding))

    override fun onCreateCandidateLayout(): UnrolledCandidateLayout = UnrolledCandidateLayout(context, scope).apply {
        recyclerView.apply {
            adapter = this@FlexboxUnrolledCandidateWindow.adapter
            layoutManager = this@FlexboxUnrolledCandidateWindow.layoutManager
            addItemDecoration(FlexboxHorizontalDecoration(separatorDrawable, itemGap))
        }
    }
}
