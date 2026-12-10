/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.core

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.RectF
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.FrameLayout
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import com.liyu.core.KeyModifiers
import com.liyu.core.KeyValue
import com.liyu.core.Rime
import com.liyu.core.RimeApi
import com.liyu.core.CandidateContext
import com.liyu.core.CandidateSelection
import com.liyu.core.TypingInputSnapshot
import com.osfans.trime.core.CompositionProto
import com.liyu.core.RimeKeyMapping
import com.liyu.core.RimeMessage
import com.liyu.daemon.RimeDaemon
import com.liyu.daemon.RimeSession
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.prefs.PreferenceDelegate
import com.liyu.data.prefs.PreferenceDelegateProvider
import com.liyu.data.theme.ColorManager
import com.liyu.data.theme.ThemeManager
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.composition.CandidatesView
import com.liyu.ime.keyboard.InputFeedbackManager
import com.liyu.ime.smart.ActionKeyDispatcher
import com.liyu.ime.smart.PinyinTouchCalibration
import com.liyu.receiver.RimeIntentReceiver
import com.liyu.util.any
import com.liyu.util.findSectionFrom
import com.liyu.util.forceShowSelf
import com.liyu.util.monitorCursorAnchor
import com.liyu.util.styledFloat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import splitties.systemservices.clipboardManager
import splitties.systemservices.inputMethodManager
import timber.log.Timber

/** [輸入法][InputMethodService]主程序  */

open class TrimeInputMethodService : LifecycleInputMethodService() {
    private lateinit var rime: RimeSession
    private val jobs = Channel<Job>(capacity = Channel.UNLIMITED)
    @Volatile private var inputSessionId = 0L
    private var acceptEditorMessages = false
    internal val acceptsCurrentEditorDisplay get() = acceptEditorMessages
    private val typingQueueLock = Any()
    private val typingPreview = TypingPreview()
    @Volatile private var previewSurfaceActive = false
    private class PinyinBatch(val editor: Long, val edgeAlternate: Char?, val edgeCost: Int) {
        val letters = StringBuilder()
        val tokens = ArrayList<TypingToken>()
    }
    private var pendingPinyinBatch: PinyinBatch? = null

    private val prefs = AppPrefs.defaultInstance()
    private lateinit var decorView: View
    private lateinit var contentView: FrameLayout
    private lateinit var lastKnownConfig: Configuration
    private var inputView: InputView? = null
    private var deferredInputView = false
    private var startedInputView = false
    private var inputViewRestarting = false
    private val correctionContextAppSwitch = com.liyu.ime.smart.CorrectionContextAppSwitch()
    private var lastReferenceHeight = -1
    private var candidatesView: CandidatesView? = null
    private val navBarManager = NavigationBarManager()
    private val inputDeviceManager = InputDeviceManager { useVirtualKeyboard, useCandidatesView ->
        setTypingPreviewSurface(useVirtualKeyboard)
        postRimeJob {
            setCandidatePagingMode(useCandidatesView)
        }
        currentInputConnection?.monitorCursorAnchor(useCandidatesView)
        val scope = themeScope ?: return@InputDeviceManager
        window.window?.let {
            navBarManager.evaluate(it, useVirtualKeyboard, scope.colors)
        }
    }
    private val rimeIntentReceiver = RimeIntentReceiver()

    private var lastCommittedText: String = ""

    private var composingText: String = ""

    val isRimeComposing: Boolean
        get() = ::rime.isInitialized && rime.run { statusCached.isComposing }

    internal val isWanxiangTouchInput: Boolean
        get() = ::rime.isInitialized && !RimeDaemon.isModelReloading.value && rime.run {
            val status = statusCached
            status.schemaId == "wanxiang" && !status.isAsciiMode && !status.isDisabled
        }

    private var cursorUpdateIndex = 0

    /** Last selection reported by the editor; lets stale edit jobs bail out. */
    @Volatile private var lastSelectionStart = -1
    @Volatile private var lastSelectionEnd = -1

    private val recreateInputViewPrefs: Array<PreferenceDelegate<*>> = arrayOf(
        prefs.keyboard.expandKeypressArea,
        prefs.keyboard.hideKeySymbol,
        prefs.keyboard.hideKeyHint,
        prefs.keyboard.hideInputBar,
        prefs.keyboard.showFooterBar,
        prefs.advanced.ignoreSystemGestureInsets,
    )

    /**
     * 「空格分割比例」不走换树（[replaceInputView]），改的是按键几何。
     *
     * 换树这条路径依赖 `InputMethodService.setInputView()` 把新视图挂回窗口：它只替换服务
     * 持有的字段，正在显示的那棵树还是旧的，于是「改完比例看不出变化、force-stop 一次才
     * 生效」。这里改成对当前存活的那棵树就地重铺：清掉键盘缓存，按新缝宽重建按键，再让
     * 面板的缺口/宽度重算一次。下一帧就是新比例，不需要杀进程。
     */
    @Keep
    private val onSplitSpacePercentChangeListener =
        PreferenceDelegate.OnChangeListener<Int> { _, _ ->
            ContextCompat.getMainExecutor(this).execute {
                inputView?.onSplitSpacePercentChanged()
            }
        }

