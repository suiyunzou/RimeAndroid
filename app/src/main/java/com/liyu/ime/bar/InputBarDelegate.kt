/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.bar

import android.os.Build
import android.app.KeyguardManager
import android.content.Context
import android.text.InputType
import android.util.Size
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.FrameLayout
import android.widget.ViewAnimator
import android.widget.inline.InlineContentView
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.liyu.ime.R
import com.osfans.trime.core.Candidates
import com.liyu.core.RimeMessage
import com.liyu.daemon.RimeSession
import com.liyu.daemon.launchOnReady
import com.liyu.data.db.ClipboardHelper
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.bar.ui.AlwaysUi
import com.liyu.ime.bar.ui.AppIconButton
import com.liyu.ime.bar.ui.CandidateUi
import com.liyu.ime.bar.ui.LandscapeShapeButtonsUi
import com.liyu.ime.bar.ui.TabUi
import com.liyu.ime.broadcast.InputBroadcastReceiver
import com.liyu.ime.candidates.compact.CompactCandidateDelegate
import com.liyu.ime.candidates.unrolled.window.FlexboxUnrolledCandidateWindow
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.ime.keyboard.CommonKeyboardActionListener
import com.liyu.ime.keyboard.KeyBehavior
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ime.keyboard.LandscapeShapeState
import com.liyu.ime.switches.SwitchOptionWindow
import com.liyu.ime.smart.NumericPageMarks
import com.liyu.ime.smart.SmartInputPrefs
import com.liyu.ime.smart.ReferencePunctuationCatalog
import com.liyu.ime.smart.ReferencePunctuationStrip
import com.liyu.ime.smart.SmsCodeEntry
import com.liyu.ime.smart.SmsCodeInbox
import com.liyu.ime.smart.SymbolPadSpec
import com.liyu.ime.window.BoardWindow
import com.liyu.ime.window.BoardWindowManager
import com.liyu.ui.main.ClipEditActivity
import com.liyu.util.AppUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import java.util.concurrent.Executor
import kotlin.coroutines.resume

