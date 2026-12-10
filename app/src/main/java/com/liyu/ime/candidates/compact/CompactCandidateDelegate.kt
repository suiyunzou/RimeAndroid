// SPDX-FileCopyrightText: 2015 - 2025 Rime community
// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates.compact

import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.liyu.ime.R
import com.osfans.trime.core.Candidates
import com.liyu.core.CandidateContext
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.CompositionProto
import com.liyu.daemon.RimeSession
import com.liyu.daemon.launchOnReady
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.bar.InputBarDelegate
import com.liyu.ime.bar.UnrollButtonStateMachine
import com.liyu.ime.candidates.CandidateDeduplicator
import com.liyu.ime.candidates.CandidateForgetting
import com.liyu.ime.candidates.CandidateGlyphAssetSource
import com.liyu.ime.candidates.CandidateGlyphLoader
import com.liyu.ime.candidates.CandidateGlyphRegistry
import com.liyu.ime.candidates.CandidateGlyphs
import com.liyu.ime.candidates.CandidateOrdering
import com.liyu.ime.candidates.CandidatePolicy
import com.liyu.ime.candidates.CandidateViewHolder
import com.liyu.ime.candidates.CandidateVisibility
import com.liyu.ime.candidates.CorrectionFeedback
import com.liyu.ime.candidates.CorrectionFeedbackRuntime
import com.liyu.ime.candidates.IndexedCandidate
import com.liyu.ime.candidates.unrolled.window.FlexboxUnrolledCandidateWindow
import com.liyu.ime.core.InputView
import com.liyu.ime.smart.EnglishWordCandidates
import com.liyu.ime.smart.EnglishWordRegistry
import com.liyu.ime.smart.GenericAssociationAssetSource
import com.liyu.ime.smart.GenericAssociationLoader
import com.liyu.ime.smart.GenericAssociationRegistry
import com.liyu.ime.smart.GenericAssociationStore
import com.liyu.ime.smart.MixedCompositionFrames
import com.liyu.ime.smart.NumberAssociationController
import com.liyu.ime.smart.SmartInputPrefs
import com.liyu.ime.smart.SpaceKeyLabel
import com.liyu.ime.smart.SymbolPinyinCandidates
import com.liyu.ime.smart.WordAssociationController
import com.liyu.ime.window.BoardWindowManager
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import timber.log.Timber
import kotlin.math.abs

class CompactCandidateDelegate(override val di: DI) : DIAware {
    private val context: ContextThemeWrapper by instance()
    private val rime: RimeSession by instance()
    private val scope: ThemeScope by instance()
    private val inputView: InputView by instance()
    private val bar: InputBarDelegate by instance()
    private val windows: BoardWindowManager by instance()
    private val offsets = MutableSharedFlow<Int>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val unrolledCandidateOffset = offsets.asSharedFlow()
    private val seen = HashSet<String>()
    private var generation = 0
    private var nextEngineIndex = 0
    private var endReached = true
    private var loading = false
    private var lastOffsetEmission = -1 to -1

    /**
     * 显示策略的字形表：进程内只读一次资产，后台线程解析，失败退化为不过滤。
     *
     * 分页模式（候选窗常显）不经过这里，见 [CandidatePolicy] 的类注释。
     */
    private val glyphs = CandidateGlyphRegistry.bind(
        CandidateGlyphLoader(CandidateGlyphAssetSource(context.assets)),
    )

    /**
     * 通用后续词表（随包语料表 + 精选表）。
     *
     * 与字形表同一套进程级懒加载：**不阻塞首屏**，资产在后台线程解析，装好后回调
     * 一次重排；读不到就退化成空表，联想行只剩用户自学习历史。
     */
    private val genericTables = GenericAssociationRegistry.bind(
        GenericAssociationLoader(GenericAssociationAssetSource(context.assets)),
    )

    /** 装载完成回调只登记一次，避免每帧新建方法引用。 */
    private val englishReadyRepublish: () -> Unit = { republishWhenEnglishReady() }

    /**
     * 输入视图创建阶段就起后台装载线程。
     *
     * 首个上屏前用户通常已经敲了 0.5–2 s 拼音，这段时间足够把 3 MB 表读完并装好；
     * 等到第一次联想请求才懒加载，就会稳定出现「首词上屏后 0.7–4 s 才有后续词」。
     * 开关关掉时不装载，避免白读 3 MB。
     */
    init {
        if (GenericAssociationStore.enabledByPrefs()) genericTables.ensureLoaded()
        // 英文词索引同样在视图创建时就开读：它只有约 210 KB、约一万条有效词条，
        // 用户敲到第三个字母时通常已经装好，第一帧就能出候选。
        EnglishWordRegistry.ensureLoaded(englishReadyRepublish)
    }

    /** 最近一帧引擎响应，供英文词索引装载完成时重排同一帧。 */
    private var lastBulk: Candidates.Bulk? = null

