/*
 * SPDX-FileCopyrightText: 2015 - 2024 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.candidates.popup

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.RecyclerView
import com.chad.library.adapter4.BaseQuickAdapter
import com.google.android.flexbox.AlignItems
import com.google.android.flexbox.FlexDirection
import com.google.android.flexbox.FlexWrap
import com.google.android.flexbox.FlexboxLayoutManager
import com.osfans.trime.core.CandidateProto
import com.liyu.core.CandidateContext
import com.liyu.core.CandidateSelection
import com.osfans.trime.core.Candidates
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.candidates.CandidatePolicy
import splitties.views.dsl.core.Ui
import splitties.views.dsl.recyclerview.recyclerView

class PagedCandidatesUi(
    override val ctx: Context,
    val scope: ThemeScope,
    private val onCandidateClick: (CandidateSelection) -> Unit,
    private val onCandidateAction: (CandidateSelection, String, View) -> Unit,
    private val onPrevPage: () -> Unit,
    private val onNextPage: () -> Unit,
) : Ui {
    private var candidates = Candidates.Paged()

    private var isHorizontal = true

    /**
     * 一行绑定：条目、它的**页内下标**（与 `candidates.candidates` 同序同性）、以及点选上下文。
     *
     * 下标必须留在这里而不是用 `adapterPosition`：空内容行（见
     * [com.liyu.ime.candidates.CandidatePolicy.visiblePositions]）不再进入列表，
     * 位置与页内下标就不再相等；高亮判定与点选提交都只能按下标走。
     */
    private data class BoundCandidate(
        val index: Int,
        val candidate: CandidateProto,
        val selection: CandidateSelection?,
    )

    sealed class UiHolder(
        open val ui: Ui,
    ) : RecyclerView.ViewHolder(ui.root) {
        class Candidate(
            override val ui: LabeledCandidateItemUi,
        ) : UiHolder(ui)

        class Pagination(
            override val ui: PaginationUi,
        ) : UiHolder(ui)
    }

    private val candidatesAdapter =
        object : BaseQuickAdapter<BoundCandidate, UiHolder>() {
            init {
                // We must do this to avoid ArrayIndexOutOfBoundsException
                // https://github.com/google/flexbox-layout/issues/363#issuecomment-382949953
                setHasStableIds(true)
            }

            override fun getItemId(position: Int): Long = items.getOrNull(position).hashCode().toLong()

            override fun getItemCount(items: List<BoundCandidate>) = items.size + (if (candidates.hasPrevPage || candidates.hasNextPage) 1 else 0)

            override fun getItemViewType(
                position: Int,
                list: List<BoundCandidate>,
            ) = if (position < list.size) 0 else 1

            override fun onCreateViewHolder(
                context: Context,
                parent: ViewGroup,
                viewType: Int,
            ): UiHolder = when (viewType) {
                0 -> UiHolder.Candidate(LabeledCandidateItemUi(ctx, scope))

                else -> UiHolder.Pagination(PaginationUi(ctx, scope)).apply {
                    ui.prevIcon.setOnClickListener {
                        onPrevPage.invoke()
                    }
                    ui.nextIcon.setOnClickListener {
                        onNextPage.invoke()
                    }
                }
            }.apply {
                // assign default LayoutParams, otherwise updateLayoutParams won't work
                ui.root.layoutParams = FlexboxLayoutManager.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            }

            override fun onBindViewHolder(
                holder: UiHolder,
                position: Int,
                item: BoundCandidate?,
            ) {
                when (holder) {
                    is UiHolder.Candidate -> {
                        val bound = item ?: return
                        val candidate = bound.candidate
                        holder.ui.update(candidate, bound.index == candidates.highlighted)
                        holder.ui.root.setOnClickListener {
                            bound.selection?.let(onCandidateClick)
                        }
                        holder.ui.root.setOnLongClickListener { v ->
                            bound.selection?.let { onCandidateAction.invoke(it, candidate.comment, v) }
                            true
                        }
                        holder.ui.root.updateLayoutParams<FlexboxLayoutManager.LayoutParams> {
                            // 自然宽度：竖排时旧的 MATCH_PARENT 把短候选也撑满整行，
                            // 正文后面拖出一大片空白（见 PagedCandidateSizing）。
                            width = if (PagedCandidateSizing.candidateFillsLine(isHorizontal)) MATCH_PARENT else WRAP_CONTENT
                            // 竖排的容器是 `AlignItems.STRETCH`：条目自己声明 FLEX_START，
                            // 才不会被拉伸到整列宽（短候选右侧又全是白）。横排保持容器默认的
                            // 基线对齐，同一行的候选字压在一条基线上。
                            alignSelf = if (isHorizontal) AlignItems.BASELINE else AlignItems.FLEX_START
                        }
                    }

                    is UiHolder.Pagination -> {
                        holder.ui.update(candidates)
                        holder.ui.root.updateLayoutParams<FlexboxLayoutManager.LayoutParams> {
                            // 只占自己的内容宽度：`flexGrow` 会让它吃掉行内剩余宽度，
                            // 一页不满一行时箭头左边就是一条无内容的空档。
                            flexGrow = PagedCandidateSizing.paginationFlexGrow()
                            width = WRAP_CONTENT
                            alignSelf = if (isHorizontal) AlignItems.CENTER else AlignItems.FLEX_START
                        }
                    }
                }
            }
        }

    private val candidatesLayoutManager =
        FlexboxLayoutManager(ctx).apply {
            flexWrap = FlexWrap.WRAP
        }

    override val root =
        recyclerView {
            itemAnimator = null
            isFocusable = false
            adapter = candidatesAdapter
            layoutManager = candidatesLayoutManager
            overScrollMode = View.OVER_SCROLL_NEVER
        }

    fun update(
        candidates: Candidates.Paged,
        layout: PopupCandidatesLayout,
        context: CandidateContext?,
    ) {
        this.candidates = candidates
        this.isHorizontal = when (layout) {
            PopupCandidatesLayout.AUTOMATIC -> candidates.isHorizontalLayout
            else -> layout == PopupCandidatesLayout.HORIZONTAL
        }
        candidatesLayoutManager.apply {
            flexDirection = when (layout) {
                PopupCandidatesLayout.HORIZONTAL -> FlexDirection.ROW

                PopupCandidatesLayout.VERTICAL_REVERSE -> FlexDirection.COLUMN_REVERSE

                PopupCandidatesLayout.AUTOMATIC ->
                    if (isHorizontal) FlexDirection.ROW else FlexDirection.COLUMN

                else -> FlexDirection.COLUMN
            }
            alignItems = if (isHorizontal) AlignItems.BASELINE else AlignItems.STRETCH
        }
        // Bind the response snapshot into each submitted item: an asynchronous list
        // diff must never pair an old visible row with a newer page/context.
        // 空内容候选（空串/纯空白/零宽字符）不进列表：这一页的下标是页内下标，只能借
        // `CandidatePolicy` 的那一条规则，不能套 `apply` 的繁简/拉丁/生僻规则。
        val positions = CandidatePolicy.visiblePositions(candidates.candidates.map { it.text })
        candidatesAdapter.submitList(
            positions.map { index ->
                val candidate = candidates.candidates[index]
                BoundCandidate(
                    index = index,
                    candidate = candidate,
                    selection = context?.let {
                        CandidateSelection(index, candidate.text, it, candidates, comment = candidate.comment)
                    },
                )
            },
        )
    }

    /** Re-binds visible rows so they re-render with the current scheme's colors. */
    fun refreshColors() {
        candidatesAdapter.notifyDataSetChanged()
    }
}