    /**
     * 「键盘布局」从设置页改了：在屏的这块键盘立刻换板面。
     *
     * 布局偏好住在 `smart_input`（[com.liyu.ime.smart.SmartInputPrefs.layout]），不在
     * `AppPrefs` 那套 [PreferenceDelegate] 里，所以单独监听存储：设置页无论从哪个入口写它
     * （设置 › 布局、九宫格设置 › 使用九宫格、输入页的切换布局按钮）都会走到这里。
     * 回调可能来自写偏好线程，统一回主线程再动视图。
     */
    @Keep
    private val onSmartInputPreferenceChanged =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != com.liyu.ime.smart.SmartInputPrefs.KEY_LAYOUT) return@OnSharedPreferenceChangeListener
            ContextCompat.getMainExecutor(this).execute {
                Timber.d("smart layout preference changed, applying to the live board")
                inputView?.applyKeyboardLayoutPref()
            }
        }

    private val themeScope: ThemeScope?
        get() = ColorManager.currentScope()

    @Keep
    private val recreateInputViewListener =
        PreferenceDelegate.OnChangeListener<Any> { _, _ ->
            themeScope?.let { replaceInputView(it) }
        }

    @Keep
    private val recreateCandidatesViewListener =
        PreferenceDelegateProvider.OnChangeListener {
            themeScope?.let { replaceCandidateView(it) }
        }

    @Keep
    private val onThemeChangeListener =
        ThemeManager.OnThemeChangeListener {
            themeScope?.let { replaceInputViews(it) }
        }

    @Keep
    private val onColorChangeListener =
        ColorManager.OnColorChangeListener {
            ContextCompat.getMainExecutor(this).execute {
                // A scheme-only change restyles the tree in place; theme
                // switches rebuild it through onThemeChangeListener.
                val scope = themeScope ?: return@execute
                inputView?.refreshColors()
                candidatesView?.refreshColors()
                window.window?.let {
                    navBarManager.evaluate(it, inputDeviceManager.useVirtualKeyboard, scope.colors)
                }
            }
        }

    private fun postJob(
        scope: CoroutineScope,
        onUnstarted: (() -> Unit)?,
        block: suspend () -> Unit,
    ): Job {
        val started = onUnstarted?.let { java.util.concurrent.atomic.AtomicBoolean(false) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            started?.set(true)
            block()
        }
        if (onUnstarted != null && started != null) {
            job.invokeOnCompletion {
                if (!started.get()) onUnstarted()
            }
        }
        if (jobs.trySend(job).isFailure) job.cancel()
        return job
    }

    /**
     * Post a rime operation to [jobs] to be executed
     *
     * Unlike `rime.runOnReady` or `rime.launchOnReady` where
     * subsequent operations can start if the prior operation is not finished (suspended),
     * [postRimeJob] ensures that operations are executed sequentially.
     */
    fun postRimeJob(block: suspend RimeApi.() -> Unit): Job = enqueueTypingJob(null, null, block = block)

    /** Read the engine after earlier input without changing the candidate frame or preedit. */
    internal fun postReadOnlyRimeJob(block: suspend RimeApi.() -> Unit): Job = synchronized(typingQueueLock) {
        pendingPinyinBatch = null
        postJob(rime.lifecycleScope, null) { rime.runOnReady(block) }
    }

    /** Keyboard jobs belong to the editor that queued them; settings jobs do not. */
    fun postEditorJob(previewLetter: Char? = null, block: suspend RimeApi.() -> Unit): Job {
        val sessionId = inputSessionId
        return enqueueTypingJob(previewLetter, sessionId) {
            if (sessionId == inputSessionId) block()
        }
    }

    /** Join a queued batch only while no intervening action has fenced it. */
    internal fun postPinyinLetter(letter: Char, alternate: Char? = null, edgeCost: Int = 0) {
        val edgeAlternate = alternate?.takeIf { it in 'a'..'z' && it != letter }
        // 0 = no evidence. Only meaningful together with an alternate, and the
        // native side ignores anything outside 0..100 anyway (a new app with an
        // old library degrades to "no evidence", it does not fail).
        val cost = if (edgeAlternate == null) 0 else edgeCost.coerceIn(0, 100)
        synchronized(typingQueueLock) {
            if (!previewSurfaceActive || RimeDaemon.isModelReloading.value) {
                postEditorJob { processKey(letter.code) }
                return
            }
            val session = inputSessionId
            val previewToken = typingPreview.accept(session, letter)
            val token = previewToken ?: typingPreview.barrier(session)
            val queued = pendingPinyinBatch?.takeIf {
                edgeAlternate == null && previewToken != null && it.editor == session && it.letters.length < Rime.PINYIN_BATCH_LIMIT
            }
            if (queued != null) {
                queued.letters.append(letter)
                queued.tokens.add(token)
            } else {
                val batch = PinyinBatch(session, edgeAlternate, cost)
                batch.letters.append(letter)
                batch.tokens.add(token)
                pendingPinyinBatch = batch.takeIf { previewToken != null && edgeAlternate == null }
                postJob(rime.lifecycleScope, {
                    val tokens = synchronized(typingQueueLock) {
                        if (pendingPinyinBatch === batch) pendingPinyinBatch = null
                        batch.tokens.toList()
                    }
                    Rime.enqueueEditorAction { abandonTypingPreview(tokens) }
                }) {
                    val (letters, tokens) = synchronized(typingQueueLock) {
                        if (pendingPinyinBatch === batch) pendingPinyinBatch = null
                        batch.letters.toString() to batch.tokens.toList()
                    }
                    var snapshot: TypingInputSnapshot? = null
                    try {
                        rime.runOnReady {
                            if (batch.editor == inputSessionId) {
                                val alternate = batch.edgeAlternate
                                snapshot = if (alternate == null) processPinyinLetters(letters)
                                else processPinyinLetterWithEdgeCost(letters.single(), alternate, batch.edgeCost)
                            }
                        }
                    } finally {
                        Rime.enqueueEditorAction { confirmTypingPreview(tokens, snapshot) }
                    }
                }
            }
        }
        publishTypingPreview()
    }

    private fun enqueueTypingJob(
        previewLetter: Char?,
        expectedEditor: Long?,
        invalidateCandidateFrame: Boolean = true,
        block: suspend RimeApi.() -> Unit,
    ): Job {
        val job = synchronized(typingQueueLock) {
            pendingPinyinBatch = null
            val session = inputSessionId
            val enabled = previewSurfaceActive && !RimeDaemon.isModelReloading.value &&
                (expectedEditor == null || expectedEditor == session)
            val letter = if (enabled && previewLetter != null) typingPreview.accept(session, previewLetter) else null
            val token = if (enabled) letter ?: typingPreview.barrier(session) else null
            val onUnstarted = token?.let { ticket ->
                { Rime.enqueueEditorAction { abandonTypingPreview(listOf(ticket)) } }
            }
            postJob(rime.lifecycleScope, onUnstarted) {
                var snapshot: TypingInputSnapshot? = null
                try {
                    rime.runOnReady {
                        if (invalidateCandidateFrame) invalidatePinyinCandidateFrame()
                        if (letter != null) {
                            // Every key runs the unchanged native job. The following read
                            // runs before another native dispatcher task can replace it.
                            snapshot = typingInputSnapshot(block)
                        } else {
                            block()
                            if (token != null && session == inputSessionId && previewSurfaceActive) {
                                snapshot = typingInputSnapshot()
                            }
                        }
                    }
                } finally {
                    if (token != null) Rime.enqueueEditorAction { confirmTypingPreview(listOf(token), snapshot) }
                }
            }
        }
        publishTypingPreview()
        return job
    }

    private fun abandonTypingPreview(tokens: List<TypingToken>) {
        val changed = synchronized(typingQueueLock) {
            tokens.map(typingPreview::abandon).any { it }
        }
        if (changed) publishTypingPreview()
    }

    private fun confirmTypingPreview(tokens: List<TypingToken>, snapshot: TypingInputSnapshot?) {
        val applied = synchronized(typingQueueLock) {
            var changed = false
            tokens.forEachIndexed { index, token ->
                val input = if (index == tokens.lastIndex) snapshot?.input else null
                if (typingPreview.confirm(token, input)) changed = true
            }
            changed
        }
        if (applied) {
            val latest = snapshot?.let { acknowledged ->
                rime.run {
                    if (compositionCached === acknowledged.composition) acknowledged.composition else compositionCached
                }
            }
            publishTypingPreview(latest)
        }
    }

    private fun publishTypingPreview(native: CompositionProto? = null) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            lifecycleScope.launch { publishTypingPreview() }
            return
        }
        val text = synchronized(typingQueueLock) { typingPreview.text() }
        val usePopup = inputDeviceManager.useCandidatesView
        inputView?.showTypingPreview(text.takeUnless { usePopup }, native)
        candidatesView?.showTypingPreview(text.takeIf { usePopup }, native)
    }

    private fun resetTypingPreview() {
        synchronized(typingQueueLock) {
            pendingPinyinBatch = null
            typingPreview.reset(inputSessionId)
        }
        publishTypingPreview()
    }

    private fun setTypingPreviewSurface(useVirtualKeyboard: Boolean) {
        val active = startedInputView && useVirtualKeyboard &&
            !com.liyu.ime.smart.OfflinePrivacyPolicy.sensitiveEditor
        if (previewSurfaceActive != active) {
            previewSurfaceActive = active
            resetTypingPreview()
        }
    }

    /** A control path that already ran outside the Rime queue still invalidates provisional display. */
    fun typingPreviewControl() {
        if (previewSurfaceActive) postRimeJob { }
    }

    internal fun candidateActionAvailable(expected: CandidateContext?): Boolean =
        acceptsCurrentEditorDisplay && (expected == null ||
            rime.run { expected.matches(compositionCached, schemaCached.schemaId) })

    internal fun postCandidateAction(expected: CandidateContext?, block: suspend RimeApi.() -> Unit) {
        if (!candidateActionAvailable(expected)) return
        postEditorJob {
            if (expected == null || expected.matches(compositionCached, schemaCached.schemaId)) block()
        }
    }

    internal fun postCandidateSelection(selection: CandidateSelection) {
        com.liyu.ime.smart.TypingBlackBox.noteCandidateSelected(selection.index, selection.text)
        postDisplayedCandidateAction { selectDisplayedCandidate(selection) }
    }

    internal fun postCandidatePage(backward: Boolean, expected: CandidateContext?) {
        postDisplayedCandidateAction { pageDisplayedCandidates(backward, expected) }
    }

    private fun postDisplayedCandidateAction(block: suspend RimeApi.() -> Unit) {
        if (!acceptsCurrentEditorDisplay) return
        val session = inputSessionId
        enqueueTypingJob(null, session, invalidateCandidateFrame = false) {
            if (session == inputSessionId) block()
        }
    }

    fun selectCandidateByMenuIndex(index: Int) {
        if (!candidateActionAvailable(null)) return
        val expected = rime.run { CandidateContext(compositionCached, schemaCached.schemaId) }
        postCandidateAction(expected) { selectCandidateOnCurrentPageIfCurrent(index, expected) }
    }

    private fun invalidateEditorSession(): Long {
        acceptEditorMessages = false
        cursorUpdateIndex += 1
        val session = synchronized(typingQueueLock) {
            pendingPinyinBatch = null
            (++inputSessionId).also { typingPreview.reset(it) }
        }
        inputView?.clearTypingEditorDisplay()
        candidatesView?.clearTypingEditorDisplay()
        publishTypingPreview()
        return session
    }

    private fun beginEditorSession() {
        val sessionId = invalidateEditorSession()
        postRimeJob {
            clearComposition()
            // The acknowledgement follows all older native responses in the
            // same stream. Merely checking the editor when a job starts cannot
            // identify responses already buffered before the editor changed.
            com.liyu.core.Rime.acknowledgeEditorSession(sessionId)
        }
    }

    private suspend fun updateRimeOption(api: RimeApi) {
        try {
            api.setRuntimeOption("soft_cursor", prefs.keyboard.useSoftCursor.getValue()) // 軟光標
        } catch (e: Exception) {
            Timber.e(e)
        }
    }

    private fun registerReceiver() {
        val intentFilter =
            IntentFilter().apply {
                addAction(RimeIntentReceiver.ACTION_DEPLOY)
                addAction(RimeIntentReceiver.ACTION_SYNC_USER_DATA)
            }
        ContextCompat.registerReceiver(
            this,
            rimeIntentReceiver,
            intentFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    @Keep
    private val clipboardNumberMemoryListener =
        com.liyu.data.db.ClipboardHelper.OnClipboardUpdateListener { bean ->
            val text = bean.text
            if (!text.isNullOrEmpty()) {
                postRimeJob {
                    com.liyu.ime.smart.NumberMemoryBridge.remember(this, text, true)
                }
            }
        }

    /**
     * 输入法窗口必须用透明主题。
     *
     * [InputMethodService] 在 `onCreate` 里用 `setTheme(系统对话框主题)` 覆盖清单里的
     * `android:theme`，所以那个属性对输入窗口不起作用；从 `setTheme` 这里强制换成
     * `Theme.TrimeIme`（`windowBackground` / `colorBackground` 全透明 +
     * `windowIsTranslucent=true`），窗口表面才带 alpha。
     *
     * 悬浮面板左右/下方那一块「白色遮罩」就是系统对话框主题的不透明 `windowBackground`：
     * 输入窗口是整屏的，面板只占其中一块，底色不透明就会把面板以外的区域涂成白色。
     */
    override fun setTheme(resid: Int) {
        super.setTheme(com.liyu.ime.R.style.Theme_TrimeIme)
    }

    override fun onCreate() {
        PinyinTouchCalibration.preload(this)
        // 英文词索引在这里就开始读：比输入视图创建早一步，冷启动时用户敲到第三个字母
        // 之前通常已经装好（装载本身是后台线程，失败即空索引，不影响打字）。
        com.liyu.ime.smart.EnglishWordRegistry.ensureLoaded()
        val smartPrefs = com.liyu.ime.smart.SmartInputPrefs(this)
        // 快速打字追踪与全链路诊断黑匣子在进程启动时按偏好同步（Debug 构建下默认全部开启）。
        com.liyu.ime.smart.FastTypeTrace.setEnabled(smartPrefs.fastTypeTrace)
        com.liyu.ime.smart.TypingBlackBox.syncFromPrefs(this)
        rime = RimeDaemon.createSession(javaClass.name)
        com.liyu.data.db.ClipboardHelper.addOnUpdateListener(clipboardNumberMemoryListener)
        lifecycleScope.launch {
            jobs.consumeEach { it.join() }
        }
        lifecycleScope.launch {
            rime.run { messageFlow }.collect {
                handleRimeMessage(it)
            }
        }
        lifecycleScope.launch {
            RimeDaemon.isModelReloading.collect { reloading ->
                if (reloading) resetTypingPreview() else typingPreviewControl()
            }
        }
        recreateInputViewPrefs.forEach {
            it.registerOnChangeListener(recreateInputViewListener)
        }
        prefs.keyboard.splitSpacePercent.registerOnChangeListener(onSplitSpacePercentChangeListener)
        // 布局偏好在 smart_input 里，不走 PreferenceDelegate：直接监听存储（见上面的监听器说明）。
        getSharedPreferences(com.liyu.ime.smart.SmartInputPrefs.STORE, MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(onSmartInputPreferenceChanged)
        prefs.candidates.registerOnChangeListener(recreateCandidatesViewListener)
        // ensure theme and color managers are initialized after rime is ready
        lifecycleScope.launch {
            rime.runOnReady {
                ThemeManager.init(resources.configuration)
                ThemeManager.addOnChangedListener(onThemeChangeListener)
                ColorManager.addOnChangedListener(onColorChangeListener)
                // The framework may request the view before the first theme finishes loading.
                // That request returns null, so explicitly finish the deferred creation here.
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (deferredInputView && inputView == null && ::contentView.isInitialized &&
                        lifecycle.currentState != androidx.lifecycle.Lifecycle.State.DESTROYED && currentInputEditorInfo != null
                    ) {
                        themeScope?.let {
                            deferredInputView = false
                            replaceInputViews(it)
                            if (startedInputView && inputDeviceManager.useVirtualKeyboard) {
                                currentInputEditorInfo?.let { info -> inputView?.startInput(info, inputViewRestarting) }
                            }
                        }
                    }
                }
            }
        }
        InputFeedbackManager.init(this)
        registerReceiver()
        super.onCreate()
        Timber.d("onCreate")
        decorView = window.window!!.decorView
        contentView = decorView.findViewById(android.R.id.content)
        // 输入窗口是整屏的，面板只占其中一块。窗口表面必须是 translucent（带 alpha）的，
        // 否则「透明」的窗口底色会被合成成黑色；这也是 Theme.TrimeIme 里 windowIsTranslucent
        // 的运行期等价手段——InputMethodService 会用自己的系统主题重建窗口，清单里的
        // android:theme 对窗口不起作用。
        // 透明主题之外再补一层：窗口表面必须带 alpha（transparent 才会真的透明，
        // 否则透明背景会被合成为黑色），DecorView 上那层 `windowBackground` 也要清掉。
        window.window?.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        window.window?.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT),
        )
        decorView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        contentView?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        com.liyu.ime.smart.FluencyMetrics.processStartUptime = android.os.SystemClock.uptimeMillis()
        lastKnownConfig = Configuration(resources.configuration)
    }

    private fun handleRimeMessage(it: RimeMessage<*>) {
        // The first message of any kind proves the engine session is answering: that is the
        // 「引擎就绪」 moment the fluency report wants, measured from service creation.
        com.liyu.ime.smart.FluencyMetrics.noteEngineReady()
        if (it is RimeMessage.EditorActionMessage) {
            it.data()
            return
        }
        if (it is RimeMessage.EditorSessionMessage) {
            if (it.data == inputSessionId) {
                acceptEditorMessages = true
            } else {
                // A stale acknowledgement means the editor moved on before the native engine
                // answered. Without this line a dropped ack is invisible and the keyboard only
                // shows preedit: every later commit is filtered out by the gate below.
                Timber.d("dropped stale editor-session ack id=${it.data} current=$inputSessionId")
            }
            return
        }
        if (!acceptEditorMessages && (it is RimeMessage.CommitTextMessage ||
            it is RimeMessage.KeyMessage || it is RimeMessage.InlinePreeditMessage)) {
            // The first filtered commit is what the user notices as "typed text never leaves the
            // candidate bar", so name the message type and the session once per occurrence.
            Timber.w("editor messages gated: ${it::class.simpleName} id=$inputSessionId")
            return
        }
        when (it) {
            is RimeMessage.SchemaMessage -> postRimeJob {
                setRuntimeOption("smart_sensitive_input", com.liyu.ime.smart.OfflinePrivacyPolicy.sensitiveEditor)
                // 切方案后重推数字记忆的开关与限额，否则新方案拿的是默认值（关闭）。
                com.liyu.ime.smart.NumberMemoryBridge.configure(this)
            }
            is RimeMessage.CommitTextMessage -> {
                val committed = it.data.text
                if (!committed.isNullOrEmpty()) {
                    commitText(committed)
                    postRimeJob {
                        com.liyu.ime.smart.NumberMemoryBridge.remember(this, committed, false)
                    }
                }
            }

            is RimeMessage.InlinePreeditMessage -> {
                updateComposingText(it.data)
            }

            is RimeMessage.KeyMessage ->
                it.data.let msg@{
                    if (it.isVirtual) {
                        when (it.value.value) {
                            RimeKeyMapping.RimeKey_Return ->
                                if (it.modifiers.isReturnChord()) {
                                    sendDownUpKeyEvent(
                                        it.value.keyCode,
                                        it.modifiers.metaState or meta(
                                            alt = it.modifiers.alt,
                                            shift = it.modifiers.shift,
                                            ctrl = it.modifiers.ctrl,
                                            meta = it.modifiers.meta,
                                        ),
                                    )
                                } else {
                                    handleReturnKey()
                                }

                            else -> {
                                val keyCode = it.value.keyCode
                                if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                                    // recognized keyCode
                                    sendDownUpKeyEvent(
                                        keyCode,
                                        it.modifiers.metaState or meta(
                                            alt = it.modifiers.alt,
                                            shift = it.modifiers.shift,
                                            ctrl = it.modifiers.ctrl,
                                            meta = it.modifiers.meta,
                                        ),
                                    )
                                    if (it.modifiers.ctrl && keyCode == KeyEvent.KEYCODE_C) clearTextSelection()
                                } else {
                                    val value = it.value.value
                                    // Rime 侧「没有字符」的键（VoidSymbol = 0xFFFFFF）会走到这里：
                                    // 它既没有 Android keyCode，也不是合法码点，直接
                                    // Character.toString() 会抛 IllegalArgumentException，被 catch
                                    // 成一条 W 级「Unhandled Virtual KeyEvent」告警。这类键本来就没有
                                    // 可上屏的内容，丢掉即可——与硬件键路径跳过 VoidSymbol 的策略一致。
                                    if (value > 0 && Character.isValidCodePoint(value)) {
                                        runCatching {
                                            commitText(Character.toString(value))
                                        }.getOrElse { t -> Timber.w(t, "Unhandled Virtual KeyEvent: $it") }
                                    } else {
                                        Timber.d("Dropped virtual key without a character: $it")
                                    }
                                }
                            }
                        }
                    } else {
                        val keyCode = it.value.keyCode
                        if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                            // recognized keyCode
                            val eventTime = SystemClock.uptimeMillis()
                            if (it.modifiers.release) {
                                sendUpKeyEvent(eventTime, keyCode, it.modifiers.metaState)
                            } else {
                                sendDownKeyEvent(eventTime, keyCode, it.modifiers.metaState)
                            }
                        } else {
                            if (!it.modifiers.release && it.value.value > 0) {
                                runCatching {
                                    commitText(Character.toString(it.value.value))
                                }.getOrElse { t -> Timber.w(t, "Unhandled Rime KeyEvent: $it") }
                            } else {
                                Timber.w("Unhandled Rime KeyEvent: $it")
                            }
                        }
                    }
                }

            is RimeMessage.OptionMessage -> {
                if (it.data.option == "ascii_mode") typingPreviewControl()
            }

            is RimeMessage.DeployMessage -> {
                if (it.data == RimeMessage.DeployMessage.State.Start) resetTypingPreview()
                else typingPreviewControl()
                if (it.data == RimeMessage.DeployMessage.State.Success) {
                    // The deployment may have refreshed the current theme's artifact.
                    val themeId = ThemeManager.prefs.selectedTheme.getValue()
                    lifecycleScope.launch { ThemeManager.selectTheme(themeId) }
                }
            }

            else -> {}
        }
    }

    /**
     * 重建输入视图，并保证新树**真正挂回可见容器**。
     *
     * 上一轮结论：`replaceInputView` 只调 `setInputView(新视图)`，屏上的树却还是旧的，所以
     * 「换主题、底部功能栏、按键符号、系统手势 inset」这些走 `recreateInputViewPrefs` 的项
     * 在键盘已显示时不生效（同仓库 `replaceCandidateView` 一直手工 remove/add，就是这个原因）。
     * 核对 AOSP（API 35）`InputMethodService.setInputView` 是 `mInputFrame.removeAllViews()` +
     * `addView()`，理论上会挂载，但两轮实测（「空格分割比例」与这批设置项）都表现为屏上不动，
     * 所以这里不再依赖框架：新树自己挂回旧树所在的容器，与 `replaceCandidateView` 同一条路。
     *
     * 成功判据是「新树有父容器」，不是「调过 setInputView」；挂不上就把旧树放回去、字段回滚，
     * 绝不留下空白键盘。
     */
    private fun replaceInputView(scope: ThemeScope): InputView {
        lastReferenceHeight = com.liyu.ime.smart.SmartInputPrefs(this).referenceKeyboardHeight
        val previous = inputView
        // 旧树此刻挂在哪一格：它就是新树要回到的容器（正常情况下是框架的 inputArea）。
        val host = previous?.parent as? ViewGroup
        val hostIndex = if (host != null && previous != null) host.indexOfChild(previous) else -1
        val hostParams = previous?.layoutParams

        val newInputView = InputView(this, rime, scope)
        // 先让框架换掉它持有的字段（以及它自己那份输入框），挂载结果由下面校验。
        setInputView(newInputView)
        // 正常路径下框架已经挂好了；为 false 说明只能靠下面的手工补挂（上一轮观察到的情形）。
        val frameworkAttached = newInputView.parent != null
        val attached = attachInputView(newInputView, host, hostIndex, hostParams)
        if (attached) {
            // 双保险：旧树若还留在别处（框架没移除、或旧容器与新容器不是同一格）就撤掉。
            previous?.let { old -> (old.parent as? ViewGroup)?.removeView(old) }
            Timber.d("replaceInputView: frameworkAttached=%s host=%s", frameworkAttached, host)
        } else {
            Timber.e("replaceInputView: new input view could not be attached, keeping the previous tree")
            if (previous != null) {
                restoreInputView(previous, host, hostIndex, hostParams)
                setInputView(previous)
                inputDeviceManager.setInputView(previous)
                inputView = previous
                publishTypingPreview()
                return previous
            }
        }
        inputDeviceManager.setInputView(newInputView)
        inputView = newInputView
        publishTypingPreview()
        return newInputView
    }

    /**
     * 把新输入视图挂回旧树所在的容器；返回它最终是否有父容器。
     *
     * 框架的 `setInputView` 已经挂好时直接返回真。没挂上时按旧树的容器/位置/布局参数补挂；
     * `addView` 因参数类型或下标被拒就退回容器默认参数。旧容器已经不在当前内容树里
     * （配置变化会换掉 decorView/content）时改挂当前活的 `inputArea`，不往看不见的树上挂。
     */
    private fun attachInputView(
        view: View,
        host: ViewGroup?,
        index: Int,
        params: ViewGroup.LayoutParams?,
    ): Boolean {
        if (view.parent != null) return true
        val container = inputViewHost(host) ?: return false
        return addInputViewAt(container, view, index, params)
    }

    /** 回退用：把旧树放回它原来的容器（已经挂着就什么都不做）。 */
    private fun restoreInputView(
        view: View,
        host: ViewGroup?,
        index: Int,
        params: ViewGroup.LayoutParams?,
    ) {
        if (view.parent != null) return
        inputViewHost(host)?.let { addInputViewAt(it, view, index, params) }
    }

    /**
     * 旧容器仍在当前窗口的内容树里就用它，否则回落到活的 `inputArea`。
     *
     * 以 `window.window.decorView` 为准而不是缓存下来的 [contentView]：配置变化会重建
     * decorView，缓存的那棵树已经不在屏上了，往它上面挂视图等于挂到看不见的地方。
     */
    private fun inputViewHost(host: ViewGroup?): ViewGroup? {
        val liveContent = window?.window?.decorView?.findViewById<ViewGroup>(android.R.id.content)
        val frame = liveContent?.findViewById<ViewGroup>(android.R.id.inputArea)
        if (host != null && liveContent != null &&
            (host === frame || host === liveContent || host.isInside(liveContent))
        ) {
            return host
        }
        if (frame != null) return frame
        if (host != null) return host
        return if (::contentView.isInitialized) contentView else null
    }

    private fun ViewGroup.isInside(root: ViewGroup): Boolean {
        var current: View? = this
        while (current != null) {
            if (current === root) return true
            current = current.parent as? View
        }
        return false
    }

    private fun addInputViewAt(
        container: ViewGroup,
        view: View,
        index: Int,
        params: ViewGroup.LayoutParams?,
    ): Boolean {
        val layoutParams = params ?: FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        val added = runCatching {
            if (index in 0..container.childCount) container.addView(view, index, layoutParams)
            else container.addView(view, layoutParams)
        }.recoverCatching {
            container.addView(view, index.coerceIn(0, container.childCount))
        }.isSuccess
        if (!added) {
            Timber.e("replaceInputView: addView failed, container=$container")
            return false
        }
        // 与 setInputView 覆写同一个高度约定：输入区与输入视图都撑满。
        container.updateLayoutParams { height = ViewGroup.LayoutParams.MATCH_PARENT }
        view.updateLayoutParams { height = ViewGroup.LayoutParams.MATCH_PARENT }
        return true
    }

    private fun replaceCandidateView(scope: ThemeScope): CandidatesView {
        val newCandidatesView = CandidatesView(this, rime, scope)
        contentView.removeView(candidatesView)
        contentView.addView(newCandidatesView)
        inputDeviceManager.setCandidatesView(newCandidatesView)
        candidatesView = newCandidatesView
        publishTypingPreview()
        if (decorLocationUpdated) {
            candidatesView?.updateCursorAnchor(anchorPosition, contentSize)
        } else {
            candidatesView?.updateCursorAnchor(contentSize)
        }
        return newCandidatesView
    }

    private fun replaceInputViews(scope: ThemeScope) {
        navBarManager.evaluate(window.window!!, inputDeviceManager.useVirtualKeyboard, scope.colors)
        replaceInputView(scope)
        replaceCandidateView(scope)
        currentInputEditorInfo?.let { inputView?.updateEnterKeyLabel(it) }
    }

    override fun onDestroy() {
        previewSurfaceActive = false
        resetTypingPreview()
        InputFeedbackManager.destroy()
        inputView = null
        recreateInputViewPrefs.forEach {
            it.unregisterOnChangeListener(recreateInputViewListener)
        }
        prefs.keyboard.splitSpacePercent.unregisterOnChangeListener(onSplitSpacePercentChangeListener)
        getSharedPreferences(com.liyu.ime.smart.SmartInputPrefs.STORE, MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(onSmartInputPreferenceChanged)
        prefs.candidates.unregisterOnChangeListener(recreateCandidatesViewListener)
        ThemeManager.removeOnChangedListener(onThemeChangeListener)
        ColorManager.removeOnChangedListener(onColorChangeListener)
        super.onDestroy()
        unregisterReceiver(rimeIntentReceiver)
        RimeDaemon.destroySession(javaClass.name)
    }

    private fun handleReturnKey() {
        val info = currentInputEditorInfo
        val action = EditorEnterAction.resolve(info.inputType, info.imeOptions, info.actionId, info.actionLabel)
        if (action == null) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        } else {
            currentInputConnection.performEditorAction(action)
        }
    }

    /**
     * https://github.com/fcitx5-android/fcitx5-android/blob/fe3a618c8fd18842305d2f8ec2880fcc67ec1679/app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt#L523-#L547
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        postRimeJob { clearComposition() }
        val keyboardUiModeMask = ActivityInfo.CONFIG_KEYBOARD or
            ActivityInfo.CONFIG_KEYBOARD_HIDDEN or
            ActivityInfo.CONFIG_UI_MODE
        val diff = lastKnownConfig.diff(newConfig)
        Timber.d("onConfigurationChanged diff=$diff")
        if (diff and keyboardUiModeMask != diff) {
            super.onConfigurationChanged(newConfig)
        }
        lastKnownConfig.setTo(newConfig)
    }

    private val contentSize = floatArrayOf(0f, 0f)
    private val decorLocation = floatArrayOf(0f, 0f)
    private val decorLocationInt = intArrayOf(0, 0)
    private var decorLocationUpdated = false

    private fun updateDecorLocation() {
        contentSize[0] = contentView.width.toFloat()
        contentSize[1] =
            if (inputDeviceManager.useVirtualKeyboard) {
                inputViewLocation[1].toFloat()
            } else {
                contentView.height.toFloat()
            }
        decorView.getLocationOnScreen(decorLocationInt)
        decorLocation[0] = decorLocationInt[0].toFloat()
        decorLocation[1] = decorLocationInt[1].toFloat()
        // contentSize and decorLocation can be completely wrong,
        // when measuring right after the very first onStartInputView() of an IMS' lifecycle
        if (contentSize[0] > 0 && contentSize[1] > 0) {
            decorLocationUpdated = true
        }
    }

    private val anchorPosition = RectF()

    override fun onUpdateCursorAnchorInfo(info: CursorAnchorInfo) {
        val bounds = info.getCharacterBounds(0)
        // update anchorPosition
        if (bounds == null) {
            // composing is disabled in target app or trime settings
            // use the position of the insertion marker instead
            anchorPosition.top = info.insertionMarkerTop
            anchorPosition.left = info.insertionMarkerHorizontal
            anchorPosition.bottom = info.insertionMarkerBottom
            anchorPosition.right = info.insertionMarkerHorizontal
        } else {
            // for different writing system (e.g. right to left languages),
            // we have to calculate the correct RectF
            val horizontal = if (candidatesView?.layoutDirection == View.LAYOUT_DIRECTION_RTL) bounds.right else bounds.left
            anchorPosition.top = bounds.top
            anchorPosition.left = horizontal
            anchorPosition.bottom = bounds.bottom
            anchorPosition.right = horizontal
        }
        if (!decorLocationUpdated) {
            updateDecorLocation()
        }
        if (anchorPosition.any(Float::isNaN)) {
            candidatesView?.updateCursorAnchor(contentSize)
            return
        }
        info.matrix.mapRect(anchorPosition)
        val (dX, dY) = decorLocation
        anchorPosition.offset(-dX, -dY)
        candidatesView?.updateCursorAnchor(anchorPosition, contentSize)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(
            oldSelStart,
            oldSelEnd,
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd,
        )
        cursorUpdateIndex += 1
        lastSelectionStart = newSelStart
        lastSelectionEnd = newSelEnd
        // The editor echoes our inline composition with a collapsed caret at its end.
        // External moves/range changes must invalidate provisional display immediately.
        if ((newSelStart != oldSelStart || newSelEnd != oldSelEnd) &&
            (newSelStart != newSelEnd || candidatesStart < 0 || newSelStart != candidatesEnd || composingText.isEmpty())
        ) typingPreviewControl()
        handleExternalEditorEdit(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        handleCursorUpdate(newSelStart, newSelEnd, candidatesStart, candidatesEnd, cursorUpdateIndex)
        inputView?.updateSelection(newSelStart, newSelEnd)
    }

    /**
     * Drop a composition whose editor text was changed by the host app.
     *
     * Chat editors clear their input box after sending. With
     * `inline_preedit_mode` disabled the framework reports
     * `candidatesStart == candidatesEnd`, so [handleCursorUpdate] returns early
     * and the native composition survives. The editor is now empty while Rime
     * still holds the typed input; the schema binds `Return: commit_raw_input`,
     * so the next Return would commit that stale input back into the box.
     *
     * Detection is deliberately conservative:
     *  - only a collapsed new selection is considered; a caret that was moved as
     *    part of a range selection is left to the framework;
     *  - only a *backward* move can be external: our own commits (`commitText`)
     *    and candidate selection always move the caret forward, so normal
     *    commits cannot be mistaken for an external edit;
     *  - a jump to position 0 (empty box) is always accepted; elsewhere a large
     *    backward jump is required, which filters ordinary one-character
     *    backspace;
     *  - the rime job rechecks the editor session, the last reported selection
     *    and the composition snapshot, so a stale callback or a key that won
     *    the race cannot clear the newer composition. This extends the
     *    [cursorUpdateIndex] protection used by [handleCursorUpdate] instead of
     *    invalidating the clear on any unrelated selection callback.
     *
     * Not covered: an editor that was already empty and is cleared again does
     * not change the selection at all, so no callback is delivered. A host-side
     * "send" with an empty composer is indistinguishable from doing nothing.
     */
    private fun handleExternalEditorEdit(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
    ) {
        if (newSelStart != newSelEnd) return
        // A selection collapse or a deletion can also reduce oldSelEnd; count
        // both start and end regression and keep the larger one.
        val backward = maxOf(oldSelStart - newSelStart, oldSelEnd - newSelEnd)
        if (backward <= 0) return
        val toStart = newSelStart == 0
        val composing = isRimeComposing
        if (!toStart && (!composing || backward < EXTERNAL_EDIT_MIN_BACKWARD)) return
        Timber.d("handleExternalEditorEdit: backward jump $oldSelStart..$oldSelEnd -> $newSelStart..$newSelEnd, composing=$composing")
        inputView?.onEditorClearedExternally()
        if (!composing) return
        // Snapshot what the clear is allowed to touch. If a key job won the
        // race and grew a newer composition before this job runs, clearing
        // would eat the user's fresh input.
        val sessionId = inputSessionId
        val compositionAtDetection = if (::rime.isInitialized) rime.run { compositionCached } else null
        postRimeJob {
            if (sessionId != inputSessionId) return@postRimeJob
            if (lastSelectionStart != newSelStart || lastSelectionEnd != newSelEnd) return@postRimeJob
            if (!statusCached.isComposing) return@postRimeJob
            if (compositionAtDetection != null && rime.run { compositionCached } != compositionAtDetection) {
                Timber.d("handleExternalEditorEdit: composition moved on, keep it")
                return@postRimeJob
            }
            Timber.d("handleExternalEditorEdit: drop stale composition after external edit")
            clearComposition()
        }
    }

    private fun handleCursorUpdate(
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
        updateIndex: Int,
    ) {
        if (newSelStart != newSelEnd) return
        if (candidatesStart == candidatesEnd) return
        if (newSelStart in candidatesStart..candidatesEnd) {
            // The framework reports the composing region together with the caret, so a caret
            // at the region end is the invariant "caret at the end of the composition" state
            // (E1): no echo may move the engine caret off it.
            if (newSelStart == candidatesEnd) return
            // A caret inside the echoed region means "the user moved it inside" only when that
            // region is the composition this service is holding. A late echo from an older,
            // shorter composition used to be compared with the newer cached text, looked like
            // an inner caret, and then pinned the Rime caret inside the input; every candidate
            // path that requires caret_pos == length switches off and the strip falls back to
            // the literal whole-input page (E2/I3).
            val echoedLength = candidatesEnd - candidatesStart
            if (echoedLength != composingText.length) {
                Timber.d("handleCursorUpdate: drop echo region=$echoedLength cached=${composingText.length}")
                return
            }
            val position = newSelStart - candidatesStart
            // A late echo from before the newest key can report an older cursor while
            // newer key jobs are already queued. Snapshot the composition and the cached
            // composing text at detection time and drop the move when either moved on.
            // Without this one stale selection pins the Rime caret inside the input, and
            // every candidate path that requires caret_pos == length switches off.
            val compositionAtDetection = if (::rime.isInitialized) rime.run { compositionCached } else null
            val composingAtDetection = composingText
            postRimeJob {
                if (updateIndex != cursorUpdateIndex) return@postRimeJob
                if (composingText != composingAtDetection) return@postRimeJob
                if (compositionAtDetection != null && compositionCached != compositionAtDetection) return@postRimeJob
                Timber.d("handleCursorUpdate: move rime cursor to $position")
                moveCursorPos(position)
            }
        } else {
            postRimeJob {
                // The editor can report an older cursor while newer key jobs
                // are already queued. Do not let that stale callback clear
                // the composition produced by those subsequent keys.
                if (updateIndex != cursorUpdateIndex) return@postRimeJob
                Timber.d("handleCursorUpdate: clear composition")
                clearComposition()
            }
        }
    }

    private val inputViewLocation = intArrayOf(0, 0)

    override fun onComputeInsets(outInsets: Insets) {
        // 悬浮形态必须**零 inset 覆盖**：面板是浮在 app 上面的一块，不是「把 app 顶上去」。
        //
        // 实测（2026-12-06，模拟器 + Redmi K80 双端）：`contentTopInsets = 0` 并不会让系统
        // 「不推 app」，反而把 ime inset 框记成**整条输入窗口**（窗口 frame 顶到屏底）——
        // 任何按 ime bottom 调整布局的宿主（adjustResize）都会把内容推到屏幕之外，
        // 表现为「宿主界面变成一块白底」（BUG-01 的白色遮罩、BUG-04 的页面卡死）。
        // 正确的「不推 app」是上报**空 inset 框**：把两个 top 都推到窗口底边，
        // 系统算出的 ime inset 高度为 0，宿主布局一动不动；面板照样浮在 app 上面，
        // 面板以外的触摸仍由下方的 touchableRegion 穿透。
        val floatingBounds = inputView?.floatingPanelBounds()
        if (floatingBounds != null) {
            // contentTopInsets 是「IME 内容上沿在窗口坐标里的 y」。取窗口自身高度
            // （decorView 还没量到时退回屏幕高）等于把 inset 框压成零高：
            // 系统派给宿主的 ime inset 为空，悬浮面板对宿主布局完全不可见。
            // visibleTopInsets 必须保持 0：它决定 IME 窗口自身的可视框，触摸区会被
            // 系统裁剪到这个框里——同样改成窗口高度会把面板矩形裁空，
            // 键盘整块点不动（实测 2026-12-06）。
            val windowBottom = decorView
                .takeIf { it.height > 0 }?.height
                ?: resources.displayMetrics.heightPixels
            outInsets.apply {
                contentTopInsets = windowBottom
                visibleTopInsets = 0
                touchableInsets = Insets.TOUCHABLE_INSETS_REGION
                touchableRegion.set(
                    floatingBounds.left,
                    floatingBounds.top,
                    floatingBounds.right,
                    floatingBounds.bottom,
                )
            }
            return
        }
        if (inputDeviceManager.useVirtualKeyboard) {
            inputView?.keyboardView?.getLocationInWindow(inputViewLocation)
            // 悬浮形态把面板整体拖走后，面板顶边在屏幕上移动，但 getLocationInWindow 不含
            // 平移量；不把它算进去，系统会把「键盘上沿」记在拖动前的位置，上方露出一条空白。
            val top = inputViewLocation[1] + (inputView?.keyboardTranslationY()?.toInt() ?: 0)
            outInsets.apply {
                contentTopInsets = top
                visibleTopInsets = top
                touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
            }
        } else {
            val n = decorView.findViewById<View>(android.R.id.navigationBarBackground)?.height ?: 0
            val h = decorView.height - n
            outInsets.apply {
                contentTopInsets = h
                visibleTopInsets = h
                touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
            }
        }
    }

    /**
     * 请求系统重新计算一次输入法可视区域与触摸区。
     *
     * 面板高度或位置改过之后，`visibleTopInsets` 必须跟着更新：输入窗口是全屏的，系统按
     * 上沿把应用让开，上沿变了却不上报，屏幕上方就会留一条透明空白（横屏调高键盘高度、
     * 悬浮面板上下拖动都会触发）。重新下发一次窗口尺寸是最稳的触发方式。
     *
     * 还必须补一个 view 级 `requestLayout()`：悬浮拖动只改了面板的 translation，窗口
     * LayoutParams 没变，`setLayout` 传同样的值不会让 ViewRootImpl 重新走 relayout，
     * `onComputeInsets`（含 touchableRegion）就不会重算——真机实测拖动后面板在新位置
     * 点不动（触摸区还停在拖动前的矩形）。requestLayout 把 traversal 排上，
     * relayout 时系统会重新取一遍我们上报的 inset 与触摸区。
     */
    fun requestInsetsRefresh() {
        val win = window?.window ?: return
        win.decorView.post {
            runCatching {
                win.decorView.requestLayout()
                win.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        }
    }

    // always show InputView since we delegate CandidatesView's visibility to it
    @SuppressLint("MissingSuperCall")
    override fun onEvaluateInputViewShown() = true

    fun superEvaluateInputViewShown() = super.onEvaluateInputViewShown()

    override fun onCreateInputView(): View? {
        Timber.d("onCreateInputView")
        val scope = themeScope
        if (scope == null) {
            deferredInputView = true
            Timber.w("ThemeScope is not ready yet; deferring input view creation")
            return null
        }
        deferredInputView = false
        replaceInputViews(scope)
        // We will call `setInputView` by ourselves. This is fine.
        return null
    }

    override fun setInputView(view: View) {
        super.setInputView(view)
        val inputArea = contentView.findViewById<FrameLayout>(android.R.id.inputArea)
        inputArea.updateLayoutParams<ViewGroup.LayoutParams> {
            height = ViewGroup.LayoutParams.MATCH_PARENT
        }
        view.updateLayoutParams<ViewGroup.LayoutParams> {
            height = ViewGroup.LayoutParams.MATCH_PARENT
        }
    }

    override fun onConfigureWindow(
        win: Window,
        isFullscreen: Boolean,
        isCandidatesOnly: Boolean,
    ) {
        win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // 输入窗口是全屏的，面板本身只占其中一块：窗口底色必须完全透明，否则悬浮面板
        // 左右/下方（以及面板底边那 90dp 空隙）会被窗口底色盖住，看起来像「一块白色遮罩」。
        win.setBackgroundDrawableResource(android.R.color.transparent)
    }

    /**
     * Starts the handshake that lets the engine's messages reach the editor again.
     *
     * The engine acknowledges a session asynchronously by echoing its id back. Opening a **second**
     * session before that echo arrives makes the first echo stale: it is dropped, the newer id is
     * never acknowledged, and [acceptEditorMessages] stays false — the keyboard then only ever
     * shows preedit because every commit and every candidate update is filtered out. That is why
     * [onStartInputView] below deliberately does **not** open a session of its own: Android calls
     * it right after [onStartInput] for the same editor, and one session per editor start is what
     * the handshake expects.
     */
    override fun onStartInput(
        attribute: EditorInfo,
        restarting: Boolean,
    ) {
        previewSurfaceActive = false
        beginEditorSession()
        composingText = ""
        // 连续上屏台账只属于一个编辑器会话：换了编辑器就不再有「本次连续上屏」。
        com.liyu.ime.smart.CommitSegmentRecord.clear()
        // 纠错反馈学习的「上屏归属」也只属于一个编辑器会话：换输入框后上一帧的候选已经
        // 不在屏上，再拿它给上屏算账就是猜（宁可不记）。
        com.liyu.ime.candidates.CorrectionFeedbackRuntime.resetFrame()
        Timber.d("onStartInput: restarting=$restarting")
        com.liyu.ime.smart.OfflinePrivacyPolicy.updateEditor(attribute.inputType, attribute.imeOptions)
        val sensitive = com.liyu.ime.smart.OfflinePrivacyPolicy.sensitiveEditor
        val isNullType = attribute.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL
        val resetCorrectionContext =
            correctionContextAppSwitch.observe(attribute.packageName)
        postRimeJob {
            if (resetCorrectionContext) {
                setRuntimeOption("experimental_correction_context_reset", true)
            }
            setRuntimeOption("smart_sensitive_input", sensitive)
            if (restarting) {
                // when input restarts in the same editor, clear previous composition
                clearComposition()
            }
            setNullInputType(isNullType)
        }
    }

    private val inlineSuggestions by prefs.general.inlineSuggestions

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        if (!inlineSuggestions || !inputDeviceManager.useVirtualKeyboard) return null
        val colors = themeScope?.colors ?: return null
        return InlineSuggestions.createRequest(this, colors)
    }

    @SuppressLint("NewApi")
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (!inputDeviceManager.useVirtualKeyboard) return false
        return inputView?.handleInlineSuggestions(response) == true
    }

    override fun onStartInputView(
        attribute: EditorInfo,
        restarting: Boolean,
    ) {
        // No beginEditorSession() here. onStartInput() already opened one for this same editor,
        // and a second id would make the engine's acknowledgement of the first one stale, which
        // silently stops every commit from reaching the field. See onStartInput's comment.
        Timber.d("onStartInputView: restarting=$restarting")
        startedInputView = true
        inputViewRestarting = restarting
        val resetCorrectionContext =
            correctionContextAppSwitch.observe(attribute.packageName)
        if (inputView == null && ::contentView.isInitialized) {
            themeScope?.let { deferredInputView = false; replaceInputViews(it) }
        }
        InputFeedbackManager.startInput()
        postRimeJob {
            if (resetCorrectionContext) {
                setRuntimeOption("experimental_correction_context_reset", true)
            }
            updateRimeOption(this)
            com.liyu.ime.smart.NumberMemoryBridge.configure(this)
            setRuntimeOption("smart_sensitive_input", com.liyu.ime.smart.OfflinePrivacyPolicy.isSensitive(attribute.inputType, attribute.imeOptions))
        }
        val (useVirtualKeyboard, useCandidatesView) =
            inputDeviceManager.evaluateOnStartInputView(attribute, this)
        setTypingPreviewSurface(useVirtualKeyboard)
        typingPreviewControl()
        if (useVirtualKeyboard) {
            inputView?.startInput(attribute, restarting)
            com.liyu.data.db.ClipboardHelper.refreshCurrentClip()
        }
        if (useCandidatesView) {
            if (currentInputConnection?.monitorCursorAnchor() != true) {
                if (!decorLocationUpdated) {
                    updateDecorLocation()
                }
                // anchor CandidatesView to bottom-left corner in case InputConnection does not
                // support monitoring CursorAnchorInfo
                candidatesView?.updateCursorAnchor(contentSize)
            }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        previewSurfaceActive = false
        val sessionId = invalidateEditorSession()
        Timber.d("onFinishInputView: finishingInput=$finishingInput")
        startedInputView = false
        decorLocationUpdated = false
        inputView?.onKeyboardHidden()
        inputView?.dismissCandidateActionMenu()
        candidatesView?.dismissCandidateActionMenu()
        inputDeviceManager.onFinishInputView()
        currentInputConnection?.apply {
            finishComposingText()
            monitorCursorAnchor(false)
        }
        composingText = ""
        postRimeJob {
            clearComposition()
            // Hiding the soft keyboard keeps the editor available to hardware keys.
            if (!finishingInput) com.liyu.core.Rime.acknowledgeEditorSession(sessionId)
        }
        InputFeedbackManager.finishInput()
    }

    override fun onFinishInput() {
        previewSurfaceActive = false
        invalidateEditorSession()
        com.liyu.ime.smart.CommitSegmentRecord.clear()
        // 编辑器结束：敏感判定当场失效，提示条与各处 gate 立刻回到普通输入。
        com.liyu.ime.smart.OfflinePrivacyPolicy.finishEditor()
        inputView?.onSensitiveInputChanged()
        super.onFinishInput()
    }

    override fun onWindowHidden() {
        previewSurfaceActive = false
        resetTypingPreview()
        super.onWindowHidden()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        setTypingPreviewSurface(inputDeviceManager.useVirtualKeyboard)
        val smartPrefs = com.liyu.ime.smart.SmartInputPrefs(this)
        com.liyu.ime.smart.FastTypeTrace.setEnabled(smartPrefs.fastTypeTrace)
        com.liyu.ime.smart.TypingBlackBox.syncFromPrefs(this)
        inputView?.refreshDiagnosticControls()
        if (lastReferenceHeight != smartPrefs.referenceKeyboardHeight && inputView != null) {
            themeScope?.takeIf { it.theme.isIosStyle }?.let { scope ->
                replaceInputViews(scope)
                currentInputEditorInfo?.let { inputView?.startInput(it) }
            }
        }
        postRimeJob {
            com.liyu.ime.smart.SmartLanguageOptions.apply(this, com.liyu.ime.smart.SmartInputPrefs(this@TrimeInputMethodService))
        }
    }

    val panelEditorSessionId: Long get() = inputSessionId

    /** Run on the editor message stream while the caller's serial key job waits. */
    internal suspend fun editAfterRimeMessages(edit: (android.view.inputmethod.InputConnection) -> Boolean): Boolean {
        val session = inputSessionId
        val result = CompletableDeferred<Boolean>(currentCoroutineContext()[Job])
        Rime.enqueueEditorAction {
            val connection = currentInputConnection
            if (result.isActive) result.complete(
                acceptEditorMessages && session == inputSessionId && connection != null &&
                    runCatching { edit(connection) }.getOrDefault(false),
            )
        }
        return result.await()
    }

    internal fun clearCompositionOrText() {
        val sessionId = inputSessionId
        val connection = currentInputConnection ?: return
        postEditorJob {
            // Check after earlier key jobs so a fast flick sees their composition.
            if (statusCached.isComposing) {
                clearComposition()
                return@postEditorJob
            }
            Rime.enqueueEditorAction {
                // Apply after any preceding native commits reach this editor.
                if (acceptEditorMessages && sessionId == inputSessionId && currentInputConnection === connection) {
                    ActionKeyDispatcher.execute(connection, "action:clear_all")
                }
            }
        }
    }

    /**
     * 清空「本输入法本次连续上屏」的文本（⌫ 沿拨动方向的那一半）。
     *
     * 不走 `action:clear_all`（那是全选后清空整篇），只删台账里记过、并且回读校验通过的段；
     * 组合态交给引擎自己的退格，不在这里动上屏文本。清掉的原文留在
     * `CommitSegmentRecord` 里给 [restoreCommittedSegments] 用，但任何新的上屏都会让它失效。
     */
    internal fun clearCommittedSegments() {
        val sessionId = inputSessionId
        val connection = currentInputConnection ?: return
        postEditorJob {
            if (sessionId != inputSessionId || currentInputConnection !== connection) return@postEditorJob
            if (statusCached.isComposing) return@postEditorJob
            editAfterRimeMessages { editor ->
                com.liyu.ime.smart.CommitSegmentRecord.clearCommitted(editor, SystemClock.uptimeMillis())
            }
        }
    }

    /** 原样恢复上一次 [clearCommittedSegments] 清掉的文本（⌫ 反向拨动）。 */
    internal fun restoreCommittedSegments() {
        val sessionId = inputSessionId
        val connection = currentInputConnection ?: return
        postEditorJob {
            if (sessionId != inputSessionId || currentInputConnection !== connection) return@postEditorJob
            if (statusCached.isComposing) return@postEditorJob
            editAfterRimeMessages { editor ->
                com.liyu.ime.smart.CommitSegmentRecord.restoreCommitted(editor, SystemClock.uptimeMillis())
            }
        }
    }

    /** An explicit language choice may keep unconfirmed codes as literal text. */
    @androidx.annotation.MainThread
    fun changeKeyboardLanguage(targetAscii: Boolean? = null) {
        val sessionId = inputSessionId
        val editor = currentInputEditorInfo ?: return
        val connection = currentInputConnection ?: return
        postEditorJob {
            if (currentInputEditorInfo !== editor || currentInputConnection !== connection) return@postEditorJob
            val next = targetAscii ?: !getRuntimeOption("ascii_mode")
            // The native raw commit keeps already confirmed Chinese segments.
            // Unsupported custom Return bindings retain the pending composition.
            if (getRawInput().isNotEmpty() && !commitRawInput()) return@postEditorJob
            if (sessionId != inputSessionId || currentInputEditorInfo !== editor || currentInputConnection !== connection) return@postEditorJob
            setRuntimeOption("ascii_mode", next)
        }
    }

    /** Serial editor work after native composition messages, with the originating session checked. */
    @androidx.annotation.MainThread
    fun editPanelText(sessionId: Long = inputSessionId, isActive: () -> Boolean,
        prepare: RimeApi.() -> Unit = {},
        edit: (android.view.inputmethod.InputConnection) -> Boolean, onResult: (Boolean) -> Unit) {
        val editor = currentInputEditorInfo
        val connection = currentInputConnection
        if (editor == null || connection == null) { onResult(false); return }
        postRimeJob {
            val prepared = sessionId == inputSessionId && runCatching {
                prepare()
                if (statusCached.isComposing) commitComposition()
                true
            }.getOrDefault(false)
            com.liyu.core.Rime.enqueueEditorAction {
                val valid = prepared && acceptEditorMessages && sessionId == inputSessionId &&
                    currentInputEditorInfo === editor && currentInputConnection === connection && isActive()
                val success = valid && runCatching {
                    connection.beginBatchEdit()
                    try {
                        connection.finishComposingText()
                        composingText = ""
                        edit(connection)
                    } finally { runCatching { connection.endBatchEdit() } }
                }.getOrDefault(false)
                onResult(success)
            }
        }
    }

    /** Panel output follows native commit/preedit messages, on the main-thread collector. */
    @androidx.annotation.MainThread
    fun commitPanelText(text: String, isActive: () -> Boolean, pairPunctuation: Boolean = false,
        pairOnlyWhenIdle: Boolean = false, onResult: (Boolean) -> Unit) {
        var pair = pairPunctuation
        editPanelText(isActive = isActive, prepare = {
            pair = pairPunctuation && (!pairOnlyWhenIdle || !statusCached.isComposing)
        }, edit = { connection ->
            if (pair && text.length == 1 &&
                com.liyu.ime.smart.PairPunctuationHandler.insertPair(connection, text[0])) true
            else commitTextWithResult(text)
        }, onResult = onResult)
    }

    fun commitText(text: String) {
        commitTextWithResult(text)
    }

    /**
     * 本地候选（英文词 / 中英混排 / 大小写归一）上屏：**整段替换**当前组合。
     *
     * 与 [commitPanelText] 的唯一区别在 prepare 阶段：那条路会 `commitComposition()`
     * 先把引擎当前高亮候选写进编辑器，于是 `chatgpt` 上屏会变成「查推广平台ChatGPT」；
     * 这里改为 [RimeApi.clearComposition]，把整串拼音丢掉再写入候选文字，符合
     * 「点选英文候选后组合串被整串替换」的约定（见 `docs/specs/english-word-candidates.md`）。
     *
     * 与符号面板同一条队列：先清组合再写文本，中间不允许插入别的按键处理。
     */
    @androidx.annotation.MainThread
    fun commitTextDroppingComposition(text: String, onResult: (Boolean) -> Unit = {}) {
        val sessionId = inputSessionId
        postRimeJob {
            if (sessionId != inputSessionId) {
                onResult(false)
                return@postRimeJob
            }
            clearComposition()
            com.liyu.core.Rime.enqueueEditorAction {
                val delivered = runCatching {
                    if (sessionId == inputSessionId) {
                        commitText(text)
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)
                onResult(delivered)
            }
        }
    }

    /** Entry point for the keyboard's microphone key (offline ASR overlay). */
    fun toggleVoiceInput() {
        if (!inputDeviceManager.useVirtualKeyboard) return
        inputView?.voiceUi?.toggle()
    }

    /**
     * 空格键要提交的「大小写归一」文本；没有可改写的高亮行、或这一帧已失效时返回 `null`。
     *
     * 按键层拿到非 `null` 就走 [commitTextDroppingComposition]，让空格与点选提交同一段
     * 文字（见 `docs/specs/english-word-candidates.md`「提交」一节）。
     */
    fun spaceCommitOverride(): String? = inputView?.spaceCommitOverride()

    private fun commitTextWithResult(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        com.liyu.ime.smart.FluencyMetrics.noteCommit()
        com.liyu.ime.smart.FastTypeTrace.log("commit \"${text.take(24)}\"")

        // when composing text equals commit content, finish composing text as-is
        val success = if (composingText.isNotEmpty() && composingText == text) {
            ic.finishComposingText()
        } else {
            ic.commitText(text, 1)
        }
        if (!success) return false
        com.liyu.ime.smart.TypingBlackBox.noteCommit(text)
        val sensitive = com.liyu.ime.smart.OfflinePrivacyPolicy.sensitiveEditor
        lastCommittedText = if (sensitive) "" else text
        composingText = ""
        // 连续上屏台账：⌫ 的「下拨清空 / 上拨恢复」只认这里记下的段。
        if (!sensitive) com.liyu.ime.smart.CommitSegmentRecord.record(text, SystemClock.uptimeMillis())
        if (!sensitive) InputFeedbackManager.textCommitSpeak(text)
        // 数字联想：读光标前的真实文本喂给缓冲；「本轮数字串结束」时把整串写进记忆库。
        // 敏感输入框里既不联想也不写库。
        if (!sensitive) {
            val associationEnded = com.liyu.ime.smart.NumberAssociationController.onCommittedText(ic, text)
            postRimeJob { com.liyu.ime.smart.NumberMemoryBridge.settle(this, associationEnded) }
            inputView?.onNumberAssociationChanged()
            // 词联想：记「上一个词 → 本次词」，并让候选条刷新后续词。
            com.liyu.ime.smart.WordAssociationController.onCommittedText(ic, text)
            // 纠错反馈学习：拿最近一帧候选判断这次上屏是「接受了纠错」还是「在有纠错的
            // 情况下选了完全匹配」。归属不明（上屏文本不在那一帧里）时它什么也不记；
            // 文件读写失败一律降级为无学习，不影响输入（见 CorrectionFeedbackRuntime）。
            com.liyu.ime.candidates.CorrectionFeedbackRuntime.onCommit(text)
            inputView?.onWordAssociationChanged()
        }
        return true
    }

    /**
     * Constructs a meta state integer flag which can be used for setting the `metaState` field when sending a KeyEvent
     * to the input connection. If this method is called without a meta modifier set to true, the default value `0` is
     * returned.
     *
     * @param ctrl Set to true to enable the CTRL meta modifier. Defaults to false.
     * @param alt Set to true to enable the ALT meta modifier. Defaults to false.
     * @param shift Set to true to enable the SHIFT meta modifier. Defaults to false.
     *
     * @return An integer containing all meta flags passed and formatted for use in a [KeyEvent].
     */
    fun meta(
        alt: Boolean = false,
        ctrl: Boolean = false,
        shift: Boolean = false,
        meta: Boolean = false,
        sym: Boolean = false,
    ): Int {
        var metaState = 0
        if (alt) metaState = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        if (ctrl) metaState = metaState or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        if (shift) metaState = metaState or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        if (meta) metaState = metaState or KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
        if (sym) metaState = metaState or KeyEvent.META_SYM_ON
        return metaState
    }

    private fun sendDownKeyEvent(
        eventTime: Long,
        keyEventCode: Int,
        metaState: Int = 0,
    ): Boolean {
        val ic = currentInputConnection ?: return false
        return ic.sendKeyEvent(
            KeyEvent(
                eventTime,
                eventTime,
                KeyEvent.ACTION_DOWN,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                InputDevice.SOURCE_KEYBOARD,
            ),
        )
    }

    private fun sendUpKeyEvent(
        eventTime: Long,
        keyEventCode: Int,
        metaState: Int = 0,
    ): Boolean {
        val ic = currentInputConnection ?: return false
        return ic.sendKeyEvent(
            KeyEvent(
                eventTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                InputDevice.SOURCE_KEYBOARD,
            ),
        )
    }

    /**
     * Same as [InputMethodService.sendDownUpKeyEvents] but also allows to set meta state.
     *
     * @param keyEventCode The key code to send, use a key code defined in Android's [KeyEvent].
     * @param metaState Flags indicating which meta keys are currently pressed.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun sendDownUpKeyEvent(
        keyEventCode: Int,
        metaState: Int = meta(),
    ): Boolean {
        val eventTime = SystemClock.uptimeMillis()
        if (metaState and KeyEvent.META_ALT_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT)
        }
        if (metaState and KeyEvent.META_CTRL_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT)
        }
        if (metaState and KeyEvent.META_SHIFT_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT)
        }
        if (metaState and KeyEvent.META_META_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_META_LEFT)
        }
        if (metaState and KeyEvent.META_SYM_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SYM)
        }
        sendDownKeyEvent(eventTime, keyEventCode, metaState)
        sendUpKeyEvent(eventTime, keyEventCode, metaState)
        if (metaState and KeyEvent.META_SYM_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SYM)
        }
        if (metaState and KeyEvent.META_META_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_META_LEFT)
        }
        if (metaState and KeyEvent.META_SHIFT_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT)
        }
        if (metaState and KeyEvent.META_CTRL_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT)
        }
        if (metaState and KeyEvent.META_ALT_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT)
        }
        return true
    }

    private fun forwardKeyEvent(event: KeyEvent): Boolean {
        val keyVal = KeyValue.fromKeyEvent(event)
        if (keyVal.value != RimeKeyMapping.RimeKey_VoidSymbol) {
            val modifiers = KeyModifiers.fromKeyEvent(event)
            // 物理键盘的空格也要和软键盘一致：高亮行被大小写归一顶替过时提交改写文本，
            // 否则引擎会把它还原成输入原样（`MACBOOK`）。只在按下、无修饰或只带 shift、
            // 组合中拦一次；没有改写时直接返回 false，仍走原来的 processKey，行为逐位不变。
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_SPACE &&
                (event.metaState == 0 || event.metaState == KeyEvent.META_SHIFT_ON) &&
                rime.run { statusCached }.isComposing
            ) {
                val corrected = spaceCommitOverride()
                if (corrected != null) {
                    com.liyu.ime.smart.FastTypeTrace.log(
                        "hardware space commit corrected \"${corrected.take(12)}\"",
                    )
                    commitTextDroppingComposition(corrected)
                    return true
                }
            }
            postEditorJob {
                processKey(keyVal, modifiers, isVirtual = false)
            }
            return true
        }
        Timber.d("Skipped KeyEvent: $event")
        return false
    }

    override fun onKeyDown(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean {
        if (RimeDaemon.isModelReloading.value) return true
        if (inputDeviceManager.evaluateOnKeyDown(event, this)) {
            decorLocationUpdated = false
            forceShowSelf()
        }
        return forwardKeyEvent(event) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean = if (RimeDaemon.isModelReloading.value) true else forwardKeyEvent(event) || super.onKeyUp(keyCode, event)

    // Added in API level 14, deprecated in 29
    // it's needed because editors still use it even on API 36
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onViewClicked(focusChanged: Boolean) {
        super.onViewClicked(focusChanged)
        inputDeviceManager.evaluateOnViewClicked(this)
    }

    @RequiresApi(34)
    override fun onUpdateEditorToolType(toolType: Int) {
        super.onUpdateEditorToolType(toolType)
        inputDeviceManager.evaluateOnUpdateEditorToolType(toolType, this)
    }

    fun switchToPrevIme() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                switchToPreviousInputMethod()
            } else {
                @Suppress("DEPRECATION")
                inputMethodManager.switchToLastInputMethod(window.window!!.attributes.token)
            }
        } catch (e: Exception) {
            Timber.e(e, "Unable to switch to the previous IME.")
            inputMethodManager.showInputMethodPicker()
        }
    }

    fun switchToNextIme() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                switchToNextInputMethod(false)
            } else {
                @Suppress("DEPRECATION")
                inputMethodManager.switchToNextInputMethod(window.window!!.attributes.token, false)
            }
        } catch (e: Exception) {
            Timber.e(e, "Unable to switch to the next IME.")
            inputMethodManager.showInputMethodPicker()
        }
    }

    fun shareText(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val ic = currentInputConnection ?: return false
            val cs = ic.getSelectedText(0)
            if (cs == null) ic.performContextMenuAction(android.R.id.selectAll)
            return ic.performContextMenuAction(android.R.id.shareText)
        }
        return false
    }

    /** 編輯操作 */
    fun hookKeyboard(
        code: Int,
        mask: Int,
    ): Boolean {
        val ic = currentInputConnection ?: return false
        // 没按下 Ctrl 键
        if (mask != KeyEvent.META_CTRL_ON) {
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (prefs.keyboard.hookCtrlZY.getValue()) {
                when (code) {
                    KeyEvent.KEYCODE_Y -> return ic.performContextMenuAction(android.R.id.redo)
                    KeyEvent.KEYCODE_Z -> return ic.performContextMenuAction(android.R.id.undo)
                }
            }
        }

        when (code) {
            KeyEvent.KEYCODE_A -> {
                // 全选
                return if (prefs.keyboard.hookCtrlA.getValue()) {
                    ic.performContextMenuAction(android.R.id.selectAll)
                } else {
                    false
                }
            }

            KeyEvent.KEYCODE_X -> {
                // 剪切
                if (prefs.keyboard.hookCtrlCV.getValue()) {
                    val etr = ExtractedTextRequest()
                    etr.token = 0
                    val et = ic.getExtractedText(etr, 0)
                    if (et != null) {
                        if (et.selectionStart != et.selectionEnd) return ic.performContextMenuAction(android.R.id.cut)
                    }
                }
                Timber.w("hookKeyboard cut fail")
                return false
            }

            KeyEvent.KEYCODE_C -> {
                // 复制
                if (prefs.keyboard.hookCtrlCV.getValue()) {
                    val etr = ExtractedTextRequest()
                    etr.token = 0
                    val et = ic.getExtractedText(etr, 0)
                    if (et != null) {
                        if (et.selectionStart != et.selectionEnd) {
                            ic.performContextMenuAction(android.R.id.copy).also { result ->
                                if (result) {
                                    clearTextSelection()
                                }
                                return result
                            }
                        }
                    }
                }
                Timber.w("hookKeyboard copy fail")
                return false
            }

            KeyEvent.KEYCODE_V -> {
                // 粘贴
                if (prefs.keyboard.hookCtrlCV.getValue()) {
                    val etr = ExtractedTextRequest()
                    etr.token = 0
                    val et = ic.getExtractedText(etr, 0)
                    if (et == null) {
                        Timber.d("hookKeyboard paste, et == null, try commitText")
                        val clipboardText = com.liyu.util.ClipboardText.firstOrNull(this, clipboardManager.primaryClip)
                        if (clipboardText != null && ic.commitText(clipboardText, 1)) {
                            return true
                        }
                    } else if (ic.performContextMenuAction(android.R.id.paste)) {
                        return true
                    }
                    Timber.w("hookKeyboard paste fail")
                }
                return false
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (prefs.keyboard.hookCtrlLR.getValue()) {
                    val etr = ExtractedTextRequest()
                    etr.token = 0
                    val et = ic.getExtractedText(etr, 0)
                    if (et != null) {
                        val moveTo = et.text.findSectionFrom(et.startOffset + et.selectionEnd)
                        ic.setSelection(moveTo, moveTo)
                        return true
                    }
                }
            }

            KeyEvent.KEYCODE_DPAD_LEFT ->
                if (prefs.keyboard.hookCtrlLR.getValue()) {
                    val etr = ExtractedTextRequest()
                    etr.token = 0
                    val et = ic.getExtractedText(etr, 0)
                    if (et != null) {
                        val moveTo = et.text.findSectionFrom(et.startOffset + et.selectionStart, true)
                        ic.setSelection(moveTo, moveTo)
                        return true
                    }
                }
        }
        return false
    }

    fun clearTextSelection() {
        val ic = currentInputConnection ?: return
        val etr = ExtractedTextRequest().apply { token = 0 }
        val et = currentInputConnection.getExtractedText(etr, 0)
        et?.let {
            if (it.selectionStart != it.selectionEnd) {
                ic.setSelection(it.selectionEnd, it.selectionEnd)
            }
        }
    }

    internal fun updateComposingText(text: String) {
        com.liyu.ime.smart.FluencyMetrics.noteComposition(text.isNotEmpty())
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        if (composingText.isNotEmpty() || text.isNotEmpty()) {
            // setComposingText already replaces the composing region or current
            // selection. Reading selected text here synchronously waits for the
            // editor on every letter, blocking touch dispatch on the UI thread.
            ic.setComposingText(text, 1)
            if (text.isEmpty()) {
                ic.finishComposingText()
            }
        }
        composingText = text
        ic.endBatchEdit()
    }

    fun getActiveText(type: Int): String {
        val rimeComposition = rime.run { compositionCached }
        val selected = currentInputConnection?.getSelectedText(0)?.toString()
        val commitPreview = rimeComposition.commitTextPreview
        val preedit = rimeComposition.preedit ?: ""
        val beforeCursor = getTextAroundCursor(1024, before = true) ?: ""
        val afterCursor = getTextAroundCursor(before = false) ?: ""
        val lastCommitted = lastCommittedText

        return sequenceOf(
            when (type) {
                2 -> preedit
                3 -> selected
                4 -> beforeCursor
                1 -> lastCommitted
                else -> null
            },
            commitPreview,
            selected,
            lastCommitted,
            beforeCursor,
            afterCursor,
        )
            .firstOrNull { it?.isNotEmpty() == true } ?: ""
    }

    private fun getTextAroundCursor(
        initialStep: Int = 1024,
        before: Boolean,
    ): String? {
        val ic = currentInputConnection ?: return null
        var step = initialStep
        while (true) {
            val text = (if (before) ic.getTextBeforeCursor(step, 0) else ic.getTextAfterCursor(step, 0)) ?: return ""
            if (text.length < step) return text.toString()
            step *= 2
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    private var showingDialog: Dialog? = null

    fun showDialog(dialog: Dialog) {
        showingDialog?.dismiss()
        dialog.window?.also {
            it.attributes.apply {
                token = decorView.windowToken
                type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            }
            it.addFlags(
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            )
            if (dialog !is com.liyu.ui.settingskit.GlassDialog) {
                it.setDimAmount(styledFloat(android.R.attr.backgroundDimAmount))
            }
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener {
            if (showingDialog === dialog) showingDialog = null
        }
        dialog.show()
        showingDialog = dialog
    }
}

/**
 * A virtual Return carrying shift, control, alt, or meta is a key chord and is
 * forwarded with the modifier keys. Caps Lock or Num Lock alone is not.
 */
internal fun KeyModifiers.isReturnChord(): Boolean = shift || ctrl || alt || meta

/**
 * Smallest backward selection jump (in characters) treated as an external text
 * edit while Rime is composing. A plain backspace moves the caret by one; a
 * host that clears its input box usually jumps by the whole message length.
 */
private const val EXTERNAL_EDIT_MIN_BACKWARD = 8