    private var lastBulkContext: CandidateContext? = null

    /** 组合前缀 → 首选中文候选的滚动缓存，用于中英混排候选。 */
    private val mixedFrames = MixedCompositionFrames()

    /**
     * 引擎下标 → 顶替它的「大小写归一」本地行。
     *
     * 原生大写混排按用户原样还原大写段（`MACBOOK` 就是 `MACBOOK`），词典型写法
     * （`MacBook`）只能在这里补齐。顶替而不是另起一行，是为了候选条上不出现两条
     * 只差大小写的重复行（竖屏一屏只有 2–3 条）。
     */
    private var correctedItems: Map<Int, IndexedCandidate> = emptyMap()

    /** [correctedItems] 产出时的那一帧；空格提交前用它确认屏幕与引擎没有错位。 */
    private var correctionContext: CandidateContext? = null

    /** 当前实际显示列表的第一枚（空格接管判定用，与屏幕严格同源）。 */
    private var firstDisplayed: IndexedCandidate? = null

    /** 是否已经用掉「首词最多等 [GENERIC_GRACE_MS]」的机会（每个视图一次）。 */
    private var genericGraceSpent = false

    /** 装载完成时正好在组合中：等这次组合结束（下一次上屏）再补一帧。 */
    private var genericRepublishPending = false

    /** 上一次实际应用到显示列表的规则，用来发现简繁切换等「无新响应」的变化。 */
    private var appliedRules: CandidatePolicy.Rules? = null

    /** 候选收集阶段要读的输入偏好（「中英文混输」等）。 */
    private val smartPrefs by lazy { SmartInputPrefs(context) }

    /**
     * 中英文混输关闭时传给候选收集的过滤器；开启时返回 `null`（不额外过滤）。
     *
     * 只在**中文组合**里生效（[CandidatePolicy.Rules.chineseMode]）：英文/拉丁方案与
     * ascii 模式下候选本来就是英文，关掉混输不该把它们清空。中文组合里引擎有时只回
     * 纯英文词（打 `work` 这类串），显示策略的「整屏都被过滤就退回原列表」兜底会把这
     * 一批重新露出来——这里在收集阶段就丢掉，兜底也就没有英文可退。
     *
     * @param highlighted 引擎当前高亮的候选下标：空格提交的就是它，必须豁免，否则会
     *   出现「条上看不见、按空格却上屏」。没有高亮概念（滑动加载）时用默认 `-1`。
     *
     * 横条与展开窗共用这一个入口：展开窗在
     * [com.liyu.ime.candidates.unrolled.window.BaseUnrolledCandidateWindow] 里把它交给
     * [com.liyu.ime.candidates.unrolled.CandidatesPagingSource]，两边丢的行一致。
     */
    fun mixedInputFilter(highlighted: Int = -1): ((CandidateProto, Int) -> Boolean)? =
        if (!candidatePolicyRules().chineseMode) {
            null
        } else {
            CandidateVisibility.filter(smartPrefs.mixedInput, highlighted)
        }

    /** 字形加载是否已经请求过；只登记一次补排版回调（见 [glyphSnapshot]）。 */
    private var glyphLoadRequested = false

    /** Engine rows in engine order; paging appends here, never to the display list. */
    private var engineItems: List<IndexedCandidate> = emptyList()

    /** Local symbol / current-time rows for the current composition. */
    private var smartItems: List<IndexedCandidate> = emptyList()

    /**
     * 日期/时间/星期这类「工具行」：仍然显示，但**排在精确词之后**。
     *
     * 以前它们和符号候选一样被塞在最前面，`jintian` 的前两条被 `2026-12-05` /
     * `12月5日` 占满，「今天」被挤到第二页。现在只在引擎没有候选时才排最前，
     * 否则最多让出前两条精确候选（见 [publish]）。
     */
    private var clockItems: List<IndexedCandidate> = emptyList()
    var candidateContext = CandidateContext(CompositionProto(), "")
        private set

