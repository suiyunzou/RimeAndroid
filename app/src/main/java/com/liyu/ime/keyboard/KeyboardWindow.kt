// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.liyu.ime.keyboard

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.graphics.Point
import android.os.Build
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.view.updateLayoutParams
import com.liyu.ime.R
import com.liyu.core.RimeMessage
import com.osfans.trime.core.SchemaItem
import com.osfans.trime.core.StatusProto
import com.liyu.daemon.RimeSession
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.theme.Theme
import com.liyu.data.theme.model.TextKeyboard
import com.liyu.ime.broadcast.EnterKeyDisplayDelegate
import com.liyu.ime.broadcast.InputBroadcastReceiver
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.ime.keyboard.KeyboardPrefs.isLandscapeMode
import com.liyu.ime.popup.PopupDelegate
import com.liyu.ime.smart.SmartInputPrefs
import com.liyu.ime.window.BoardWindow
import com.liyu.ime.window.ResidentWindow
import com.liyu.util.isLandscape
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.kodein.di.DI
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.systemservices.windowManager
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import timber.log.Timber

class KeyboardWindow(di: DI) :
    BoardWindow.NoBarBoardWindow(di),
    ResidentWindow,
    InputBroadcastReceiver {
    private val service: TrimeInputMethodService by instance()
    private val theme: Theme by instance()
    private val rime: RimeSession by instance()
    private val commonKeyboardActionListener: CommonKeyboardActionListener by instance()
    private val popup: PopupDelegate by instance()
    private val enterKeyDisplay: EnterKeyDisplayDelegate by instance()
    private val boardWindowManager: com.liyu.ime.window.BoardWindowManager by instance()

    private val cursorCapsMode: Int
        get() =
            service.currentInputEditorInfo.run {
                if (inputType != InputType.TYPE_NULL) {
                    service.currentInputConnection?.getCursorCapsMode(inputType) ?: 0
                } else {
                    0
                }
            }

    private val _currentKeyboardHeight =
        MutableSharedFlow<Int>(
            replay = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    val currentKeyboardHeight = _currentKeyboardHeight.asSharedFlow()

    /** True while the numeric page is up, i.e. while the bar shows punctuation instead of candidates. */
    private val _punctuationStripPage = MutableStateFlow(false)
    val punctuationStripPage: StateFlow<Boolean> = _punctuationStripPage.asStateFlow()

    private lateinit var keyboardView: FrameLayout

    companion object : ResidentWindow.Key {
        lateinit var currentKeyboard: Keyboard
    }

    override val key: ResidentWindow.Key
        get() = KeyboardWindow

    private val presetKeyboardIds = theme.presetKeyboards.keys.toList()
    private var currentKeyboardId = ""
    private var keyboardEditorSessionId = -1L
    val allowSmartInput: Boolean
        get() = listOf("email", "rules", "local_rule", "search").none { currentKeyboardId.contains(it) }

    /**
     * 成对符号（[SmartInputPrefs.pairPunctuation]）：括号/引号成对插入、⌫ 成对删除。
     *
     * 只叠加在「成对插入 / 成对删除」两条路径上，其余智能输入行为不受影响；关闭后
     * 左括号照常上屏、⌫ 只删一个字符。
     */
    val allowPairPunctuation: Boolean
        get() = allowSmartInput && SmartInputPrefs(context).pairPunctuation

    private var lastKeyboardId = ""
    private var lastLockKeyboardId = ""
    @Volatile private var tempAsciiMode: Boolean? = null
    private var editorAsciiRequired = requiresAscii(service.currentInputEditorInfo)
    val allowT9LayoutSwitch: Boolean
        get() = allowSmartInput && !editorAsciiRequired

    private fun requiresAscii(info: EditorInfo?): Boolean {
        if (info == null) return false
        if (info.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII != 0) return true
        return when (info.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> true
            InputType.TYPE_CLASS_TEXT -> (info.inputType and InputType.TYPE_MASK_VARIATION) in setOf(
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            )
            else -> false
        }
    }

    private fun queueAsciiMode(target: Boolean, preservePrevious: Boolean = false) {
        service.postEditorJob {
            // A previously queued layout change may still be pending. Read the
            // actual option here, not the status cached when the editor opened.
            val current = getRuntimeOption("ascii_mode")
            if (preservePrevious && tempAsciiMode == null) tempAsciiMode = current
            if (current != target) {
                commitComposition()
                setRuntimeOption("ascii_mode", target)
            }
        }
    }
    private val cachedKeyboards = mutableMapOf<String, Pair<Keyboard, KeyboardView>>()
    private val activeKeyboard: Keyboard? get() = cachedKeyboards[currentKeyboardId]?.first
    private val currentKeyboardView: KeyboardView? get() = cachedKeyboards[currentKeyboardId]?.second

    private val footerSource: KeyboardView?
        get() = currentKeyboardView?.takeIf { it.footerHeight > 0 }
            ?: cachedKeyboards.values.firstOrNull { it.second.footerHeight > 0 }?.second

    fun createFooterView(): FrameLayout? = footerSource?.createFooterView()

    val footerHeight: Int get() = footerSource?.footerHeight ?: 0

    override val keepsKeyboardFooter: Boolean
        get() = theme.isIosStyle && activeKeyboard?.usesReferenceRowGeometry == true

    private val keyboardActionListener = commonKeyboardActionListener.listener

    private var settingsAnimation: AnimatorSet? = null
    private var outgoingSettingsView: KeyboardView? = null
    private var incomingSettingsView: KeyboardView? = null

    private fun settingsPage(id: String): Int = when (id) {
        "settings_clean", "compact_settings_clean" -> 0
        "settings_clean_more", "compact_settings_clean_more" -> 1
        else -> -1
    }

    private fun finishSettingsTransition() {
        val animation = settingsAnimation
        settingsAnimation = null
        animation?.cancel()
        outgoingSettingsView?.let {
            keyboardView.overlay.remove(it)
            it.translationX = 0f
            it.alpha = 1f
        }
        incomingSettingsView?.let {
            it.translationX = 0f
            it.alpha = 1f
            it.suppressSettingsTouches = false
        }
        outgoingSettingsView = null
        incomingSettingsView = null
    }

    private fun animateSettingsTransition(old: KeyboardView, next: KeyboardView, forward: Boolean) {
        val distance = keyboardView.width.toFloat()
        if (distance <= 0f || old.width <= 0) return
        val sign = if (forward) 1f else -1f
        // Overlay is non-interactive. The incoming surface rejects taps until
        // the 165ms transition ends, so moving cards cannot activate a setting.
        keyboardView.overlay.add(old)
        outgoingSettingsView = old
        incomingSettingsView = next
        next.suppressSettingsTouches = true
        next.translationX = sign * distance
        next.alpha = 0f
        val animation = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(old, View.TRANSLATION_X, 0f, -sign * distance),
                ObjectAnimator.ofFloat(old, View.ALPHA, 1f, 0f),
                ObjectAnimator.ofFloat(next, View.TRANSLATION_X, sign * distance, 0f),
                ObjectAnimator.ofFloat(next, View.ALPHA, 0f, 1f),
            )
            duration = 165
            interpolator = DecelerateInterpolator()
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animator: Animator) {
                    if (settingsAnimation === animator) finishSettingsTransition()
                }
            })
        }
        settingsAnimation = animation
        animation.start()
    }

    private var lastIsPortrait: Boolean? = null
    private var containerWidth: Int = 0
    private var allowedWidth: Int = 0

    /**
     * 横屏形态对按键区的高度预算（px），由输入视图按「面板总高不超过屏高 55%」算出。
     * 0 表示不限制，全部按主题高度渲染。
     */
    private var landscapeBodyLimit: Int = 0

    /** 当前这块键盘是否真的做了左右分割：[InputView] 据此决定面板要不要画中间缺口。 */
    var splitGeometryActive: Boolean = false
        private set

    /**
     * 当前分割缝的宽度（px），0 = 没分。
     *
     * 这是按键布局、面板左右边界与中间缺口共用的**唯一**值：由 [Keyboard] 按
     * [Keyboard.splitSpacePercent] 经 [LandscapeShapeGeometry.splitGeometry] 算出，
     * 窗口原样复用，[com.liyu.ime.core.InputView] 画缺口时也读它。
     */
    var splitGapPx: Int = 0
        private set

    /** 上次建键盘时读到的「空格分割比例」；设置改了它，缓存的键盘就得重建。 */
    private var builtSplitSpacePercent: Int? = null

    /** 上次建键盘时是不是分割形态；形态变了，缓存里的键盘也要重建。 */
    private var builtSplitShape: Boolean? = null

    /**
     * 分割形态此刻是否参与按键布局。
     *
     * 只有「普通横屏 + 26 键 + 形态为分割」才成立；九宫格与悬浮形态不分割，普通形态
     * 也永远传 false，于是设置里的比例不会漏到别的形态上。
     */
    private fun splitShapeActive(): Boolean =
        isLandscapeOrientation() &&
            LandscapeShapeState.current() == LandscapeShape.SPLIT &&
            !t9BoardVisible &&
            SmartInputPrefs(context).layout != "t9"

    /** 九宫格版是否正显示；它的布局由 [com.liyu.ime.smart.T9Window] 自己管，不能做分割。 */
    @Volatile
    var t9BoardVisible: Boolean = false
        private set

    /** 正在「T9 → 新 T9」地替换九宫格：旧实例的 onDetached 不算离开九宫格。 */
    private var t9BoardReplaceInProgress = false

    /**
     * 九宫格板面被别的窗口（符号、数字面板、表情…）换下去了。
     *
     * [com.liyu.ime.smart.T9Window.onDetached] 调用它，[t9BoardVisible] 才是「主键盘此刻
     * 是九宫格」的准确答案：否则从九宫格进了符号页之后这个标记还会留着，横屏形态按钮和
     * 「设置改布局立即生效」都会误以为九宫格仍在屏上。
     */
    internal fun onT9BoardDetached() {
        if (t9BoardReplaceInProgress) return
        t9BoardVisible = false
    }

    /**
     * 悬浮面板的不透明度（0–255，255 = 不透明）。
     *
     * 只压**键帽底面**：键盘背景与每枚按键的底色按这个值半透明，键帽上的文字保持不透明，
     * 悬浮面板浮在应用上时文字仍然清楚。非悬浮形态由输入视图恢复成 255。
     */
    private var panelCapAlpha: Int = 255

    fun setPanelCapAlpha(alpha: Int) {
        val clamped = alpha.coerceIn(0, 255)
        if (clamped == panelCapAlpha) return
        panelCapAlpha = clamped
        currentKeyboardView?.panelCapAlpha = clamped
    }

    /**
     * 主题/用户高度算出来的按键区高度（未受横屏 55% 预算影响）。
     *
     * 输入视图用它作为 [LandscapeShapeGeometry.bodyBudget] 的「用户高度」：预算只在用户高度
     * 更大时才把它压小，用户把键盘调矮时不会被重新拉高。
     */
    fun naturalBoardHeight(): Int = activeKeyboard?.naturalHeight ?: 0

    private fun isLandscapeOrientation(): Boolean = context.resources.configuration.isLandscape()

    /** 横屏形态下这块键盘的真实按键区高度（未变形时等于主题高度）。 */
    private fun currentBoardHeight(keyboard: Keyboard): Int =
        if (isLandscapeOrientation() && landscapeBodyLimit > 0) {
            minOf(keyboard.height, landscapeBodyLimit)
        } else {
            keyboard.keyboardHeight
        }

    /**
     * 按键区底边在输入视图坐标系里的 y（键盘视图顶边 + 按键区高度），0 表示还没量到。
     *
     * 分割形态的底栏（按键区以下那一格）要整条连成灰色，缺口只在按键区里透出应用；
     * 上沿就是这条线。它随键盘高度变化，所以 [com.liyu.ime.core.InputView] 把它算进
     * 裁剪签名里，键盘一变高变矮就重算路径。
     */
    val boardBottomPx: Int
        get() {
            val board = activeKeyboard ?: return 0
            val top = if (::keyboardView.isInitialized) keyboardView.top else 0
            return top + currentBoardHeight(board)
        }

    /**
     * 输入视图算好的高度预算是横屏形态的输入；变化时重建键盘，让行高与面板一起收窄。
     */
    fun updateLandscapeBodyLimit(limit: Int) {
        val sanitized = limit.coerceAtLeast(0)
        if (sanitized == landscapeBodyLimit) return
        landscapeBodyLimit = sanitized
        if (isLandscapeOrientation()) {
            ContextCompat.getMainExecutor(service).execute { refreshKeyboards(isAll = true) }
        }
    }

    /**
     * 把横屏形态的几何写回键盘。
     *
     * 只改 [Key] 的 x/y/width/height 与左右扩宽：键盘视图按这些值铺子视图，智能触摸
     * 分发也按这些值做命中，因此视觉、命中与放大气泡三处永远一致，不需要各自换算坐标。
     */
    private fun applyLandscapeGeometry(keyboard: Keyboard) {
        splitGeometryActive = false
        splitGapPx = 0
        val shape = LandscapeShapeState.current()

        val source = keyboard.keys.map {
            KeyBox(it.x, it.y, it.width, it.height, it.extraWidthLeft, it.extraWidthRight)
        }
        var boxes = source
        // 三种形态共用同一份高度预算：横屏键盘总高不超过屏高 55%，竖屏不进入这里。
        if (landscapeBodyLimit > 0) {
            boxes = LandscapeShapeGeometry.scaleHeights(boxes, keyboard.height, landscapeBodyLimit)
        }
        if (shape == LandscapeShape.SPLIT && keyboard.splitSpacePercent > 0) {
            // 九宫格的分割需要重排它自己的三列网格，代价过大；按需求回退普通形态。
            if (t9BoardVisible || SmartInputPrefs(context).layout == "t9") return
            // 键盘宽度只认这块键盘自己的可用宽度（= 视图宽度 = 屏宽 − 两侧留白），
            // 不能用屏宽：横屏留白 30 dp，拿屏宽反推面板会让两半各往外多挤一格留白，
            // 左半最后一列被中间缺口切掉、右半整体推出视图右边界。
            val keyboardWidth = keyboard.allowedWidth.coerceAtLeast(1)
            // 缝宽直接用按键布局算出来的那一个值：面板宽度由它反推，中间缺口也用它，
            // 三处不会各算一套比例。
            val gap = keyboard.splitGap
            boxes = LandscapeShapeGeometry.splitRows(
                boxes,
                keyboardWidth,
                LandscapeShapeGeometry.splitPanelWidth(keyboardWidth, gap),
            )
            splitGapPx = gap
            splitGeometryActive = true
        }
        if (boxes === source) return
        keyboard.keys.forEachIndexed { index, key ->
            val box = boxes[index]
            key.x = box.x
            key.y = box.y
            key.width = box.width
            key.height = box.height
            key.extraWidthLeft = box.extraLeft
            key.extraWidthRight = box.extraRight
        }
    }

    private val onKeyboardViewLayoutChangeListener =
        View.OnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val width = right - left
            if (width > 0 && allowedWidth != width) {
                val isPortrait = !context.resources.configuration.isLandscape()
                lastIsPortrait = isPortrait
                containerWidth = width
                allowedWidth = width
                v.post { refreshKeyboards() }
            }
        }

    override fun onCreateView(): View {
        keyboardView = context.frameLayout(R.id.keyboard_view)
        keyboardView.addOnLayoutChangeListener(onKeyboardViewLayoutChangeListener)
        attachKeyboard(evalKeyboard(".default"))
        return keyboardView
    }

    private fun detachCurrentView() {
        finishSettingsTransition()
        currentKeyboardView?.also {
            it.onDetach()
            keyboardView.removeView(it)
        }
        activeKeyboard?.lastAsciiMode = rime.run { statusCached }.isAsciiMode
    }

    /** 计算键盘可用宽度：优先使用已测量的容器宽度，否则回退到系统窗口测量。 */
    private fun computeAllowedWidth(): Int {
        val isPortrait = !context.resources.configuration.isLandscape()

        if (containerWidth > 0 && lastIsPortrait == isPortrait) {
            return containerWidth
        }

        val padding = theme.style.run {
            if (context.isLandscapeMode()) keyboardPaddingLand else keyboardPadding
        }

        val safeWidth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowMetrics = context.windowManager.maximumWindowMetrics
            val insets = windowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            val displayWidth = context.resources.displayMetrics.widthPixels
            val windowWidth = windowMetrics.bounds.width() - insets.left - insets.right
            if (windowWidth < displayWidth - context.dp(1)) displayWidth else windowWidth
        } else {
            @Suppress("DEPRECATION")
            val size = Point()
            @Suppress("DEPRECATION")
            context.windowManager.defaultDisplay.getSize(size)
            size.x
        }

        val width = safeWidth - 2 * context.dp(padding)
        allowedWidth = width
        return width
    }

    private fun selectKeyboardConfig(name: String): TextKeyboard? {
        val config = theme.presetKeyboards[name] ?: theme.presetKeyboards["default"]
        val importPreset = config?.importPreset
        if (!importPreset.isNullOrEmpty()) {
            return selectKeyboardConfig(importPreset)
        }
        return config
    }

    private fun attachKeyboard(target: String) {
        val previous = currentKeyboardId
        val sessionId = service.panelEditorSessionId
        val sameEditor = keyboardEditorSessionId == sessionId
        currentKeyboardId = target
        lastKeyboardId = target

        // 「空格分割比例」是按键几何的一部分：设置页保存后输入视图会重建，但键盘缓存按页
        // 保留在窗口里，不发现比例变了就会一直按老缝宽铺。这里对比上次建键盘时的比例，
        // 变了就丢掉缓存，让新值在这一次挂载里生效（复用现有刷新入口，不另开通道）。
        val splitPercentPref = AppPrefs.defaultInstance().keyboard.splitSpacePercent.getValue()
        if (builtSplitSpacePercent != splitPercentPref) {
            builtSplitSpacePercent = splitPercentPref
            cachedKeyboards.clear()
        }
        // 形态也是按键几何的一部分（分割要不要分）。缓存里的键盘是按上次的形态建的：
        // 形态变了却复用它，就会「按钮已切到分割、按键与面板纹丝不动」。
        val wantSplit = splitShapeActive()
        if (builtSplitShape != wantSplit) {
            builtSplitShape = wantSplit
            cachedKeyboards.clear()
        }

        val config = selectKeyboardConfig(target)
        val keyboard = activeKeyboard ?: Keyboard(
            context,
            theme,
            computeAllowedWidth(),
            config,
            splitRequested = splitShapeActive(),
            // 横屏：按键区高度由输入视图按「面板高度 − 顶栏 − 底部留白」精确给出，
            // 键帽固定为主题行高，多出来的像素只分给行缝（见 Keyboard 的行高分配）。
            landscapeBodyPx = if (isLandscapeOrientation()) landscapeBodyLimit else 0,
        )
        if (activeKeyboard == null) applyLandscapeGeometry(keyboard)
        val view = currentKeyboardView ?: KeyboardView(context, theme, keyboard, popup, service, keyboardActionListener, enterKeyDisplay)

        // 横屏形态压矮了按键区：让视图按真实高度测量，面板与板高才会一起收紧。
        view.heightOverride = currentBoardHeight(keyboard)
        // 悬浮形态的半透明键帽要跟着新视图走（视图可能来自缓存，值可能已变）。
        view.panelCapAlpha = panelCapAlpha

        view.settingsPage = settingsPage(target)
        view.smartFeaturesEnabled = allowSmartInput

        if (activeKeyboard == null) {
            cachedKeyboards[target] = keyboard to view
            keyboard.lastAsciiMode = keyboard.asciiMode
        }

        keyboard.also {
            runBlocking { _currentKeyboardHeight.emit(currentBoardHeight(it)) }
            if (it.isLock) lastLockKeyboardId = target
            dispatchCapsState(it::setShifted)

            val targetMode = editorAsciiRequired || if (it.resetAsciiMode) it.asciiMode else it.lastAsciiMode
            // Ordinary page flips in the same editor share the explicit language.
            // New editors still use the existing temporary/focus restoration path.
            if (!KeyboardLanguagePolicy.preservePageLanguage(theme.isIosStyle,
                    editorAsciiRequired, previous, target, it.resetAsciiMode, sameEditor)) {
                queueAsciiMode(targetMode, preservePrevious = editorAsciiRequired)
            }
            keyboardEditorSessionId = sessionId

            currentKeyboard = it
        }

        view.let {
            keyboardView.apply {
                (it.parent as? android.view.ViewGroup)?.removeView(it)
                add(it, lParams(matchParent, matchParent))
            }
        }
        // Publish whether the bar should carry punctuation instead of the candidate strip.
        _punctuationStripPage.value = keyboard.showsPunctuationStrip
        // 形态换算后按键区高度可能与主题不同；直接同步一次，避免等到下一次发射才收紧面板。
        if (boardWindowManager.view.layoutParams != null) {
            boardWindowManager.view.updateLayoutParams {
                height = currentBoardHeight(keyboard)
            }
        }
        boardWindowManager.refreshFooter()
        LandscapeShapeState.notifyChanged()
    }

    private fun smartMatchKeyboard(): String {
        // 主题的布局中包含方案id，直接采用
        val currentSchema = rime.run { statusCached }.schemaId
        if (presetKeyboardIds.contains(currentSchema)) {
            return currentSchema
        }
        val alphabet = rime.run { schemaCached }.alphabet
        val layout =
            when {
                alphabet.all { it.isLetter() } -> "qwerty"

                // 包含 26 个字母
                alphabet.all { it.isLetter() || ",./;".any(it::equals) } -> "qwerty_"

                // 包含 26 个字母和,./;
                alphabet.all { it.isLetterOrDigit() } -> "qwerty0"

                // 包含 26 个字母和数字键
                else -> "default"
            }
        return if (presetKeyboardIds.contains(layout)) layout else "default"
    }

    private fun evalKeyboard(id: String): String {
        val currentIdx = presetKeyboardIds.indexOfFirst { currentKeyboardId == it }
        val dot =
            when (id) {
                ".default" -> smartMatchKeyboard()

                ".prior" -> presetKeyboardIds.getOrNull(currentIdx - 1) ?: currentKeyboardId

                ".next" -> presetKeyboardIds.getOrNull(currentIdx + 1) ?: currentKeyboardId

                ".last" -> lastKeyboardId

                ".last_lock" -> lastLockKeyboardId

                ".ascii" -> {
                    var ascii = activeKeyboard?.asciiKeyboard
                    if (ascii.isNullOrEmpty()) {
                        ascii = lastLockKeyboardId
                    }
                    if (presetKeyboardIds.contains(ascii)) ascii else currentKeyboardId
                }

                else -> {
                    id.ifEmpty {
                        if (activeKeyboard?.isLock == true) currentKeyboardId else lastLockKeyboardId
                    }
                }
            }
        var final = dot.ifEmpty { smartMatchKeyboard() }

        // 切换到横屏布局
        if (service.isLandscapeMode()) {
            val landscape =
                theme.presetKeyboards[final]?.landscapeKeyboard ?: ""
            // 横屏只换「同一套按键的横屏变体」：主题若把横屏变体指到九宫格页，这里不接管。
            // 用户选的 26 键横屏后必须还是 26 键，九宫格只能由用户自己按「切换布局」进入。
            if (landscape.isNotEmpty() && presetKeyboardIds.contains(landscape) &&
                !isT9Preset(landscape) && !isT9Preset(final)
            ) {
                final = landscape
            }
        }
        return final
    }

    /** 主题里的预设页是否是九宫格页（按 id 与显示名判定，参考主题用 `t9` 前缀）。 */
    private fun isT9Preset(id: String): Boolean =
        id.contains("t9", ignoreCase = true) ||
            (theme.presetKeyboards[id]?.name?.contains("九宫格") == true)

    fun setFlickSymbolsLocked(locked: Boolean) {
        activeKeyboard?.flickSymbolsLocked = locked
        currentKeyboardView?.invalidateAllKeys()
    }

    fun switchKeyboard(to: String, onSwitched: (() -> Unit)? = null) {
        val target = evalKeyboard(to)
        ContextCompat.getMainExecutor(service).execute {
            if (cachedKeyboards.containsKey(target)) {
                if (target == currentKeyboardId) {
                    // Reusing a view on focus change still assigns it to the new editor.
                    keyboardEditorSessionId = service.panelEditorSessionId
                    onSwitched?.invoke()
                    return@execute
                }
            }
            val from = settingsPage(currentKeyboardId)
            cachedKeyboards.values.forEach { (keyboard, _) -> keyboard.flickSymbolsLocked = false }
            val toPage = settingsPage(target)
            val old = currentKeyboardView
            val sameOrientation = currentKeyboardId.startsWith("compact_") == target.startsWith("compact_")
            detachCurrentView()
            attachKeyboard(target)
            val next = currentKeyboardView
            if (from >= 0 && toPage >= 0 && from != toPage && sameOrientation && old != null && next != null) {
                animateSettingsTransition(old, next, toPage > from)
            }
            onSwitched?.invoke()
        }
        Timber.d("Switched to keyboard: $target")
    }

    fun refreshKeyboards(isAll: Boolean = false) {
        val id = currentKeyboardId.ifEmpty { return }
        detachCurrentView()
        if (isAll) {
            cachedKeyboards.clear()
        } else {
            cachedKeyboards.remove(id)
        }
        attachKeyboard(id)
    }

    /** Repaints the keyboard after a color-scheme switch; keys re-resolve their colors. */
    override fun refreshColors() {
        currentKeyboardView?.invalidateAllKeys()
        boardWindowManager.refreshFooterColors()
    }

    override fun onEnterKeyLabelUpdate(label: String) {
        cachedKeyboards.values.forEach { (_, view) -> view.invalidateAllKeys() }
    }

    override fun onStartInput(info: EditorInfo) = onStartInput(info, false)

    override fun onStartInput(info: EditorInfo, restarting: Boolean) {
        editorAsciiRequired = requiresAscii(info)
        // restartInput refreshes the current editor; it is not a request to leave symbol mode.
        // Reassign even when preserving so stale commit callbacks cannot clear the new session's latch.
        cachedKeyboards.values.forEach { (keyboard, _) ->
            keyboard.flickSymbolsLocked = restarting && keyboard.flickSymbolsLocked
        }
        currentKeyboardView?.invalidateAllKeys()
        val targetKeyboard =
            when (info.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII) {
                EditorInfo.IME_FLAG_FORCE_ASCII -> ".ascii"

                else -> {
                    when (info.inputType and InputType.TYPE_MASK_CLASS) {
                        InputType.TYPE_CLASS_NUMBER,
                        InputType.TYPE_CLASS_PHONE,
                        InputType.TYPE_CLASS_DATETIME,
                        -> "number"

                        InputType.TYPE_CLASS_TEXT -> {
                            when (info.inputType and InputType.TYPE_MASK_VARIATION) {
                                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                                -> ".ascii"

                                else -> ""
                            }
                        }

                        else -> ""
                    }
                }
            }
        // Queue this before attaching a layout so the prior language choice is
        // captured before that layout can force ASCII during cold startup.
        if (editorAsciiRequired) queueAsciiMode(true, preservePrevious = true)
        switchKeyboard(targetKeyboard)
        if (editorAsciiRequired) {
            queueAsciiMode(true, preservePrevious = true)
        } else {
            val focusResetMode = activeKeyboard?.takeIf { theme.style.resetAsciiModeOnFocusChange }
                ?.let { if (it.resetAsciiMode) it.asciiMode else it.lastAsciiMode }
            service.postEditorJob {
                val targetMode = tempAsciiMode ?: focusResetMode
                if (targetMode != null && getRuntimeOption("ascii_mode") != targetMode) {
                    setRuntimeOption("ascii_mode", targetMode)
                }
                tempAsciiMode = null
            }
        }
    }

    private fun dispatchCapsState(setShift: (Boolean, Boolean) -> Unit) {
        val status = rime.run { statusCached }
        // TODO: 启用自动首句大写后，点击方向键时，保持Shift锁定状态功能将无法生效
        if (theme.style.autoCaps == true && status.isAsciiMode && currentKeyboardView?.isCapsOn == false) {
            setShift(false, cursorCapsMode != 0)
        }
    }

    override fun onKeyAppearanceUpdate(composing: Boolean, menu: Boolean, paging: Boolean) {
        if (!rime.run { statusCached }.isAsciiMode) {
            activeKeyboard?.appearanceStateKeys?.forEach { key ->
                currentKeyboardView?.invalidateKeyByIndex(key.index)
            }
        }
    }

    override fun onSelectionUpdate(
        start: Int,
        end: Int,
    ) {
        dispatchCapsState { on, shifted ->
            activeKeyboard?.setShifted(on, shifted)?.let { if (it) currentKeyboardView?.invalidateAllKeys() }
        }
    }

    override fun onRimeSchemaUpdated(schema: SchemaItem) {
        if (editorAsciiRequired) service.currentInputEditorInfo?.let { onStartInput(it, true) }
        else switchKeyboard(".default")
    }

    override fun onRimeOptionUpdated(value: RimeMessage.OptionMessage.Data) {
        val option = value.option
        if (option == "ascii_mode") updateDisplayedLanguage(value.value)
        when {
            option.startsWith("_keyboard_") -> {
                val target = option.removePrefix("_keyboard_")
                if (target.isNotEmpty()) {
                    switchKeyboard(target)
                }
            }

            option.startsWith("_key_") -> {
                val what = option.removePrefix("_key_")
                if (what.isNotEmpty() && value.value) {
                    commonKeyboardActionListener
                        .listener
                        .onAction(theme.resolveAction(what))
                }
            }

            option == "ascii_mode" && !value.value -> {
                // 回到中文时，释放 Shift 锁定
                activeKeyboard?.resetShift()
                if (boardWindowManager.isAttached(this) && shouldUseT9()) scheduleT9()
            }
        }
        currentKeyboardView?.invalidateAllKeys()
    }

    override fun onInputStatusUpdate(value: StatusProto) {
        updateDisplayedLanguage(value.isAsciiMode)
    }

    internal fun refreshSpaceLabel() {
        currentKeyboardView?.invalidateAllKeys()
    }

    private fun updateDisplayedLanguage(ascii: Boolean) {
        var changed = false
        cachedKeyboards.values.forEach { (keyboard, _) ->
            if (keyboard.displayedAsciiMode != ascii) {
                keyboard.displayedAsciiMode = ascii
                changed = true
            }
        }
        if (changed) currentKeyboardView?.invalidateAllKeys()
    }

    private fun shouldUseT9(): Boolean =
        com.liyu.ime.smart.SmartInputPrefs(context).layout == "t9" &&
            !(activeKeyboard?.displayedAsciiMode ?: rime.run { statusCached }.isAsciiMode) && !editorAsciiRequired

    /**
     * 直接挂九宫格：横屏顶栏的「切换布局」与「设置改布局立即生效」用。
     *
     * 走 [scheduleT9] 那条路要过编辑器 ASCII 判断，纯 ASCII 输入框里会立刻弹回全键盘，
     * 用户会以为按钮坏了；这里显式挂载并维护 [t9BoardVisible]，横屏形态按钮据此显示。
     */
    fun attachT9Board() {
        t9BoardVisible = true
        t9BoardReplaceInProgress = true
        try {
            boardWindowManager.attachWindow(com.liyu.ime.smart.T9Window(di))
        } finally {
            t9BoardReplaceInProgress = false
        }
    }

    private fun scheduleT9() {
        keyboardView.post {
            if (boardWindowManager.isAttached(this) && shouldUseT9()) {
                t9BoardVisible = true
                boardWindowManager.attachWindow(com.liyu.ime.smart.T9Window(di))
            }
        }
    }

    override fun onAttached() {
        t9BoardVisible = false
        val useT9 = shouldUseT9()
        if (boardWindowManager.view.layoutParams != null) {
            boardWindowManager.view.updateLayoutParams {
                height = if (useT9) com.liyu.ime.smart.T9LayoutPrefs(context)
                    .boardHeight(computeAllowedWidth(), footerHeight, LandscapeShapeState.bodyBudgetPx)
                else activeKeyboard?.let { currentBoardHeight(it) } ?: height
            }
        }
        if (useT9) scheduleT9()
        currentKeyboardView?.invalidateAllKeys()
    }

    override fun onDetached() {
        finishSettingsTransition()
        splitGeometryActive = false
        currentKeyboardView?.onDetach()
    }
}
