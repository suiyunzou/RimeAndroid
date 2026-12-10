/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.candidates.unrolled.window

import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.view.View
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.recyclerview.widget.RecyclerView
import com.liyu.daemon.RimeSession
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.bar.InputBarDelegate
import com.liyu.ime.bar.UnrollButtonStateMachine
import com.liyu.ime.broadcast.InputBroadcastReceiver
import com.liyu.ime.candidates.CandidateViewHolder
import com.liyu.ime.candidates.compact.CompactCandidateDelegate
import com.liyu.ime.candidates.unrolled.CandidatesPagingSource
import com.liyu.ime.candidates.unrolled.PagingCandidateViewAdapter
import com.liyu.ime.candidates.unrolled.UnrolledCandidateLayout
import com.liyu.ime.core.InputView
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ime.window.BoardWindow
import com.liyu.ime.window.BoardWindowManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.instance
import splitties.dimensions.dp
import kotlin.math.max

abstract class BaseUnrolledCandidateWindow(di: DI) :
    BoardWindow.NoBarBoardWindow(di),
    InputBroadcastReceiver {
    protected val service: TrimeInputMethodService by instance()
    protected val rime: RimeSession by instance()
    protected val scope: ThemeScope by instance()
    private val inputView: InputView by instance()
    private val bar: InputBarDelegate by instance()
    private val windowManager: BoardWindowManager by instance()
    private val compactCandidate: CompactCandidateDelegate by instance()

    protected val theme: Theme
        get() = scope.theme

    private lateinit var lifecycleCoroutineScope: LifecycleCoroutineScope
    private lateinit var candidateLayout: UnrolledCandidateLayout

    protected val separatorDrawable by lazy {
        ShapeDrawable(RectShape()).apply {
            val spacing = theme.style.candidateSpacing
            val intrinsicSize = max(spacing, context.dp(spacing)).toInt()
            intrinsicWidth = intrinsicSize
            intrinsicHeight = intrinsicSize
            paint.color = scope.colors.candidateSeparatorColor
        }
    }

    override fun refreshColors() {
        if (!::candidateLayout.isInitialized) return
        // the decorations share this drawable, so re-coloring its paint repaints the dividers
        separatorDrawable.paint.color = scope.colors.candidateSeparatorColor
        candidateLayout.refreshColors()
        // visible rows re-apply their colors on rebind
        adapter.notifyDataSetChanged()
    }

    abstract fun onCreateCandidateLayout(): UnrolledCandidateLayout

    final override fun onCreateView(): View {
        candidateLayout =
            onCreateCandidateLayout().apply {
                recyclerView.apply {
                    isMotionEventSplittingEnabled = false
                    // disable item cross-fade animation
                    itemAnimator = null
                }
            }
        return candidateLayout
    }

    abstract val adapter: PagingCandidateViewAdapter
    abstract val layoutManager: RecyclerView.LayoutManager

    private var offsetJob: Job? = null

    private val candidatesPager by lazy {
        Pager(
            config = PagingConfig(
                pageSize = 48,
                enablePlaceholders = false,
            ),
            pagingSourceFactory = {
                val expected = compactCandidate.candidateContext
                CandidatesPagingSource(
                    rime,
                    total = compactCandidate.adapter.total,
                    offset = adapter.offset,
                    precedingTexts = compactCandidate.precedingTexts(adapter.offset),
                    expected = expected,
                    // The expanded list must show exactly what the strip would: same
                    // display rules, same glyph tables, same pinned highlighted row.
                    rules = compactCandidate.candidatePolicyRules(),
                    glyphs = compactCandidate.candidateGlyphs(),
                    highlightedIndex = compactCandidate.adapter.highlightedIdx,
                    // 纠错反馈学习与横条用同一份分数：展开窗里 L1/L2 的层内顺序与被隐藏
                    // 的行必须和横条一致，否则「条上没有、展开窗里有」会变成新的怪现象。
                    scores = com.liyu.ime.candidates.CorrectionFeedbackRuntime.scores(),
                    // 中英文混输关闭时与横条丢同一批纯英文行（引擎下标不变），
                    // 并同样豁免引擎高亮那一行：展开窗里也不能出现「看不见却会被空格提交」。
                    keep = compactCandidate.mixedInputFilter(compactCandidate.adapter.highlightedIdx),
                    canLoad = { service.candidateActionAvailable(expected) },
                )
            },
        )
    }

    private var candidatesSubmitJob: Job? = null

    override fun onAttached() {
        lifecycleCoroutineScope = candidateLayout.findViewTreeLifecycleOwner()!!.lifecycleScope
        bar.unrollButtonStateMachine.push(UnrollButtonStateMachine.TransitionEvent.UnrolledCandidatesAttached)
        offsetJob =
            lifecycleCoroutineScope.launch {
                compactCandidate.unrolledCandidateOffset.collect {
                    if (compactCandidate.adapter.itemCount == 0) {
                        windowManager.attachWindow(KeyboardWindow)
                    } else {
                        candidateLayout.resetPosition()
                        adapter.refreshWith(
                            offset = it,
                            highlightedIndex = compactCandidate.adapter.highlightedIdx,
                        )
                    }
                }
            }
        candidatesSubmitJob =
            lifecycleCoroutineScope.launch {
                candidatesPager.flow.collectLatest {
                    adapter.submitData(it)
                }
            }
    }

    fun bindCandidateUiViewHolder(holder: CandidateViewHolder) {
        holder.itemView.run {
            setOnClickListener { _ ->
                val selection = holder.actionSelection ?: return@setOnClickListener
                service.postCandidateSelection(selection)
            }
            setOnLongClickListener { view ->
                val selection = holder.actionSelection ?: return@setOnLongClickListener true
                holder.ui.cancelSelection()
                inputView.showCandidateActionMenu(selection.index, selection.text, view, global = true,
                    comment = holder.comment, expected = selection.context, selection = selection)
                true
            }
        }
    }

    override fun onDetached() {
        bar.unrollButtonStateMachine.push(
            UnrollButtonStateMachine.TransitionEvent.UnrolledCandidatesDetached,
            UnrollButtonStateMachine.BooleanKey.UnrolledCandidatesEmpty to
                (compactCandidate.adapter.total == adapter.offset),
        )
        offsetJob?.cancel()
        candidatesSubmitJob?.cancel()
    }
}