    val adapter by lazy {
        CompactCandidateViewAdapter(scope).apply {
            setOnItemClickListener { _, clicked, _ ->
                // The adapter list can advance before the visible row is rebound.
                // Choose the row the user saw, never the new item at its position.
                val holder = view.findContainingViewHolder(clicked) as? CandidateViewHolder
                val commit = holder?.actionCommit
                if (commit != null) {
                    // Local row: no engine index, commit the text.
                    com.liyu.ime.smart.FastTypeTrace.log("cand commit \"${commit.text.take(8)}\"")
                    if (commit.dropsComposition) {
                        // English / mixed rows replace the whole composition: clear the
                        // pinyin instead of committing the highlighted engine candidate.
                        inputView.service.commitTextDroppingComposition(commit.text)
                    } else {
                        // Symbol/time row: commitPanelText commits the composition in its
                        // prepare step, so the pinyin that produced this row is cleared.
                        inputView.service.commitPanelText(commit.text, isActive = { true }) { }
                    }
                    return@setOnItemClickListener
                }
                val selection = holder?.actionSelection ?: return@setOnItemClickListener
                com.liyu.ime.smart.FastTypeTrace.log(
                    "cand tap idx=${selection.index} text=${selection.text.take(16)} " +
                        "barTop=${view.top} barBottom=${view.bottom}",
                )
                inputView.service.postCandidateSelection(selection)
            }
            setOnItemLongClickListener { _, clicked, _ ->
                val holder = view.findContainingViewHolder(clicked) as? CandidateViewHolder
                if (holder?.directCommit != null) {
                    // Synthetic rows carry index -1; keep them out of the engine menu.
                    holder.ui.cancelSelection()
                    if (holder.forgetKey != null) {
                        // Association row (number memory / word association): it is
                        // deletable by key, unlike an engine index.
                        inputView.showCandidateActionMenu(
                            idx = IndexedCandidate.SYNTHETIC_INDEX,
                            text = holder.text,
                            view = clicked,
                            global = false,
                            comment = holder.comment,
                            forgetKey = holder.forgetKey,
                            forgetFamily = holder.forgetFamily,
                        )
                    }
                    return@setOnItemLongClickListener true
                }
                val selection = holder?.actionSelection
                if (holder != null && selection != null) {
                    holder.ui.cancelSelection()
                    inputView.showCandidateActionMenu(selection.index, selection.text, clicked, global = true,
                        comment = holder.comment, expected = selection.context, selection = selection)
                }
                true
            }
        }
    }

    val layoutManager: LinearLayoutManager by lazy {
        object : LinearLayoutManager(context, RecyclerView.HORIZONTAL, false) {
            override fun onLayoutCompleted(state: RecyclerView.State?) {
                super.onLayoutCompleted(state)
                refreshUnrolled()
                if (childCount > 0 && !view.canScrollHorizontally(1)) loadMore()
            }
        }
    }

    private fun refreshUnrolled() {
        // 只露半枚的那一枚算「没看全」：展开列表从它的引擎下标继续，用户滑过去能看到
        // 条上被裁掉的那一枚。条本身只裁不藏（见 CandidateUi 的覆盖层说明）。
        val last = layoutManager.findLastCompletelyVisibleItemPosition()
        val offset = unrolledStart(last)
        val emission = generation to offset
        if (emission != lastOffsetEmission) {
            lastOffsetEmission = emission
            offsets.tryEmit(offset)
        }
        bar.unrollButtonStateMachine.push(
            UnrollButtonStateMachine.TransitionEvent.UnrolledCandidatesUpdated,
            UnrollButtonStateMachine.BooleanKey.UnrolledCandidatesEmpty to (endReached && last >= adapter.itemCount - 1),
        )
    }

    /**
     * Engine index the expanded list starts from: the last visible *engine* row
     * plus one. Local symbol rows (`index = -1`) are never part of that count,
     * and a strip showing only them starts the expanded list at 0.
     */
    private fun unrolledStart(lastVisible: Int): Int {
        val items = adapter.items
        for (position in lastVisible downTo 0) {
            val index = items.getOrNull(position)?.index ?: continue
            if (index >= 0) return index + 1
        }
        return 0
    }

    /**
     * Texts already on screen before [offset].
     *
     * A filter, not `takeWhile`: local symbol rows (-1) and the emoji floor can
     * leave the displayed list non-monotonic by index.
     */
    fun precedingTexts(offset: Int): Set<String> = adapter.items.asSequence()
        .filter { it.index in 0 until offset }.map { it.candidate.text }.toSet()

    /**
     * Re-bind every row to the current theme.
     *
     * 简繁切换只改引擎选项、不会再发候选响应，所以这里顺带比对一次策略：规则变了
     * 就按当前响应重新排版，否则只重绑行。列表没变时仍只是一次
     * `notifyDataSetChanged`，不会扰动横向滚动位置。
     */
    fun refreshColors() {
        if (adapter.itemCount > 0 && candidatePolicyRules() != appliedRules) {
            publish(adapter.total, adapter.highlightedIdx)
            return
        }
        adapter.notifyDataSetChanged()
    }