class InputBarDelegate(override val di: DI) :
    DIAware,
    InputBroadcastReceiver {
    private val context: ContextThemeWrapper by instance()
    private val service: TrimeInputMethodService by instance()
    private val scope: ThemeScope by instance()
    private val theme: Theme get() = scope.theme
    private val windowManager: BoardWindowManager by instance()
    private val commonKeyboardActionListener: CommonKeyboardActionListener by instance()
    private val candidate: CompactCandidateDelegate by instance()
    private val rime: RimeSession by instance()
    private val keyboardWindow: KeyboardWindow by instance()

    /**
     * The numeric page's punctuation strip, shown in the bar's own slot.
     *
     * Placing it here is what keeps the numeric page the same height as the letter page: the
     * bar is already on screen, and in ASCII mode it has nothing to show but the toolbar this
     * strip replaces. The app icon is hidden on that page ([applyAppIconVisibility]) and its
     * slot is returned to the strip, so the row starts at the left edge.
     */
    private val punctuationStrip by lazy {
        ReferencePunctuationStrip(
            context,
            scope.colors.candidateTextColor,
            { mark -> commonKeyboardActionListener.listener.onSmartAction("text:$mark") },
            // 底部键帽已经能打的符号不再出现在条上（数据来自当前主题的键盘定义）。
            ReferencePunctuationCatalog.marksExcept(numericPageKeyMarks()),
            // 右端 X：只关这一次数字页会话，见 [dismissPunctuationStrip]。
            onDismiss = { dismissPunctuationStrip() },
        ).apply { visibility = View.GONE }
    }

    /**
     * 数字页底部键帽能直接上屏的字符。
     *
     * 数据驱动：按「数字页」的同一判据（[NumericPageMarks]）在当前主题的 `preset_keyboards`
     * 里找实际会打开的页——横排页与九宫格样式页的数字键帽一致，形态切换时差集不会抖。
     * 主题没有这样的键盘时返回空集合，标点条保持完整旧行为。
     */
    private fun numericPageKeyMarks(): Set<String> {
        val keyboard = NumericPageMarks.numericKeyboard(
            theme.presetKeyboards,
            SmartInputPrefs(context).numberPageZero,
        ) ?: return emptySet()
        return NumericPageMarks.committable(keyboard, theme.presetKeys)
    }

    private fun applyPunctuationPage(show: Boolean) {
        if (!barBuilt) return
        // The strip and the animated bar share one slot: a page that leads with punctuation has
        // no candidates and no toolbar to show. `hideInputBar` still wins; the bar stays hidden.
        punctuationStrip.visibility = if (show) View.VISIBLE else View.GONE
        barAnimator.visibility = if (show) View.GONE else View.VISIBLE
        if (show) punctuationStrip.resetScroll()
    }

    /**
     * 本次数字页会话里，标点条是否已经被右端的 X 关掉。
     *
     * 只活一次会话：离开数字页、再进数字页或换个输入框（[onStartInput]）都会复位，所以 X
     * 不是永久开关，下次打开 123 仍然有标点条。字母页从不走这条槽位，天然不受影响。
     */
    private var stripDismissed = false

    /** 数字页右端 X：关掉本次会话的标点条，槽位按既有规则退回普通工具条。 */
    private fun dismissPunctuationStrip() {
        if (stripDismissed) return
        stripDismissed = true
        syncPunctuationPage()
    }

    /** Whether the page asked for the punctuation strip (numeric page, per the keyboard). */
    private var punctuationPage = false

    /**
     * 专用数字面板（[NumberPadWindow]）是否在屏上。
     *
     * 面板不是主题键盘页，`Keyboard` 不会点亮 `punctuationStripPage`，但数字页顶端的标点条
     * 在面板上同样需要（面板只有数字与运算符）。窗口挂载/拆卸的广播是现成信号，这里补上
     * 一路，免得数字面板丢了标点输入。
     */
    private var numberPadPage = false

    /**
     * 符号整键盘页（[SymbolPadWindow]）是否在屏上。
     *
     * 符号页与数字页一样是自绘页、不点亮 `punctuationStripPage`，但顶端的常用标点条同样
     * 要有（键帽只画了最常用的一批标点）。同样是窗口挂载信号驱动的。
     */
    private var symbolPadPage = false

    /** The strip and the candidate rows share one slot; rows always win. */
    private fun hasCandidateRows(): Boolean = candidate.adapter.itemCount > 0

    /**
     * Re-evaluate the shared slot: the numeric page's punctuation strip yields while the
     * candidate strip has rows.
     *
     * This is what lets number association show up on the numeric page at all — before it,
     * the page hid the whole animated bar, so nothing could ever be displayed there. The app
     * icon is tied to the same page signal, so its slot is re-evaluated here as well.
     */
    private fun syncPunctuationPage() {
        applyPunctuationPage(
            (punctuationPage || numberPadPage || symbolPadPage) && !stripDismissed && !hasCandidateRows(),
        )
        applyAppIconVisibility()
        refreshBarSlots()
    }

    /**
     * 顶栏标点条清单跟着当前页走。
     *
     * 条上只补「这一页键帽打不出来」的标点：数字页读主题数字页键位，符号页读它自己的键位
     * 表（[SymbolPadSpec.homeCommitMarks]）。两页的差集不同，所以换页时重算一次；清单没变
     * 时 [ReferencePunctuationStrip.applyMarks] 自己会跳过重建。
     */
    private fun refreshPunctuationMarks() {
        punctuationStrip.applyMarks(
            ReferencePunctuationCatalog.marksExcept(
                if (symbolPadPage) SymbolPadSpec.homeCommitMarks else numericPageKeyMarks(),
            ),
        )
    }

    val themedHeight = theme.style.run {
        if (theme.isIosStyle) (candidateViewHeight - 6).coerceAtLeast(26) else candidateViewHeight + commentHeight
    }

    private val prefs = AppPrefs.defaultInstance()

    private val hideQuickBar by prefs.keyboard.hideInputBar

    private val clipboardSuggestion by prefs.clipboard.clipboardSuggestion

    private val clipboardSuggestionTimeout by prefs.clipboard.clipboardSuggestionTimeout

    private var clipboardTimeoutJob: Job? = null

    private var isClipboardFresh: Boolean = false
    private var isInlineSuggestionPresent: Boolean = false
    private var smsObservationJob: Job? = null
    private var shownSmsCode: SmsCodeEntry? = null
    private data class SmsFillTouch(val entry: SmsCodeEntry, val editor: EditorInfo, val connection: InputConnection)
    private var smsFillTouch: SmsFillTouch? = null
    private var smsTouchAttempted = false
    private var glideStrip: com.liyu.ime.smart.GlideCandidateStrip? = null
    private var glideVisible = false
    private var beforeGlideVisibility = View.VISIBLE
    private var glideChoose: ((com.liyu.ime.smart.GlideDecoder.Candidate) -> Unit)? = null

    fun showGlideCandidates(items: List<com.liyu.ime.smart.GlideDecoder.Candidate>, onChoose: (com.liyu.ime.smart.GlideDecoder.Candidate) -> Unit) {
        if (items.isEmpty()) { clearGlideCandidates(); return }
        if (!glideVisible) beforeGlideVisibility = view.visibility
        val strip = glideStrip ?: com.liyu.ime.smart.GlideCandidateStrip(context, { item ->
            val choose = glideChoose
            clearGlideCandidates()
            choose?.invoke(item)
        }, { clearGlideCandidates() }).also {
            glideStrip = it
            barAnimator.addView(it, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        glideChoose = onChoose
        glideVisible = true
        strip.showCandidates(items)
        view.visibility = View.VISIBLE
        barAnimator.displayedChild = barAnimator.indexOfChild(strip)
    }

    fun clearGlideCandidates() {
        if (!glideVisible) return
        glideVisible = false
        glideChoose = null
        glideStrip?.clear()
        view.visibility = beforeGlideVisibility
        switchUiByState(barStateMachine.currentState)
    }

    @Keep
    private val onClipboardUpdateListener = ClipboardHelper.OnClipboardUpdateListener {
        if (!clipboardSuggestion) return@OnClipboardUpdateListener
        service.lifecycleScope.launch {
            if (it.text.isNullOrEmpty()) {
                isClipboardFresh = false
            } else {
                alwaysUi.clipboardUi.text.text = it.text.take(42)
                isClipboardFresh = true
                launchClipboardTimeoutJob()
            }
            evalAlwaysUiState()
        }
    }

    private fun launchClipboardTimeoutJob() {
        clipboardTimeoutJob?.cancel()
        val timeout = clipboardSuggestionTimeout * 1000L
        if (timeout < 0L) return
        clipboardTimeoutJob = service.lifecycleScope.launch {
            delay(timeout)
            isClipboardFresh = false
            clipboardTimeoutJob = null
            evalAlwaysUiState()
        }
    }

    private fun evalAlwaysUiState() {
        shownSmsCode = SmsCodeInbox.current()?.takeIf { canShowSmsCode() }
        if (smsFillTouch?.entry != shownSmsCode) smsFillTouch = null
        alwaysUi.smsCodeUi.show(shownSmsCode?.code)
        val newState =
            when {
                shownSmsCode != null -> AlwaysUi.State.SmsCode
                isClipboardFresh -> AlwaysUi.State.Clipboard
                isInlineSuggestionPresent -> AlwaysUi.State.InlineSuggestion
                else -> AlwaysUi.State.Toolbar
            }
        if (newState == alwaysUi.currentState) return
        alwaysUi.updateState(newState)
    }

    private fun canShowSmsCode(): Boolean {
        if (!SmsCodeInbox.isAvailable(context)) return false
        if ((context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true) return false
        val info = service.currentInputEditorInfo ?: return false
        val inputClass = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        if (inputClass == InputType.TYPE_NULL) return false
        return !((inputClass == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
            (inputClass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD))
    }

    private fun captureSmsFill(): SmsFillTouch? {
        val entry = shownSmsCode ?: return null
        val editor = service.currentInputEditorInfo ?: return null
        val connection = service.currentInputConnection ?: return null
        return SmsFillTouch(entry, editor, connection)
    }

    private fun isCurrentSmsTarget(touch: SmsFillTouch): Boolean =
        barStateMachine.currentState == QuickBarStateMachine.State.Always &&
            alwaysUi.currentState == AlwaysUi.State.SmsCode && alwaysUi.smsCodeUi.fill.isShown &&
            service.currentInputEditorInfo === touch.editor && service.currentInputConnection === touch.connection &&
            canShowSmsCode() && SmsCodeInbox.current() == touch.entry

    private val swipeDownHideKeyboardCallback: ((KeyBehavior) -> Unit) = { d ->
        if (d == KeyBehavior.SWIPE_DOWN) {
            service.requestHideSelf(0)
        }
    }

    private val alwaysUi: AlwaysUi by lazy {
        AlwaysUi(context, scope) { action ->
            // A touch that started on the toolbar can finish after candidates replace it.
            // ViewAnimator keeps that touch target even when its child becomes GONE.
            if (barStateMachine.currentState != QuickBarStateMachine.State.Always) return@AlwaysUi
            if (action.isNotEmpty()) {
                commonKeyboardActionListener.listener.onAction(theme.resolveAction(action))
            } else {
                windowManager.attachWindow(SwitchOptionWindow(di))
            }
        }.apply {
            hideKeyboardButton.apply {
                setOnClickListener { service.requestHideSelf(0) }
                onSwipe = swipeDownHideKeyboardCallback
            }
            quickReportButton.setOnClickListener {
                val msg = com.liyu.ime.smart.TypingBlackBox.captureManualReport("toolbar_bug")
                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
            }
            clipboardUi.suggestionView.apply {
                setOnClickListener {
                    val content = ClipboardHelper.lastBean?.text
                    content?.let { service.commitText(it) }
                    dismissClipboardSuggestion()
                }
                setOnLongClickListener {
                    ClipboardHelper.lastBean?.let {
                        AppUtils.launchClipEdit(context, it.id, ClipEditActivity.FROM_CLIPBOARD)
                    }
                    true
                }
            }
            clipboardUi.dismiss.setOnClickListener {
                dismissClipboardSuggestion()
            }
            smsCodeUi.fill.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { smsTouchAttempted = true; smsFillTouch = captureSmsFill() }
                    MotionEvent.ACTION_CANCEL -> { smsTouchAttempted = false; smsFillTouch = null }
                }
                false
            }
            smsCodeUi.fill.setOnClickListener {
                // Accessibility clicks have no pointer DOWN; their target is captured at invocation.
                val touch = if (smsTouchAttempted) smsFillTouch else captureSmsFill()
                smsTouchAttempted = false
                smsFillTouch = null
                if (touch == null) return@setOnClickListener
                // Recheck expiry, permissions and editor at the actual tap, not just when rendered.
                if (!isCurrentSmsTarget(touch)) {
                    evalAlwaysUiState()
                    return@setOnClickListener
                }
                val sessionId = service.panelEditorSessionId
                service.postEditorJob {
                    // A key may already be queued while the toolbar still looks idle.
                    if (statusCached.isComposing) return@postEditorJob
                    com.liyu.core.Rime.enqueueEditorAction {
                        if (service.panelEditorSessionId != sessionId || !isCurrentSmsTarget(touch) || service.isRimeComposing) return@enqueueEditorAction
                        // Bypass learning/speech/clipboard paths for this transient authentication value.
                        if (runCatching { touch.connection.commitText(touch.entry.code, 1) }.getOrDefault(false)) SmsCodeInbox.clear()
                        evalAlwaysUiState()
                    }
                }
            }
            smsCodeUi.dismiss.setOnClickListener {
                SmsCodeInbox.clear()
                evalAlwaysUiState()
            }
        }
    }

    private fun dismissClipboardSuggestion() {
        clipboardTimeoutJob?.cancel()
        clipboardTimeoutJob = null
        isClipboardFresh = false
        evalAlwaysUiState()
    }

    private val candidateUi by lazy {
        CandidateUi(context, scope, candidate.view).apply {
            panelBackButton.setOnClickListener {
                if (barStateMachine.getBooleanState(QuickBarStateMachine.BooleanKey.BarBoardWindowActive) == true) {
                    windowManager.attachWindow(KeyboardWindow)
                }
            }
            unrollButton.apply {
                onSwipe = swipeDownHideKeyboardCallback
            }
            quickReportButton.setOnClickListener {
                val msg = com.liyu.ime.smart.TypingBlackBox.captureManualReport("candidate_bug")
                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val tabUi by lazy {
        TabUi(context, scope)
    }

    private val barStateMachine =
        QuickBarStateMachine.new {
            switchUiByState(it)
        }

    val unrollButtonStateMachine =
        UnrollButtonStateMachine.new {
            when (it) {
                UnrollButtonStateMachine.State.ClickToAttachWindow -> {
                    setUnrollButtonToAttach()
                    setUnrollButtonEnabled(true)
                }

                UnrollButtonStateMachine.State.ClickToDetachWindow -> {
                    setUnrollButtonToDetach()
                    setUnrollButtonEnabled(true)
                }

                UnrollButtonStateMachine.State.Hidden -> {
                    setUnrollButtonEnabled(false)
                }
            }
        }

    private fun setUnrollButtonToAttach() {
        candidateUi.unrollButton.setOnClickListener {
            windowManager.attachWindow(FlexboxUnrolledCandidateWindow(di))
        }
        candidateUi.unrollButton.setIcon(R.drawable.ic_baseline_expand_more_24)
    }

    private fun setUnrollButtonToDetach() {
        candidateUi.unrollButton.setOnClickListener {
            windowManager.attachWindow(KeyboardWindow)
        }
        candidateUi.unrollButton.setIcon(R.drawable.ic_baseline_expand_less_24)
    }

    /** 横屏候选行接管顶栏时，旧展开按钮必须让位：两枚箭头叠在一起会重影、也点不准。 */
    private var unrollVisibilityBeforeRow = View.INVISIBLE

    private fun setUnrollButtonEnabled(enabled: Boolean) {
        unrollVisibilityBeforeRow = if (enabled) View.VISIBLE else View.INVISIBLE
        candidateUi.unrollButton.visibility =
            if (candidateRowActive) View.GONE else unrollVisibilityBeforeRow
    }

    override fun onCandidateListUpdate(data: Candidates.Bulk) {
        // Local rows (symbols, number association) live in the adapter only, so the engine
        // payload alone would call an association-only strip "empty" and show the toolbar.
        val hasRows = hasCandidateRows() || data.candidates.isNotEmpty()
        if (hasRows) clearGlideCandidates()
        barStateMachine.push(
            QuickBarStateMachine.TransitionEvent.CandidatesUpdated,
            QuickBarStateMachine.BooleanKey.CandidateEmpty to !hasRows,
        )
        syncPunctuationPage()
    }

    private fun switchUiByState(state: QuickBarStateMachine.State) {
        if (glideVisible) return
        val index = state.ordinal
        if (barAnimator.displayedChild == index) return
        // Candidates can temporarily cover a panel's bar. Its title, navigation
        // and external views belong to the panel lifetime, not this visible state.
        barAnimator.displayedChild = index
    }

    /**
     * Whether the compact strip is the visible bar content and carries tappable
     * candidates. The candidate/edge guard only widens the strip's bottom edge in
     * that state; a panel bar or an empty menu must keep the keys untouched.
     */
    val candidateStripShown: Boolean
        get() = candidateUi.root.isShown && candidate.adapter.itemCount > 0

    /**
     * The theme leaves the toolbar's left slot empty (the reference theme sets
     * `tool_bar.primary_button` to zero width); put the app icon there. Themes
     * that really use that slot keep their layout untouched.
     */
    private val showBarAppIcon by lazy { alwaysUi.primarySlotEmpty }

    /** Set once the bar view tree exists, so early broadcasts do not build it sideways. */
    private var barBuilt = false

    /** True while a composition is live; the icon slot then collapses. */
    private var appIconSuppressed = false

    /**
     * 面板缩放系数（1 = 主题原值）：应用图标格随悬浮面板等比缩放（BUG-02）。
     *
     * 写入会同步格宽、前导留白与顶栏内容让位宽度；图标绘制本身铺满格子
     * （[com.liyu.ime.bar.ui.AppIconButton] 按 min(width, height) 取边），格宽缩了图标就缩。
     */
    private var panelIconScale = 1f

    /**
     * 面板缩放系数变化时同步左端应用图标格；幂等，任何一次形态刷新都可以调。
     */
    fun setPanelIconScale(scale: Float) {
        val clamped = scale.coerceIn(0.5f, 2f)
        if (!barBuilt || panelIconScale == clamped) return
        panelIconScale = clamped
        appIconButton.layoutParams?.let { params ->
            val slotPx = context.dp((APP_ICON_SLOT_DP * clamped).toInt())
            val startPx = context.dp((APP_ICON_START_DP * clamped).toInt())
            if (params.width != slotPx || (params as? android.widget.FrameLayout.LayoutParams)?.leftMargin != startPx) {
                params.width = slotPx
                (params as? android.widget.FrameLayout.LayoutParams)?.leftMargin = startPx
                appIconButton.layoutParams = params
            }
        }
        applyAppIconVisibility()
    }

    private val appIconButton by lazy {
        AppIconButton(context).apply {
            contentDescription = getContext().getString(R.string.input_bar_open_app)
            setInkColor(barAppIconInkColor())
            setHighlightColor(barAppIconHighlightColor())
            // MainActivity is `singleTask`, so repeated taps reuse the same instance.
            setOnClickListener { AppUtils.launchMainActivity(getContext()) }
        }
    }

    /** Glyph tint; the bar's own ink keeps the plateless icon readable per scheme. */
    private fun barAppIconInkColor(): Int = runCatching {
        scope.color("candidate_text_color")
    }.getOrDefault(APP_ICON_DEFAULT_INK)

    /** Pressed tint follows the theme ink so the icon keeps its contrast per scheme. */
    private fun barAppIconHighlightColor(): Int = runCatching {
        androidx.core.graphics.ColorUtils.setAlphaComponent(
            scope.color("candidate_text_color"),
            APP_ICON_HIGHLIGHT_ALPHA,
        )
    }.getOrDefault(0x33000000)

    /** The animated bar content: toolbar / candidates / panel title. */
    private val barAnimator by lazy {
        ViewAnimator(context).apply {
            add(alwaysUi.root, lParams(matchParent, matchParent))
            add(candidateUi.root, lParams(matchParent, matchParent))
            add(tabUi.root, lParams(matchParent, matchParent))
        }
    }

    /**
     * The whole bar: the app icon pinned to the far left plus the animated state
     * container to its right.
     *
     * The icon is a sibling of the state container, not part of any of the three
     * bar states, so it stays visible and tappable whether the toolbar, the
     * candidate strip or a panel title is showing. The container is inset by the
     * icon slot, so the first candidate, the panel back button and the toolbar
     * buttons are never covered and keep their own touch areas.
     */
    /**
     * 横屏顶栏右端的形态按钮组（悬浮 / 分割 / 切换布局）。
     *
     * 它是顶栏这一行的兄弟视图，和左侧应用图标对称：不额外占一行，也不放进会随状态
     * 切换的 [barAnimator]，所以候选栏、工具条、面板标题三种状态下都在同一位置、都可点。
     */
    val landscapeShapes by lazy { LandscapeShapeButtonsUi(context, scope) }

    /**
     * 显示/隐藏形态按钮组，并同步顶栏内容的右侧留白。
     *
     * 竖屏恒为隐藏，横屏主键盘（含九宫格）才显示，与 [com.liyu.ime.core.InputView] 的
     * 形态判定保持一致。横屏出现候选行时整行交给候选行（见 [refreshBarSlots]）。
     */
    fun setLandscapeShapesVisible(visible: Boolean) {
        if (!barBuilt) return
        landscapeShapesVisible = visible
        // 幂等恢复：离开横屏（含弹出面板关闭后回到竖屏）时必须把横屏态整体清掉，
        // 否则顶栏会留着「交出整行」的边距与候选行样式，宽度比打开前窄一截。
        if (!visible) {
            candidateRowActive = false
            LandscapeShapeState.landscapeCandidateRow = false
        }
        // 横屏：候选带与键帽之间留 4 dp。候选行贴在键帽顶上时（实测只差 1 px）视觉上
        // 会粘成一行，加一段底部内边距把候选行整体抬起。
        val gap = if (visible) context.dp(4) else 0
        if (candidate.view.paddingBottom != gap) {
            candidate.view.setPadding(0, 0, 0, gap)
        }
        // 横屏三态顶栏只留 2 个圆钮：右侧「收起键盘」槽位整块隐掉（收起改用系统返回手势）。
        alwaysUi.setRightMostVisible(!visible)
        refreshBarSlots()
    }

    /** 横屏主键盘在屏上：形态圆钮与「候选行接管顶栏」都只在这个状态下生效。 */
    private var landscapeShapesVisible = false

    /** 顶栏此刻是不是整行候选行（= 横屏 + 有候选）。 */
    private var candidateRowActive = false

    /**
     * 候选行与工具行的**同槽位互斥**。
     *
     * 微信输入法同机实测：横屏有候选时整行变成候选行，左端应用图标与右端圆钮一起让位，
     * 无候选才回到工具行。两行不是叠着放，而是同一个槽位的两个状态；顶栏高度恒定，
     * 所以键盘总高与键区位置在两种状态下完全一致。
     */
    private fun refreshBarSlots() {
        if (!barBuilt) return
        // 竖屏一律走原路径：不碰可见性、不碰边距、不碰候选行样式（一个像素都不许变）。
        val landscape = context.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val candidateRow = landscape && landscapeShapesVisible && hasCandidateRows()
        if (candidateRow != candidateRowActive) {
            candidateRowActive = candidateRow
            // 候选行的行高/内边距/首枚胶囊与绿字都在 bind 时读这个开关：整条重绑一次。
            // 这个回调可能落在 RecyclerView 自己的布局过程中（形态刷新的调用链经过
            // onSizeChanged），直接 notifyDataSetChanged 会撞上「computing a layout」，所以
            // 推到下一帧再重绑。
            LandscapeShapeState.landscapeCandidateRow = candidateRow
            candidate.view.post { candidate.refreshColors() }
        }
        applyAppIconVisibility()
        landscapeShapes.root.visibility =
            if (landscapeShapesVisible && !candidateRow) View.VISIBLE else View.GONE
        // 候选行末端的下拉箭头与工具行同槽位：候选行在时它是唯一的右端入口。
        candidateUi.dropdownChevron.visibility = if (candidateRow) View.VISIBLE else View.GONE
        // 旧展开按钮同时让位（INVISIBLE/GONE 两态都要处理），保证任何候选数量下只有一枚箭头。
        if (candidateRow) {
            if (candidateUi.unrollButton.visibility != View.GONE) {
                unrollVisibilityBeforeRow = candidateUi.unrollButton.visibility
                candidateUi.unrollButton.visibility = View.GONE
            }
        } else if (candidateUi.unrollButton.visibility == View.GONE) {
            candidateUi.unrollButton.visibility = unrollVisibilityBeforeRow
        }
        // 箭头是覆盖层：候选条要在右侧让出它那一格，否则最后一枚候选会被箭头压住。
        val chevronInset = if (candidateRow) context.dp(CandidateUi.CHEVRON_SLOT_DP) else 0
        if (candidate.view.paddingRight != chevronInset) {
            candidate.view.setPadding(0, candidate.view.paddingTop, chevronInset, candidate.view.paddingBottom)
        }
    }

    val view by lazy {
        FrameLayout(context).apply {
            visibility =
                if (hideQuickBar) {
                    View.GONE
                } else {
                    View.VISIBLE
                }
            background =
                scope.decorDrawable(
                    "candidate_background",
                    "candidate_border_color",
                    dp(theme.style.candidateBorder),
                    dp(theme.style.candidateBorderRound),
                )

            val iconSlot = dp(APP_ICON_SLOT_DP)
            val iconStart = dp(APP_ICON_START_DP)
            if (showBarAppIcon) {
                add(
                    appIconButton,
                    FrameLayout.LayoutParams(iconSlot, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        leftMargin = iconStart
                    },
                )
            }
            add(
                barAnimator,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ).apply {
                    leftMargin = if (showBarAppIcon) iconStart + iconSlot else 0
                },
            )
            // Same slot as the animated bar: whichever one is up owns the bar's width.
            add(
                punctuationStrip,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ).apply {
                    leftMargin = if (showBarAppIcon) iconStart + iconSlot else 0
                },
            )

            // 横屏形态按钮组贴在右端，最后加入所以压在内容之上，永远不会被候选栏盖住。
            add(
                landscapeShapes.root,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ).apply {
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    rightMargin = dp(2)
                },
            )

            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    smsObservationJob?.cancel()
                    smsObservationJob = service.lifecycleScope.launch {
                        SmsCodeInbox.updates.collect { evalAlwaysUiState() }
                    }
                }
                override fun onViewDetachedFromWindow(v: View) {
                    smsObservationJob?.cancel()
                    smsObservationJob = null
                    shownSmsCode = null
                    smsFillTouch = null
                    alwaysUi.smsCodeUi.show(null)
                }
            })

            evalAlwaysUiState()
            ClipboardHelper.addOnUpdateListener(onClipboardUpdateListener)
            syncToolbarOptionStates()
            // The page may already be the numeric one when the bar is first built.
            punctuationPage = keyboardWindow.punctuationStripPage.value
            barBuilt = true
            // 横屏「整行候选行」末端的下拉箭头：与候选条上的展开按钮同一个动作。
            candidateUi.dropdownChevron.setOnClickListener {
                windowManager.attachWindow(FlexboxUnrolledCandidateWindow(di))
            }
            // 候选行的有无就是「槽位归谁」的信号：适配器一有行就交出整行，一行都没有就收回。
            candidate.adapter.registerAdapterDataObserver(
                object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
                    override fun onChanged() = refreshBarSlots()
                    override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = refreshBarSlots()
                    override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = refreshBarSlots()
                    override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = refreshBarSlots()
                    override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) =
                        refreshBarSlots()
                },
            )
            applyAppIconVisibility()
            syncPunctuationPage()
        }
    }

    /** Restyles the bar after a scheme switch without rebuilding its views. */
    fun refreshColors() {
        view.background =
            scope.decorDrawable(
                "candidate_background",
                "candidate_border_color",
                context.dp(theme.style.candidateBorder),
                context.dp(theme.style.candidateBorderRound),
            )
        alwaysUi.refreshColors()
        candidateUi.refreshColors()
        // the compact candidate rows live inside candidateUi and re-bind via the delegate
        candidate.refreshColors()
        tabUi.refreshColors()
        punctuationStrip.applyInk(scope.colors.candidateTextColor)
        landscapeShapes.refreshColors()
        if (showBarAppIcon) {
            appIconButton.setInkColor(barAppIconInkColor())
            appIconButton.setHighlightColor(barAppIconHighlightColor())
        }
    }

    /**
     * 重新绑定整条候选行（不改配色）。
     *
     * 横屏形态切换会改候选字号系数（[com.liyu.ime.keyboard.LandscapeShapeState.candidateTextScale]），
     * 而字号是 bind 时读的：只重绑变动的 item 会让新旧字号混排，所以整条 `notifyDataSetChanged`。
     */
    fun rebindCandidates() {
        candidate.refreshColors()
    }

    override fun onStartInput(info: EditorInfo) {
        smsFillTouch = null
        clearGlideCandidates()
        evalAlwaysUiState()
        refreshDiagnosticControls()
        appIconSuppressed = false
        applyAppIconVisibility()
        // 换了输入框就是新的一次键盘会话：上一次数字页用 X 关掉的标点条要恢复。
        if (stripDismissed) {
            stripDismissed = false
            syncPunctuationPage()
        }
    }

    /**
     * Follow the live composition and the numeric page: while a preedit is on screen, or while
     * the numeric page is up, the bar belongs to the strip/candidates, so the icon slot
     * collapses and its width goes back to the row; it returns as soon as both end.
     */
    override fun onKeyAppearanceUpdate(composing: Boolean, menu: Boolean, paging: Boolean) {
        if (appIconSuppressed == composing) return
        appIconSuppressed = composing
        applyAppIconVisibility()
    }

    private fun applyAppIconVisibility() {
        if (!barBuilt || !showBarAppIcon) return
        // 数字页与「候选行接管顶栏」时不显示应用图标：那一格让给候选行，否则左端会留一段
        // 空白（微信输入法横屏候选行就是从最左边起排的）。
        val visible = !appIconSuppressed && !punctuationPage && !numberPadPage && !symbolPadPage &&
            !candidateRowActive
        appIconButton.visibility = if (visible) View.VISIBLE else View.GONE
        val wanted =
            if (visible) {
                context.dp(((APP_ICON_START_DP + APP_ICON_SLOT_DP) * panelIconScale).toInt())
            } else {
                0
            }
        // 工具行（候选行也是它的一格）：形态圆钮占右侧，候选行接管时右侧让回全宽。
        val right =
            if (landscapeShapesVisible && !candidateRowActive) landscapeShapes.groupWidthPx else 0
        // Both bar contents share the slot, so both must keep clear of the same icon width.
        for (content in listOf(barAnimator, punctuationStrip)) {
            val params = content.layoutParams as? FrameLayout.LayoutParams ?: continue
            if (params.leftMargin == wanted && params.rightMargin == right) continue
            params.leftMargin = wanted
            params.rightMargin = right
            content.layoutParams = params
        }
    }

    fun refreshDiagnosticControls() {
        alwaysUi.syncDiagnosticVisibility()
        candidateUi.syncDiagnosticVisibility()
        candidate.refreshColors()
    }

    override fun onWindowAttached(window: BoardWindow) {
        clearGlideCandidates()
        if (window is com.liyu.ime.smart.NumberPadWindow) {
            numberPadPage = true
            // 新一次数字面板会话：上次用 X 关掉的标点条要从头显示（X 不跨页记忆）。
            stripDismissed = false
            refreshPunctuationMarks()
            syncPunctuationPage()
        }
        if (window is com.liyu.ime.smart.SymbolPadWindow) {
            symbolPadPage = true
            // 符号页是另一次会话：X 的「关掉这次」不跨页，数字页关掉后进符号页仍显示。
            stripDismissed = false
            refreshPunctuationMarks()
            syncPunctuationPage()
        }
        if (window is BoardWindow.BarBoardWindow) {
            tabUi.setTitle(window.title, window.titleTextSize)
            window.onCreateBarView()?.let { tabUi.addExternal(it, window.showTitle) }
            tabUi.setBackButtonOnClickListener {
                windowManager.attachWindow(KeyboardWindow)
            }
            candidateUi.panelBackButton.visibility = if (window.allowCandidates) View.VISIBLE else View.GONE
            barStateMachine.push(
                QuickBarStateMachine.TransitionEvent.BarBoardWindowAttached,
                QuickBarStateMachine.BooleanKey.BarBoardWindowActive to true,
                QuickBarStateMachine.BooleanKey.CandidatesOnBoard to window.allowCandidates,
            )
        }
    }

    override fun onWindowDetached(window: BoardWindow) {
        if (window is com.liyu.ime.smart.NumberPadWindow && numberPadPage) {
            numberPadPage = false
            // 离开数字面板：X 的「关掉这次会话」到此结束，下次打开 123 照常显示标点条。
            stripDismissed = false
            syncPunctuationPage()
        }
        if (window is com.liyu.ime.smart.SymbolPadWindow && symbolPadPage) {
            symbolPadPage = false
            stripDismissed = false
            syncPunctuationPage()
        }
        if (window is BoardWindow.BarBoardWindow) {
            tabUi.setBackButtonOnClickListener { }
            tabUi.setTitle("")
            tabUi.removeExternal()
            candidateUi.panelBackButton.visibility = View.GONE
        }
        barStateMachine.push(
            QuickBarStateMachine.TransitionEvent.WindowDetached,
            QuickBarStateMachine.BooleanKey.BarBoardWindowActive to false,
            QuickBarStateMachine.BooleanKey.CandidatesOnBoard to false,
        )
    }

    private val suggestionSize by lazy {
        Size(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(themedHeight))
    }

    private val directExecutor by lazy {
        Executor { it.run() }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean {
        val suggestions = response.inlineSuggestions
        if (suggestions.isEmpty()) {
            isInlineSuggestionPresent = false
            return true
        }
        var pinned: InlineSuggestion? = null
        val scrollable = mutableListOf<InlineSuggestion>()
        var extraPinnedCount = 0
        suggestions.forEach {
            if (it.info.isPinned) {
                if (pinned == null) {
                    pinned = it
                } else {
                    scrollable.add(extraPinnedCount++, it)
                }
            } else {
                scrollable.add(it)
            }
        }
        service.lifecycleScope.launch {
            alwaysUi.inlineSuggestionsUi.setPinnedView(
                pinned?.let { inflateInlineContentView(it) },
            )
        }
        service.lifecycleScope.launch {
            val views = scrollable.map { s ->
                service.lifecycleScope.async {
                    inflateInlineContentView(s)
                }
            }.awaitAll()
            alwaysUi.inlineSuggestionsUi.setScrollableViews(views)
        }
        isInlineSuggestionPresent = true
        evalAlwaysUiState()
        return true
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun inflateInlineContentView(suggestion: InlineSuggestion): InlineContentView? = suspendCancellableCoroutine { c ->
        // callback view might be null
        suggestion.inflate(context, suggestionSize, directExecutor) { v ->
            c.resume(v)
        }
    }

    /**
     * Seed the toolbar toggle buttons with the current value of their rime
     * options. Rime access stays here in the delegate: the buttons themselves
     * are pure views and only react to [updateButtonsStyle].
     */
    private fun syncToolbarOptionStates() {
        val options = alwaysUi.toggleOptions()
        if (options.isEmpty()) return
        rime.launchOnReady { api ->
            val states = options.associateWith { api.getRuntimeOption(it) }
            ContextCompat.getMainExecutor(context).execute {
                states.forEach { (option, enabled) ->
                    alwaysUi.updateButtonsStyle(option, enabled)
                }
            }
        }
    }

    override fun onRimeOptionUpdated(value: RimeMessage.OptionMessage.Data) {
        alwaysUi.updateButtonsStyle(value.option, value.value)
    }

    override fun onRimeSchemaUpdated(schema: com.osfans.trime.core.SchemaItem) {
        // 数字联想：T9 方案下数字是编码本体，切方案时也要丢掉上一段数字串。
        com.liyu.ime.smart.NumberAssociationController.shared.onSchema(schema.id)
        // 词联想：同一判据，T9 方案下既不记录也不联想；切方案时链要断。
        com.liyu.ime.smart.WordAssociationController.shared.onSchema(schema.id)
    }

    init {
        // The bar's content follows the keyboard page, not the candidate list, so it listens to
        // the window's page signal instead of the quick-bar state machine.
        service.lifecycleScope.launch {
            keyboardWindow.punctuationStripPage.collect {
                // 换到数字页/离开数字页都是新的一次页会话：X 关掉的状态不跨页保留。
                if (punctuationPage != it) stripDismissed = false
                punctuationPage = it
                syncPunctuationPage()
            }
        }
    }

    private companion object {
        /** Width of the icon slot reserved on the left end of the bar (32 dp = 微信实测圆钮直径). */
        const val APP_ICON_SLOT_DP = 32

        /** Leading gap before the icon, so it does not touch the screen edge. */
        const val APP_ICON_START_DP = 2

        /** Alpha of the pressed tint drawn over the icon. */
        const val APP_ICON_HIGHLIGHT_ALPHA = 0x33

        /** Glyph tint fallback when the theme has no candidate text colour. */
        const val APP_ICON_DEFAULT_INK = 0xFF3A3A3A.toInt()
    }
}