    val view: RecyclerView by lazy {
        RecyclerView(context).apply {
            id = R.id.candidate_view
            isMotionEventSplittingEnabled = false
            itemAnimator = null
            isFocusable = false
            isFocusableInTouchMode = false
            isHorizontalScrollBarEnabled = false
            adapter = this@CompactCandidateDelegate.adapter
            layoutManager = this@CompactCandidateDelegate.layoutManager
            contentDescription = "候选词，左右滑动浏览，向下滑动展开"
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    refreshUnrolled()
                    if (dx > 0 && this@CompactCandidateDelegate.layoutManager.findLastVisibleItemPosition() >=
                        candidateCount() - 4) loadMore()
                }
            })
            addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
                private var startX = 0f
                private var startY = 0f
                private var opened = false
                private val slop = ViewConfiguration.get(context).scaledTouchSlop
                override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) { startX = e.x; startY = e.y; opened = false }
                    if (e.actionMasked == MotionEvent.ACTION_MOVE && !opened && e.y - startY > slop * 2 &&
                        e.y - startY > abs(e.x - startX) * 1.5f) {
                        opened = true
                        windows.attachWindow(FlexboxUnrolledCandidateWindow(di))
                        return true
                    }
                    return false
                }
            })
        }
    }

    private fun candidateCount(): Int = adapter.itemCount

    private fun loadMore() {
        if (loading || endReached || !inputView.service.candidateActionAvailable(candidateContext)) return
        loading = true
        val requestedGeneration = generation
        val start = nextEngineIndex
        val expected = candidateContext
        rime.launchOnReady { api ->
            val batch = api.getCandidatesIfCurrent(start, 32, expected)
            view.post {
                if (requestedGeneration != generation) return@post
                loading = false
                if (batch == null || !inputView.service.candidateActionAvailable(expected)) return@post
                nextEngineIndex += batch.size
                endReached = batch.size < 32 || (adapter.total >= 0 && nextEngineIndex >= adapter.total)
                val added = CandidateDeduplicator.collect(batch, start, seen, expected, mixedInputFilter())
                engineItems = engineItems + added
                publish(adapter.total, adapter.highlightedIdx)
                refreshUnrolled()
                // Duplicate-only pages must not strand the scroll position.
                if (!endReached && added.isEmpty()) loadMore()
            }
        }
    }

    fun updateCandidates(data: Candidates.Bulk, context: CandidateContext) =
        showCandidates(data, context, withSmart = true)

    private fun showCandidates(data: Candidates.Bulk, context: CandidateContext, withSmart: Boolean) {
        generation++
        loading = false
        view.stopScroll()
        seen.clear()
        nextEngineIndex = data.candidates.size
        endReached = data.total >= 0 && nextEngineIndex >= data.total
        candidateContext = context
        lastBulk = data
        lastBulkContext = context
        clockItems = emptyList()
        // 先记这一帧的「组合前缀 → 首选中文候选」，再算本帧的混排候选：当前帧是它自己
        // 的前缀，尾部为空，不可能命中英文词，所以顺序不影响结果，只影响可读性。
        recordMixedFrame(context, data.candidates)
        correctedItems = if (withSmart) englishCorrections(data.candidates) else emptyMap()
        correctionContext = context
        smartItems = if (withSmart) smartCandidates(context) else emptyList()
        // Keep the engine from repeating a glyph the local rows already show; a
        // dropped duplicate still keeps its index (collect skips, does not shift).
        (smartItems + clockItems).forEach { seen.add(it.candidate.text) }
        engineItems = CandidateDeduplicator.collect(data.candidates, seen = seen, context = context, keep = mixedInputFilter(data.highlighted))
        publish(data.total, data.highlighted)
        layoutManager.scrollToPositionWithOffset(0, 0)
        if (engineItems.isEmpty() && smartItems.isEmpty()) offsets.tryEmit(0)
        // 表在组合期间装好：这次响应如果已经回到「无组合」，顺手补一帧联想行，
        // 不依赖宿主一定再调一次 showWordAssociation。
        if (genericRepublishPending && !compositionActive()) {
            genericRepublishPending = false
            view.post { showWordAssociation() }
        }
    }

    /** Local rows first, then the engine rows, then the display policy, then the emoji floor. */
    private fun publish(total: Int, highlighted: Int) {
        // 大小写归一的本地行**顶替**它修正的引擎行（同一位置、同一宽度），候选条上
        // 只留一条；引擎行本身仍在展开窗的引擎下标里，空格提交的也仍是引擎那一条
        // （原生大写混排按输入原样还原，Kotlin 侧改不了它的文本）。
        val engineRows = if (correctedItems.isEmpty()) {
            engineItems
        } else {
            engineItems.map { item -> correctedItems[item.index] ?: item }
        }
        val merged = if (clockItems.isEmpty()) {
            if (smartItems.isEmpty()) engineRows else smartItems + engineRows
        } else {
            // 工具行（日期/时间）排在精确词之后：引擎有候选时最多让出前两条，
            // 引擎没有候选（例如只打了符号拼音）时才排最前，保证功能仍然可用。
            val lead = minOf(CLOCK_AFTER_ENGINE_ROWS, engineRows.size)
            smartItems + engineRows.take(lead) + clockItems + engineRows.drop(lead)
        }
        val rules = candidatePolicyRules()
        appliedRules = rules
        val feedback = CorrectionFeedbackRuntime.scores()
        val visible = CandidatePolicy.apply(merged, rules, glyphSnapshot(), highlighted, feedback)
        if (smartItems.isNotEmpty() || correctedItems.isNotEmpty()) {
            // 本地行的下标是 -1，引擎日志（Rime.kt 的 resp）看不到它们；设备侧核对
            // 「条上显示什么、点选提交什么」时这两行是唯一来源。
            com.liyu.ime.smart.FastTypeTrace.log(
                "local rows=${visible.joinToString("|") { "${it.index}:${it.candidate.text}" }}",
            )
        }
        val displayed = CandidateOrdering.applyEmojiFloor(visible)
        // 纠错反馈学习：这一帧显示出去的候选就是「上屏归属」的现场（[CorrectionFeedbackRuntime]
        // 的 onCommit 用它判断用户接受/否掉了哪一对）。放在表情下限之后，记的是用户真正
        // 看到的顺序与行。空列表不会建帧。
        CorrectionFeedbackRuntime.onFrame(displayed, candidateContext.composition.preedit.orEmpty())
        if (!feedback.isEmpty) {
            val scored = displayed.mapNotNull { item ->
                val pair = CorrectionFeedback.pairOf(item.candidate.comment) ?: return@mapNotNull null
                "correction-feedback: pair=${pair.input}->${pair.corrected} " +
                    "layer=${item.layer} score=${feedback.scoreOf(pair)} text=${item.candidate.text}"
            }
            if (scored.isNotEmpty()) {
                com.liyu.ime.smart.FastTypeTrace.log { scored.joinToString("\n") }
            }
        }
        firstDisplayed = displayed.firstOrNull()
        adapter.updateCandidates(displayed, total, highlighted)
    }

    /**
     * 英文词索引刚装好：用最近一帧响应重排一次，让已经打出的英文词当场出现候选。
     *
     * 回调在装载线程返回，切回 UI 线程再动列表；没有响应过的视图什么都不做。
     */
    private fun republishWhenEnglishReady() {
        view.post {
            val data = lastBulk ?: return@post
            showCandidates(data, lastBulkContext ?: candidateContext, withSmart = true)
        }
    }

    /**
     * 记一帧「组合前缀 → 首选中文候选」，供下一帧的中英混排候选使用。
     *
     * 只在**纯字母**组合里记：数字、符号、汉字组合不参与混排。空组合清空缓存。
     */
    private fun recordMixedFrame(context: CandidateContext, candidates: Array<CandidateProto>) {
        mixedFrames.record(
            EnglishWordCandidates.keyOf(context.composition.preedit),
            candidates.firstOrNull { EnglishWordCandidates.isPureChinese(it.text) }?.text,
        )
    }

    /**
     * 候选里英文段的大小写归一（`Macbook` / `MACBOOK` → `MacBook`）。
     *
     * 只扫当前页前 [CORRECTION_SCAN_LIMIT] 条：候选条与展开窗首屏都在这个范围里，
     * 深页的候选即使有大小写差异也不影响用户点选。没有英文段的候选直接跳过，
     * 每次按键只多一次字符扫描。
     */
    private fun englishCorrections(candidates: Array<CandidateProto>): Map<Int, IndexedCandidate> {
        if (!smartPrefs.mixedInput) return emptyMap()
        val index = EnglishWordRegistry.current()
        if (index.isEmpty) return emptyMap()
        var corrections: LinkedHashMap<Int, IndexedCandidate>? = null
        val scan = minOf(candidates.size, CORRECTION_SCAN_LIMIT)
        for (position in 0 until scan) {
            val text = candidates[position].text
            if (!text.any { it in 'a'..'z' || it in 'A'..'Z' }) continue
            val corrected = EnglishWordCandidates.canonicalSubstitute(text, index) ?: continue
            (corrections ?: LinkedHashMap<Int, IndexedCandidate>().also { corrections = it })[position] =
                IndexedCandidate.replacing(corrected)
        }
        return corrections ?: emptyMap()
    }

    /**
     * 字形快照：第一次取时启动后台加载，并在装好后按当时的响应补排版一次。
     *
     * 只登记一次回调——加载期间的每次按键都会重绘，但只需要一次补排版。
     */
    private fun glyphSnapshot(): CandidateGlyphs {
        if (glyphLoadRequested) return glyphs.current()
        glyphLoadRequested = true
        return glyphs.ensureLoaded(::republishWhenGlyphsReady)
    }

    /**
     * 字形表在后台线程刚装好：用同一份响应重排一次，避免首屏（资产还没读完时）
     * 短暂地不过滤。回调在加载线程返回，切回 UI 线程再动列表。
     */
    private fun republishWhenGlyphsReady() {
        view.post {
            if (engineItems.isEmpty() && smartItems.isEmpty()) return@post
            publish(adapter.total, adapter.highlightedIdx)
        }
    }

    /**
     * 当前这次组合的显示策略。
     *
     * `ascii_mode` 与简繁状态都取已缓存的值（[RimeSession.run] + [SpaceKeyLabel]），
     * 不在主线程问引擎。展开窗通过本函数取同一份规则，保证横条与展开窗一致。
     */
    fun candidatePolicyRules(): CandidatePolicy.Rules = CandidatePolicy.rulesFor(
        schemaId = candidateContext.schemaId,
        compositionInput = candidateContext.composition.preedit.orEmpty(),
        asciiMode = rime.run { statusCached }.isAsciiMode,
        traditional = SpaceKeyLabel.script() == SpaceKeyLabel.TRADITIONAL,
        // 内联 preedit 模式下 composition 是空的，原始输入是这次组合唯一还剩下的音节来源。
        rawInput = candidateContext.appendedInput,
    )

    /** 展开窗与分页源使用同一份字形快照。 */
    fun candidateGlyphs(): CandidateGlyphs = glyphs.current()

    /**
     * 空格键要提交的本地行文本；没有可接管的行时返回 `null`。
     *
     * 两种情况接管，且都要求**这一帧仍然成立**（屏幕上的还是这帧、组合与方案没变）：
     *
     * 1. 高亮行被「大小写归一」顶替过 → 提交改写文本，否则会看到 `MacBook`、上屏 `MACBOOK`；
     * 2. 第一枚显示行是我们注入的英文词/中英混排行（`index = -1` + `dropsComposition`）
     *    → 提交它，否则会看到 `ChatGPT`、空格却上屏「查推广平台」。
     *
     * 符号、日期时间、数字与词联想行**不接管**：它们的空格语义保持改造前（提交引擎第一枚）。
     * 列表刷新中或高亮未定时一律返回 `null`，空格回到原语义，绝不提交没看到的内容。
     */
    fun spaceCommitOverride(): String? {
        val context = correctionContext ?: return null
        val frameCurrent = context.isCurrentPage() &&
            context.matches(rime.run { compositionCached }, rime.run { schemaCached }.schemaId)
        if (!frameCurrent) return null
        EnglishWordCandidates.spaceCommitText(adapter.highlightedIdx, true) { index ->
            correctedItems[index]?.directCommit
        }?.let { return it }
        val first = firstDisplayed
        val injectedEnglish = first != null &&
            first.index == IndexedCandidate.SYNTHETIC_INDEX && first.dropsComposition
        return EnglishWordCandidates.firstRowSpaceCommit(
            frameCurrent = true,
            firstRowInjectedEnglish = injectedEnglish,
            firstRowText = first?.directCommit,
        )
    }

    /**
     * Symbol / current-time rows for this frame.
     *
     * Only while a composition is alive: idle prediction for an empty input must
     * not sprout a bare `+` row. Everything else (dedupe, paging) is unchanged.
     */
    private fun smartCandidates(context: CandidateContext): List<IndexedCandidate> {
        val composition = context.composition
        val preedit = composition.preedit.orEmpty()
        val association = numberAssociationRows(composition.length, preedit)
        // 数字联想与符号行互斥：数字串是「正在输一个号码」，此时符号行只会挤占宽度。
        if (association.isNotEmpty()) return association
        val wordAssociation = wordAssociationRows(composition.length, preedit)
        // 词联想同样只在没有组合时给：它接的是「刚上屏的那个词」，与符号行不重叠。
        if (wordAssociation.isNotEmpty()) return wordAssociation
        val english = englishItems(preedit)
        if (!SymbolPinyinCandidates.shouldInject(composition.length, preedit, context.schemaId)) {
            return english
        }
        val rows = SymbolPinyinCandidates.suggest(preedit).map { IndexedCandidate.synthetic(it) }
        if (SymbolPinyinCandidates.isClockQuery(preedit)) {
            // 日期/时间候选让位给精确词：先记下来，由 publish 插到前两条候选之后。
            clockItems = rows
            return english
        }
        return english + rows
    }

    /**
     * 本帧的英文词候选（整串英文词 / 前缀补全 / 中英混排）。
     *
     * 「中英文混输」关掉时一条都不给——那一开关的语义就是中文组合里不要拉丁候选。
     * 索引没装好时静默返回空表，装好后由 [republishWhenEnglishReady] 补一帧。
     */
    private fun englishItems(preedit: String): List<IndexedCandidate> {
        if (!smartPrefs.mixedInput) return emptyList()
        val index = EnglishWordRegistry.ensureLoaded(englishReadyRepublish)
        if (index.isEmpty) return emptyList()
        return EnglishWordCandidates.suggestions(preedit, mixedFrames.snapshot(), index)
            .map { IndexedCandidate.replacing(it.text) }
    }

    /**
     * 数字联想行。
     *
     * 只在上屏后没有组合（[compositionLength] 为 0、无 preedit）时才给：数字页的
     * 「1」…「0」是 `commit` 直提，不产生组合，引擎那边也就没有候选，这一行是它们
     * 唯一的展示来源。显示全文（可能在输入框里已被打成 `138` 前缀），点按只上屏
     * 后缀，所以已打出的数字不会被重复提交。
     */
    private fun numberAssociationRows(
        compositionLength: Int,
        preedit: String,
    ): List<IndexedCandidate> {
        if (compositionLength > 0 || preedit.isNotEmpty()) return emptyList()
        val suggestions = NumberAssociationController.shared.suggestions()
        if (suggestions.isEmpty()) return emptyList()
        return suggestions.map { suggestion ->
            IndexedCandidate(
                index = IndexedCandidate.SYNTHETIC_INDEX,
                candidate = CandidateProto(suggestion.display, ASSOCIATION_COMMENT, ""),
                context = null,
                directCommit = suggestion.commit,
                forgetKey = suggestion.key,
            )
        }
    }

    /**
     * 数字串变了：候选条只剩联想行。
     *
     * 数字直提不产生引擎响应，不主动重建的话上一屏的候选会一直挂着。这里按「无组合」
     * 的上下文重排一次，`context` 是新的空组合（不是上一次响应的残留），schema id 沿用
     * 当前值以便显示策略照常生效；`total = 0` 让分页与展开窗停在原地。
     *
     * 只有确实有联想行要显示（或上一帧显示过、现在要撤掉）时才动候选条：普通汉字组合
     * 期间的候选条不该被一次数字上屏的清尾动作清空。
     *
     * @return 是否真的重排了（调用方据此决定要不要同步栏状态）。
     */
    fun showNumberAssociation(): Boolean {
        val wasVisible = smartItems.any {
            it.forgetFamily == CandidateForgetting.Family.NumberMemory
        }
        if (numberAssociationRows(0, "").isEmpty() && !wasVisible) {
            return false
        }
        showCandidates(
            Candidates.Bulk(total = 0, highlighted = -1),
            CandidateContext(CompositionProto(), candidateContext.schemaId),
            withSmart = true,
        )
        return true
    }

    /**
     * 词联想上下文变了（刚上屏一个词）：候选条换成该词的后续候选。
     *
     * 与 [showNumberAssociation] 同一套「无组合重排」：引擎提交不会为空的输入重发
     * 候选，不主动重建的话上一屏的候选会一直挂着。只有确实有联想行要显示，或上一帧
     * 显示过而这一帧要撤掉时才动候选条。
     *
     * @return 是否真的重排了。
     */
    fun showWordAssociation(): Boolean {
        // 走到这里说明已经按最新的表重算过本帧，装载完成时的补帧请求可以销账。
        genericRepublishPending = false
        val wasVisible = smartItems.any { it.forgetFamily == CandidateForgetting.Family.WordAssociation }
        if (wordAssociationRows(0, "").isEmpty() && !wasVisible) return false
        showCandidates(
            Candidates.Bulk(total = 0, highlighted = -1),
            CandidateContext(CompositionProto(), candidateContext.schemaId),
            withSmart = true,
        )
        return true
    }

    /**
     * 词联想行。
     *
     * 只在没有组合（[compositionLength] 为 0、无 preedit）时给：它接的是「刚上屏的
     * 那个词」，组合期间的候选属于当前这次输入，不该被联想行顶掉。点按直接提交该词，
     * 提交后它自己成为新的「上一个词」，于是可以一路续写下去。
     *
     * 候选来自两路：用户自学习历史（[WordAssociationController]）与随包语料表
     * （[GenericAssociationStore]）。融合与槽位规则都在后者里，这里只负责把上下文
     * 递进去、把结果折成候选行；`genericAssociation` 关掉时走原来的纯用户历史路径，
     * 排序口径与升级前一致。
     */
    private fun wordAssociationRows(
        compositionLength: Int,
        preedit: String,
    ): List<IndexedCandidate> {
        if (compositionLength > 0 || preedit.isNotEmpty()) return emptyList()
        val controller = WordAssociationController.shared
        // 「上一个词」只在允许联想时才给：开关、敏感框、T9 方案与空闲超时都在这里判掉，
        // 不另读编辑器，也不重复一遍门控。
        val context = controller.activeContext() ?: return emptyList()
        if (!GenericAssociationStore.enabledByPrefs()) {
            return controller.suggestions().map { suggestion ->
                associationRow(suggestion.text, suggestion.from)
            }
        }
        var table = genericTables.ensureLoaded(::republishWhenGenericReady)
        // 首个上屏时表还没装好：给它一个很短的有界等待（最多 150 ms），装好就立刻
        // 按通用表出 3 条；等不到就先给用户历史，装载完成时再补一帧，绝不无限阻塞。
        if (!genericTables.isFinished && !genericGraceSpent) {
            genericGraceSpent = true
            val waitedAt = System.nanoTime()
            val ready = genericTables.awaitReady(GENERIC_GRACE_MS)
            val waitedMs = (System.nanoTime() - waitedAt) / 1_000_000L
            Timber.d(
                "通用联想表：首词上屏等待 %d ms -> %s",
                waitedMs,
                if (ready) "已就绪" else "未就绪，先给历史",
            )
            if (ready) table = genericTables.current()
        }
        if (table.isEmpty && controller.entryCount() == 0) return emptyList()
        val suggestions = GenericAssociationStore.shared.suggestions(context)
        if (suggestions.isEmpty()) return emptyList()
        return suggestions.map { suggestion ->
            // 只有来自用户历史的那几条删得动；通用表的行没有本机存储可删。
            associationRow(suggestion.text, if (suggestion.fromUserHistory) context else null)
        }
    }

    /** 一条词联想行：点按直接上屏 [text]，[forgetFrom] 非空时长按可「忘记该联想」。 */
    private fun associationRow(text: String, forgetFrom: String?): IndexedCandidate = IndexedCandidate(
        index = IndexedCandidate.SYNTHETIC_INDEX,
        candidate = CandidateProto(text, WORD_ASSOCIATION_COMMENT, ""),
        context = null,
        directCommit = text,
        // 「忘记该联想」要删的是 `from → to` 这一条，候选文本就是 to。
        forgetKey = forgetFrom,
        forgetFamily = CandidateForgetting.Family.WordAssociation,
    )

    /**
     * 通用表在后台线程装好了：按当前上下文重排一次联想行。
     *
     * 与字形表不同，这里的候选行是**在取列表时算出来的**（[smartCandidates]），
     * 所以光重排列表不会把新物色的行补进来；要重新走一遍
     * [showWordAssociation]，它既决定「有没有行要显示」，也决定要不要动候选条。
     *
     * 装载完成可能正好落在组合中间：这一帧不动候选条（否则会顶掉正在选的词），
     * 只记下待办；组合结束（上屏）时 [showWordAssociation] 一定会重算一次，
     * 这次重算就能看到刚装好的表，不会漏帧。
     */
    private fun republishWhenGenericReady() {
        view.post {
            if (compositionActive()) {
                genericRepublishPending = true
                Timber.d("通用联想表：装载完成时正在组合，等上屏后重排")
                return@post
            }
            showWordAssociation()
        }
    }

    /** 当前是否还有一次活着的拼音/编码组合。 */
    private fun compositionActive(): Boolean =
        candidateContext.composition.length > 0 ||
            candidateContext.composition.preedit.orEmpty().isNotEmpty()

    /**
     * Hide the strip without asking the engine.
     *
     * The host app may discard the editor text while Rime still serves idle
     * prediction candidates for it; the UI hides them until the next key. This
     * mirrors an empty engine response so indices, unroll state and paging
     * cannot point at stale candidates. The engine menu itself is untouched.
     * Local symbol rows are suppressed too: a cleared editor must look empty.
     */
    fun hideShownCandidates() {
        showCandidates(Candidates.Bulk(total = 0, highlighted = -1), candidateContext, withSmart = false)
    }

    private companion object {
        /** 日期/时间这类工具行最多让出几条精确候选（0 起算，2 表示排在第 3 条以后）。 */
        const val CLOCK_AFTER_ENGINE_ROWS = 2

        /**
         * 大小写归一最多扫本页前几条候选。
         *
         * 竖屏候选条一屏 2–3 条、横屏 4–5 条，展开窗首屏也在此范围内；深页候选即使
         * 有大小写差异也不影响用户点选，扫全 32 条只是白花字符比较。
         */
        const val CORRECTION_SCAN_LIMIT = 8
        /**
         * 首个上屏时通用表还没装好时，最多等这么久再决定「先给历史」。
         *
         * 150 ms 是「看不出来卡顿」的经验上界；正常情况下列表在输入视图创建时就开始
         * 装载，用户敲完拼音时早已就绪，这一次等待不会发生。
         */
        const val GENERIC_GRACE_MS = 150L

        /**
         * 数字联想行的注释。
         *
         * iOS 风格主题不显示注释（数字页就是这种主题），非 iOS 主题用它区分
         * 「记忆里的号码」和普通候选。
         */
        const val ASSOCIATION_COMMENT = "记忆"

        /**
         * 词联想行的注释。
         *
         * 与引擎候选放在同一条候选条里，用注释说明这是「接下来常用的词」，
         * 而不是当前拼音的结果。iOS 风格主题不显示注释，行本身仍然可点。
         */
        const val WORD_ASSOCIATION_COMMENT = "联想"
    }
}
