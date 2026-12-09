/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.core

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.MotionEvent
import android.view.Gravity
import android.widget.TextView
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.core.Candidates
import com.liyu.ime.BuildConfig
import com.osfans.trime.core.CompositionProto
import com.liyu.core.RimeMessage
import com.liyu.daemon.RimeSession
import com.liyu.daemon.RimeDaemon
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.bar.InputBarDelegate
import com.liyu.ime.broadcast.EnterKeyDisplayDelegate
import com.liyu.ime.broadcast.InputBroadcastReceiver
import com.liyu.ime.broadcast.InputBroadcaster
import com.liyu.ime.candidates.CandidateEdgeGuard
import com.liyu.ime.candidates.CandidatePresentation
import com.liyu.ime.candidates.compact.CompactCandidateDelegate
import com.liyu.ime.candidates.popup.PopupCandidatesMode
import com.liyu.ime.composition.PreeditDelegate
import com.liyu.ime.keyboard.CommonKeyboardActionListener
import com.liyu.ime.keyboard.FloatingGripView
import com.liyu.ime.keyboard.FloatingResizeFrameView
import com.liyu.ime.keyboard.KeyboardPrefs.isLandscapeMode
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ime.keyboard.LandscapeShape
import com.liyu.ime.keyboard.LandscapeShapeGeometry
import com.liyu.ime.keyboard.LandscapeShapeState
import com.liyu.ime.smart.SmartInputPrefs
import com.liyu.ime.popup.PopupDelegate
import com.liyu.ime.privacy.SecureInputNotice
import com.liyu.ime.screenshot.ScreenshotChipController
import com.liyu.ime.smart.OfflinePrivacyPolicy
import com.liyu.ime.smart.PinyinTouchCalibration
import com.liyu.ime.smart.TailCompletionController
import com.liyu.ime.smart.TailCompletionNative
import com.liyu.ime.symbol.LiquidWindow
import com.liyu.ime.voice.OfflineVoiceManager
import com.liyu.ime.voice.VoiceModelStore
import com.liyu.ime.voice.VoicePanelView
import com.liyu.ime.voice.VoiceUiController
import com.liyu.ime.window.BoardWindowManager
import com.liyu.ime.window.BoardWindow
import com.liyu.util.SliderAccent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.allInstances
import org.kodein.di.bindInstance
import org.kodein.di.bindSingleton
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.above
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerInParent
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.endToStartOf
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.startToEndOf
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable
import timber.log.Timber

/**
 * Successor of the old InputRoot
 */
@SuppressLint("ViewConstructor")
class InputView(
    service: TrimeInputMethodService,
    rime: RimeSession,
    scope: ThemeScope,
) : BaseInputView(service, rime, scope),
    DIAware {
    private val keyboardBackground =
        imageView {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
    private val placeholderListener = OnClickListener { }

    private val leftPaddingSpace =
        view(::View) {
            isFocusable = false
            setOnClickListener(placeholderListener)
        }

    private val rightPaddingSpace =
        view(::View) {
            isFocusable = false
            setOnClickListener(placeholderListener)
        }

    private val bottomPaddingSpace =
        view(::View) {
            isFocusable = false
            setOnClickListener(placeholderListener)
        }

    private val updateWindowViewHeightJob: Job
    private val modelReloadJob: Job
    private var blockedModelTouch = false

    /**
     * Set when the host editor was reset from outside (chat apps clear the
     * input box after sending). Rime keeps prediction candidates for the
     * discarded input; they stay hidden until the next key or cursor move.
     */
    private var suppressIdleCandidates = false

    private val emptyCandidates = Candidates.Bulk(total = 0, highlighted = -1)
    private var previewText: String? = null

    override val di = DI {
        bindInstance<InputView> { this@InputView }
        bindInstance<ContextThemeWrapper> { themedContext }
        bindInstance<ThemeScope> { scope }
        bindInstance<Theme> { scope.theme }
        bindInstance<TrimeInputMethodService> { service }
        bindInstance<RimeSession> { rime }
        bindSingleton { InputBroadcaster() }
        bindSingleton { PopupDelegate(di) }
        bindSingleton { EnterKeyDisplayDelegate(di) }
        bindSingleton { PreeditDelegate(di) }
        bindSingleton { CommonKeyboardActionListener(di) }
        bindSingleton { BoardWindowManager(di) }
        bindSingleton { InputBarDelegate(di) }
        bindSingleton { CompactCandidateDelegate(di) }
        bindSingleton { KeyboardWindow(di) }
        bindSingleton { LiquidWindow(di) }
    }

    private val broadcaster: InputBroadcaster by instance()
    private val popup: PopupDelegate by instance()
    private val enterKeyDisplay: EnterKeyDisplayDelegate by instance()
    private val preedit: PreeditDelegate by instance()
    private val windowManager: BoardWindowManager by instance()
    private val inputBar: InputBarDelegate by instance()
    private val keyboardWindow: KeyboardWindow by instance()
    private val liquidWindow: LiquidWindow by instance()
    private val compactCandidates: CompactCandidateDelegate by instance()

    private val candidatesMode by AppPrefs.defaultInstance().candidates.mode
    private val tailCompletionTest by AppPrefs.defaultInstance().keyboard.tailCompletionTest
    private var tailCompletionEditor = false
    private val tailCompletion = TailCompletionController(
        service, service.lifecycleScope, rime,
        enabled = {
            BuildConfig.DEBUG && tailCompletionTest && tailCompletionEditor &&
                !OfflinePrivacyPolicy.sensitiveEditor && TailCompletionNative.available &&
                windowManager.isAttached(keyboardWindow)
        },
        render = { text, action -> preedit.ui.showTailSuggestion(text, action) },
    )

    private val keyboardSidePadding = theme.style.keyboardPadding
    private val keyboardSidePaddingLandscape = theme.style.keyboardPaddingLand
    private val keyboardBottomPadding = theme.style.keyboardPaddingBottom
    private val keyboardBottomPaddingLandscape = theme.style.keyboardPaddingLandBottom

    /**
     * The theme's bottom spacer keeps the last key row inside the thumb arc once the
     * globe/voice footer row is collapsed. With the footer row drawn it already occupies
     * that band, so the spacer must not be added on top of it.
     */
    private val footerRowVisible: Boolean by AppPrefs.defaultInstance().keyboard.showFooterBar

    private val keyboardSidePaddingPx: Int
        get() {
            val value =
                if (context.isLandscapeMode()) keyboardSidePaddingLandscape else keyboardSidePadding
            return dp(value)
        }

    private var lastAppearanceState = Triple(false, false, false)

    private fun broadcastKeyAppearanceUpdate() {
        val composing = rime.run { statusCached.isComposing }
        val hasMenu = rime.run { hasMenu }
        val paging = rime.run { paging }
        val current = Triple(composing, hasMenu, paging)
        if (current != lastAppearanceState) {
            lastAppearanceState = current
            broadcaster.onKeyAppearanceUpdate(current.first, current.second, current.third)
        }
    }

    private val keyboardBottomPaddingPx: Int
        get() {
            if (footerRowVisible) return 0
            // 横屏按主题的 keyboard_padding_land_bottom 取值（参考主题为 0）：横屏屏高只有竖屏
            // 的四成多，这一格留白会把键盘整体顶出 55% 预算。
            val value =
                if (context.isLandscapeMode()) {
                    keyboardBottomPaddingLandscape
                } else if (isLandscapeNow()) {
                    keyboardBottomPaddingLandscape
                } else {
                    keyboardBottomPadding
                }
            return dp(value)
        }

    /**
     * 顶栏（候选栏 + 注释行）的渲染高度。
     *
     * 横屏压到 [LANDSCAPE_BAR_HEIGHT_DP]：主题的 32 dp 候选行 + 12 dp 注释行是竖屏的两行
     * 排版；横屏屏高只有 1080 px，48 dp 顶栏会吃掉悬浮面板 42% 预算里的三分之一（实测
     * 面板 525 px = 48.6%）。[updateLandscapeBodyLimit] 用的是同一个值，预算才对得上最终
     * 渲染高度，而不是「按小顶栏算完、再被实际顶栏加回去」。
     */
    private val barHeightPx: Int
        get() = when {
            !isLandscapeNow() -> dp(inputBar.themedHeight)
            LandscapeShapeState.current() == LandscapeShape.FLOATING ->
                dp(LANDSCAPE_FLOATING_BAR_HEIGHT_DP)
            else -> dp(LANDSCAPE_BAR_HEIGHT_DP)
        }

    val keyboardView: View
    /** 键盘面板本体，形态（宽度、裁剪、拖拽偏移）都作用在它身上。 */
    private lateinit var surface: KeyboardSurface
    private var floatingOffsetX = 0f
    private var floatingOffsetY = 0f
    private var floatingBaseX = 0f
    private var floatingBaseY = 0f

    /** 开始拖角时的缩放比例；预览按它算倍率，松手按绝对比例落盘。 */
    private var floatingScaleAtDragStart = 1f

    /** 四角把手的自动收起任务。 */
    private var bracketHideJob: Job? = null
    private var shapeSignature = ""
    private var shapeCode = -1

    /** 状态栏顶部 inset（px）：悬浮面板纵向拖到最上时不能压住它。 */
    private var statusBarInset = 0

    /** 悬浮面板上沿的拖拽把手：只有悬浮形态出现，拖动改面板的 translationX/translationY。 */
    private val floatingGrip = FloatingGripView(themedContext)

    /** 悬浮面板四角的等比缩放把手：点一下拖动条才出现（参考微信输入法的悬浮键盘）。 */
    private val resizeFrame = FloatingResizeFrameView(themedContext).apply {
        visibility = View.GONE
    }

    /** 最近一次生效的底部导航栏留白；高度预算要把它算进去。 */
    private var lastNavInset = 0

    private val voicePanel = VoicePanelView(themedContext)

    /** Microphone key entry point; also drives the listening overlay. */
    val voiceUi = VoiceUiController(service, voicePanel)

    /** Shows the 「发送图片」 chip after the user takes a screenshot. */
    private val screenshotChip = ScreenshotChipController()

    /**
     * 「安全输入」提示条：密码框与「不用于个性化学习」输入框顶部的那一格提示。
     *
     * 覆盖在输入栏同一格上，所以不增加键盘高度；输入栏被用户关掉时退化成一个小胶囊。
     * 高度优先取真实布局高度，布局还没跑过时才退回主题里的输入栏高度。
     */
    private val secureInputNotice = SecureInputNotice(
        themedContext,
        scope,
        barHeightPx = {
            when {
                inputBar.view.visibility != View.VISIBLE -> 0
                inputBar.view.height > 0 -> inputBar.view.height
                // 视图还没量过时按主题值估算，免得第一帧把提示条画成小胶囊。
                else -> dp(inputBar.themedHeight) + if (theme.isIosStyle) preedit.embeddedSlotHeight else 0
            }
        },
        barTopPx = {
            when {
                inputBar.view.visibility != View.VISIBLE -> 0
                inputBar.view.height > 0 -> inputBar.view.top
                // iOS 风格的预编辑格压在输入栏上面，提示条要跟着让开。
                theme.isIosStyle -> preedit.embeddedSlotHeight
                else -> 0
            }
        },
        barHasCandidates = { inputBar.candidateStripShown },
    )

    /** Clip the keyboard surface itself; rounding a child leaves the background corners square. */
    private inner class KeyboardSurface : androidx.constraintlayout.widget.ConstraintLayout(themedContext) {
        private val clipPath = Path()
        private var clipSignature = ""

        /** 当前渲染用的形态（竖屏恒为 NORMAL）。 */
        var renderShape: LandscapeShape = LandscapeShape.NORMAL
        /** 按键是否真的分成了左右两半：只有这时才在中间挖缺口。 */
        var splitKeysActive: Boolean = false

        /**
         * 按键区顶部（= 候选栏底边），分割缺口的起点；0 表示还没量到。
         *
         * 只由 [setKeyAreaTop] 写：候选栏是**动态高度**（候选多一行、iOS 风格的预编辑格都会
         * 改它的底边），窗口尺寸不变它也会变。旧实现只在面板尺寸变化时读一次
         * `inputBar.view.bottom`，首帧拿到 0，于是「分割」第一次进来时候选栏被中间缺口
         * 从正中切断，直到下一次面板尺寸变化才恢复。
         */
        var keyAreaTop: Int = 0
            private set

        fun setKeyAreaTop(top: Int) {
            val sanitized = top.coerceAtLeast(0)
            if (sanitized == keyAreaTop) return
            keyAreaTop = sanitized
            invalidate()
        }

        private val panelRadiusPx: Float get() = dp(LandscapeShapeGeometry.FLOATING_CORNER_DP).toFloat()

        private val candidateEdgeGuard = CandidateEdgeGuard(dp(CANDIDATE_EDGE_GUARD_DP).toFloat())

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val swallowed = candidateEdgeGuard.onTouch(
                action = event.actionMasked,
                y = event.y,
                barBottom = inputBar.view.bottom,
                candidatesShown = inputBar.candidateStripShown,
            )
            if (swallowed) return true
            return super.dispatchTouchEvent(event)
        }

        /** 悬浮时用圆角轮廓：顺带得到投影，面板外区域能明显透出应用。 */
        fun applyPanelOutline(floating: Boolean) {
            if (floating) {
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, panelRadiusPx)
                    }
                }
            } else {
                clipToOutline = false
                outlineProvider = ViewOutlineProvider.BACKGROUND
            }
        }

        /**
         * 面板底色：整块铺**完全不透明**的键盘灰。
         *
         * 两个作用：
         * 1) 分割形态中间那条缝不再靠裁剪挖空（V1.0.10 挖空后会露出窗口底色 = 白带），
         *    缝里看到的就是这块灰，底部那一格也仍是同一条灰；
         * 2) 面板底色必须 alpha = 255 —— 输入窗口本身是透明的，底色只要带一点 alpha，
         *    底层应用内容就会从面板里透出来（实测 2%、ΔRGB≈4）。面板以外由窗口负责透明，
         *    不靠面板半透明。
         */
        fun refreshBackdrop() {
            // 键盘底色是**竖向渐变**（微信输入法同机实测：顶部 227,227,231 → 底部 211,213,218）。
            // 单一 #D1D3D9 显得发闷；这里以主题键盘底色为基准，两端各调一档，保持不透明。
            val base = scope.colors.keyboardBackColor
            val top = blendToward(base, android.graphics.Color.rgb(227, 227, 231), 0.55f)
            val bottom = blendToward(base, android.graphics.Color.rgb(211, 213, 218), 0.55f)
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(ColorUtils.setAlphaComponent(top, 255), ColorUtils.setAlphaComponent(bottom, 255)),
            )
            invalidate()
        }

        /** 把 [from] 朝 [to] 混 [ratio]（0..1），用于以主题色为基准做两档渐变端点。 */
        private fun blendToward(from: Int, to: Int, ratio: Float): Int {
            val r = (android.graphics.Color.red(from) * (1 - ratio) + android.graphics.Color.red(to) * ratio).toInt()
            val g = (android.graphics.Color.green(from) * (1 - ratio) + android.graphics.Color.green(to) * ratio).toInt()
            val b = (android.graphics.Color.blue(from) * (1 - ratio) + android.graphics.Color.blue(to) * ratio).toInt()
            return android.graphics.Color.rgb(r, g, b)
        }

        /**
         * 重建裁剪路径。
         *
         * - 悬浮：整块圆角矩形（用轮廓裁剪，这里不画）；
         * - 分割：只保留外沿圆角，中间**不再挖空**——面板自己铺一层不透明的键盘灰
         *   （见 [refreshBackdrop]），缝里看到的就是这块灰；V1.0.10 之前挖空会露出窗口
         *   底色，也就是用户报的那条白缝；
         * - 普通：沿用参考主题的「只圆上沿」裁剪。
         */
        private fun rebuildClip(w: Int, h: Int) {
            val signature = "$w/$h/$renderShape/$splitKeysActive/$panelRadiusPx"
            if (signature == clipSignature) return
            clipSignature = signature
            clipPath.reset()
            if (w <= 0 || h <= 0) return
            when {
                renderShape == LandscapeShape.FLOATING -> Unit
                splitKeysActive -> {
                    val r = panelRadiusPx
                    clipPath.addRoundRect(
                        RectF(0f, 0f, w.toFloat(), h.toFloat()),
                        floatArrayOf(r, r, r, r, r, r, r, r),
                        Path.Direction.CW,
                    )
                }

                theme.isIosStyle -> {
                    val radius = dp(20).toFloat()
                    clipPath.addRoundRect(
                        RectF(0f, 0f, w.toFloat(), h.toFloat()),
                        floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f),
                        Path.Direction.CW,
                    )
                }
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            clipSignature = ""
            onSurfaceSizeChanged(w, h)
        }

        override fun dispatchDraw(canvas: Canvas) {
            rebuildClip(width, height)
            if (clipPath.isEmpty) {
                super.dispatchDraw(canvas)
                return
            }
            val checkpoint = canvas.save()
            canvas.clipPath(clipPath)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(checkpoint)
        }
    }

    /** Restyles colors after a scheme switch without rebuilding the view tree. */
    fun refreshColors() {
        keyboardBackground.imageDrawable = scope.drawable("keyboard_background")?.apply { alpha = 255 }
        // 面板必须完全不透明：着色后的键盘背景若自带 alpha，底层应用会透出来。
        keyboardBackground.alpha = 1f
        popup.refreshColors()
        keyboardWindow.refreshColors()
        inputBar.refreshColors()
        preedit.refreshColors()
        windowManager.refreshColors()
        voiceUi.applyTheme(scope)
        screenshotChip.refreshColors()
        secureInputNotice.refreshColors()
        styleShapeBar()
        if (::surface.isInitialized) {
            // 面板底色跟着按键底色走：换配色后重取一次，缝里不会留着上一套皮肤的灰。
            surface.refreshBackdrop()
            surface.invalidate()
        }
    }

    fun refreshDiagnosticControls() {
        inputBar.refreshDiagnosticControls()
    }

    init {
        // 输入视图铺满整个输入窗口，面板只占其中一块：根视图必须完全透明，
        // 否则悬浮面板左右/下方（以及面板底部那 90dp 空隙）会露出一块不透明底色。
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        // 形态记忆要在第一块键盘构建前读回来，否则冷启动会先按普通形态铺一遍。
        LandscapeShapeState.load(service)
        // MUST call before any operation
        val receivers: List<InputBroadcastReceiver> by allInstances()
        receivers.forEach { broadcaster.addReceiver(it) }
        broadcaster.addReceiver(object : InputBroadcastReceiver {
            override fun onWindowDetached(window: BoardWindow) {
                if (window === keyboardWindow) {
                    tailCompletion.clear()
                    // 面板窗口自己要用输入栏那一格（标题与返回键），提示条让位。
                    secureInputNotice.hide()
                }
                // 换窗口（主键盘 / 九宫格 / 符号面板）后形态条与面板形态要跟着变。
                refreshShapeVisuals()
            }

            override fun onWindowAttached(window: BoardWindow) {
                if (window === keyboardWindow) refreshSecureInputNotice()
                refreshShapeVisuals()
            }
        })

        voiceUi.applyTheme(scope)
        // Warm the recognizer path only when the downloaded model is on the
        // device; without it the microphone key guides the user to download.
        if (VoiceModelStore.status(service) == VoiceModelStore.Status.READY) {
            OfflineVoiceManager.preload(service)
        }

        // 横屏高度预算必须在第一块键盘构建之前就生效：输入窗口是全屏的，系统按面板顶边
        // 上报 visibleTopInsets，面板若在首帧之后才收紧，上面那条透明带就会留在屏幕上
        // （也就是「调高键盘高度后横屏面板上方出现一块空白」）。这里先算一遍，
        // 首帧就按最终高度铺。
        lastNavInset = estimateNavBarInset()
        updateLandscapeBodyLimit()
        windowManager.cacheResidentWindow(keyboardWindow, createView = true)
        windowManager.cacheResidentWindow(liquidWindow)
        // show KeyboardWindow by default
        windowManager.attachWindow(KeyboardWindow)

        keyboardBackground.imageDrawable = scope.drawable("keyboard_background")?.apply { alpha = 255 }
        // 面板必须完全不透明：着色后的键盘背景若自带 alpha，底层应用会透出来。
        keyboardBackground.alpha = 1f

        keyboardView =
            KeyboardSurface().apply {
                surface = this
                id = View.generateViewId()
                isMotionEventSplittingEnabled = true
                add(
                    keyboardBackground,
                    lParams {
                        centerInParent()
                    },
                )
                // 横屏形态按钮不单独占行：它们挂在候选栏那一行的右端（见 InputBarDelegate）。
                if (preedit.ui.root.id == View.NO_ID) preedit.ui.root.id = View.generateViewId()
                if (theme.isIosStyle) add(
                    preedit.ui.root,
                    lParams(matchParent, preedit.embeddedSlotHeight) {
                        topOfParent()
                        centerHorizontally()
                    },
                )
                add(
                    inputBar.view,
                    lParams(matchParent, barHeightPx) {
                        if (theme.isIosStyle) below(preedit.ui.root) else topOfParent()
                        centerHorizontally()
                    },
                )
                add(
                    leftPaddingSpace,
                    lParams {
                        below(inputBar.view)
                        startOfParent()
                        bottomOfParent()
                    },
                )
                add(
                    rightPaddingSpace,
                    lParams {
                        below(inputBar.view)
                        endOfParent()
                        bottomOfParent()
                    },
                )
                add(
                    windowManager.view,
                    lParams {
                        below(inputBar.view)
                        above(bottomPaddingSpace)
                    },
                )
                add(
                    bottomPaddingSpace,
                    lParams {
                        startToEndOf(leftPaddingSpace)
                        endToStartOf(rightPaddingSpace)
                        bottomOfParent()
                    },
                )
                // Listening overlay: sits above the keys so the toolbar row stays
                // visible, exactly like the reference recording panel.
                add(
                    voicePanel,
                    lParams(matchParent, 0) {
                        below(inputBar.view)
                        above(bottomPaddingSpace)
                        bottomMargin = windowManager.footerHeight
                    },
                )
                // 四角缩放把手：铺满面板但不拦截按键，只有按在角上才吃事件。
                add(resizeFrame, lParams(matchParent, matchParent))
                // 悬浮形态的拖拽把手：画在面板上沿内侧，必须最后加，压在候选栏之上才拖得动。
                add(
                    floatingGrip,
                    lParams(dp(FloatingGripView.TOUCH_HEIGHT_DP), dp(FloatingGripView.TOUCH_HEIGHT_DP)) {
                        topOfParent()
                        centerHorizontally()
                    },
                )
                floatingGrip.visibility = View.GONE
            }
        surface.refreshBackdrop()

        // 候选栏底边是分割缺口的上沿，而候选栏高度会自己变（候选行数、iOS 风格的预编辑格），
        // 面板尺寸不变也要跟着重算，否则缺口会切在候选栏中间。
        inputBar.view.addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, oldBottom ->
            if (bottom != oldBottom) surface.setKeyAreaTop(bottom)
        }

        if (theme.isIosStyle) {
            // Both states consume the same header budget. The idle toolbar uses the
            // whole header instead of leaving an empty preedit strip above it.
            preedit.onEmbeddedLayoutChanged = { composing ->
                // 横屏顶栏恒为 52 dp：预编辑格若在屏上，就从这条顶栏里切一格给它，
                // 候选行拿剩下的高度——面板总高因此不随「有没有正在输入的拼音」变化。
                // （旧实现把预编辑格额外加在顶栏之上，面板会高出 25 px，实测 647/672 抖动。）
                preedit.ui.root.updateLayoutParams {
                    height =
                        when {
                            !isLandscapeNow() -> preedit.embeddedSlotHeight
                            composing -> preedit.embeddedSlotHeight
                            else -> 0
                        }
                }
                inputBar.view.updateLayoutParams {
                    height =
                        if (isLandscapeNow()) {
                            barHeightPx - if (composing) preedit.embeddedSlotHeight else 0
                        } else {
                            dp(inputBar.themedHeight) + if (composing) 0 else preedit.embeddedSlotHeight
                        }
                }
            }
            preedit.refreshEmbeddedLayout()
        }

        updateWindowViewHeightJob =
            service.lifecycleScope.launch {
                keyboardWindow.currentKeyboardHeight.collect {
                    windowManager.view.updateLayoutParams {
                        height = it
                    }
                    // 悬浮面板的高度必须由「顶栏 + 按键区 + 底部留白」算出来，不能靠
                    // wrap_content：面板里有 matchParent 的子视图（背景、popup 容器），
                    // wrap 会反过来撑满可用空间，42% 上限因此形同虚设（实测面板被撑到
                    // 495 px = 46%）。这里给的是确定值，42% 预算才是真的最终高度。
                    // 首次发射发生在 surface 还没挂到父视图时（layoutParams 为 null），
                    // 这里只处理已挂载的情况，稍后的 attach 会再发一次。
                    if (isLandscapeNow() && LandscapeShapeState.current() == LandscapeShape.FLOATING) {
                        surface.layoutParams?.let { lp ->
                            lp.height = floatingPanelHeightPx()
                            surface.layoutParams = lp
                        }
                    }
                    voicePanel.updateLayoutParams<LayoutParams> {
                        bottomMargin = windowManager.footerHeight
                    }
                    // 键盘建好之后才知道这一页在横屏下面板应有高的多少（主题 keyboard_height_land）。
                    // 首帧算预算时它可能还是 0（还没建键盘），这里按真实高度再核一次：
                    // 值变了只会多重建一次键盘，之后收敛。
                    if (isLandscapeNow()) updateLandscapeBodyLimit()
                }
            }

        updateKeyboardSize()

        if (!theme.isIosStyle) add(
            preedit.ui.root,
            lParams(wrapContent, wrapContent) {
                above(keyboardView)
                startOfParent()
            },
        )

        add(
            keyboardView,
            lParams(matchParent, wrapContent) {
                centerHorizontally()
                bottomOfParent()
            },
        )

        // 横屏形态：顶栏右端的悬浮 / 分割 / 切换布局三个圆钮。
        inputBar.landscapeShapes.onShapeSelected = { target -> selectLandscapeShape(target) }
        inputBar.landscapeShapes.onLayoutToggle = { toggleKeyboardLayout() }
        floatingGrip.onDragStart = { beginFloatingDrag() }
        floatingGrip.onDrag = { dx, dy -> onFloatingDrag(dx, dy) }
        floatingGrip.onDragEnd = {
            LandscapeShapeState.saveFloatingOffset(
                service,
                currentFloatingRatioX(),
                currentFloatingRatioY(),
            )
            // 面板上沿换位置了：让系统重新算一次可视区域，否则上方/下方会留一条空白。
            service.requestInsetsRefresh()
        }
        floatingGrip.onReset = {
            resetFloatingPosition()
            service.requestInsetsRefresh()
        }
        // 点一下拖动条：亮起四角缩放把手；再点一下收起。
        floatingGrip.onTap = { toggleResizeBrackets() }
        resizeFrame.scaleProvider = { LandscapeShapeState.floatingScale }
        resizeFrame.onScaleStart = {
            // 拖动期间不隐藏四角把手：计时停掉，松手后再重新计。
            bracketHideJob?.cancel()
            bracketHideJob = null
            beginFloatingScalePreview()
        }
        resizeFrame.onScalePreview = { scale -> previewFloatingScale(scale) }
        resizeFrame.onScaleCommit = { scale ->
            commitFloatingScale(scale)
            if (resizeFrame.bracketsVisible) scheduleBracketAutoHide()
        }
        LandscapeShapeState.onChanged = { applyShapeVisuals() }
        styleShapeBar()
        applyShapeVisuals()
        updateLandscapeBodyLimit()

        add(
            popup.root,
            lParams(matchParent, matchParent) {
                centerInParent()
            },
        )
        // Screenshot shortcut: pinned to the top-left header strip of the IME
        // window, above the keys.
        screenshotChip.onPermissionRequired = { requestScreenshotPermissionOnce() }
        screenshotChip.attach(service, keyboardView as ViewGroup)
        secureInputNotice.attach(keyboardView as ViewGroup)
        val loading = TextView(themedContext).apply {
            text = "正在切换模型…"; textSize = 17f; gravity = Gravity.CENTER
            setTextColor(scope.colors.keyTextColor)
            setBackgroundColor(androidx.core.graphics.ColorUtils.setAlphaComponent(scope.colors.keyboardBackColor, 245))
            isClickable = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = if (RimeDaemon.isModelReloading.value) View.VISIBLE else View.GONE
        }
        add(loading, lParams(matchParent, 0) { topToTop = keyboardView.id; bottomOfParent(); centerHorizontally() })
        modelReloadJob = service.lifecycleScope.launch {
            RimeDaemon.isModelReloading.collect { loading.visibility = if (it) View.VISIBLE else View.GONE }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (RimeDaemon.isModelReloading.value) {
            if (!blockedModelTouch) {
                MotionEvent.obtain(event).also { cancelled ->
                    cancelled.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancelled)
                    cancelled.recycle()
                }
                blockedModelTouch = true
            }
            return true
        }
        if (blockedModelTouch) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) blockedModelTouch = false
            else {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) blockedModelTouch = false
                return true
            }
        }
        return super.dispatchTouchEvent(event)
    }

    // ---- 横屏形态：普通 / 悬浮 / 分割 -------------------------------------------

    private fun isLandscapeNow(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** 当前是否「横屏 + 悬浮形态」：面板宽度、缩放把手与高度预算都只在这时生效。 */
    private fun isFloatingNow(): Boolean =
        isLandscapeNow() && LandscapeShapeState.current() == LandscapeShape.FLOATING


    /** 主键盘（含九宫格版）在屏上时才显示形态按钮；符号/表情等面板不参与横屏形态。 */
    private fun shapeBarVisible(): Boolean =
        isLandscapeNow() && (windowManager.isAttached(keyboardWindow) || keyboardWindow.t9BoardVisible)

    private fun styleShapeBar() {
        inputBar.landscapeShapes.layoutIsT9 = SmartInputPrefs(service).layout == "t9"
        inputBar.landscapeShapes.refreshColors()
        // 顶部拖动条是浅灰（参考微信输入法的悬浮键盘），四角缩放把手是绿色折角；
        // 两者都按所在面板的明暗各换一档，深色主题上不会糊成一片。
        val panelColor = scope.colors.keyboardBackColor
        floatingGrip.barColor =
            if (SliderAccent.isDark(panelColor)) BAR_COLOR_DARK else BAR_COLOR_LIGHT
        resizeFrame.bracketColor = SliderAccent.greenOn(panelColor)
        // 折角沿面板圆角画弧：半径与轮廓同一个来源（FLOATING_CORNER_DP）。
        resizeFrame.cornerRadiusPx = dp(LandscapeShapeGeometry.FLOATING_CORNER_DP).toFloat()
    }

    /**
     * 按当前形态摆放面板：宽度、圆角/缺口与顶栏按钮状态。
     *
     * 竖屏一律按普通形态摆放（按钮隐藏、面板全宽），形态记忆只在横屏生效。
     */
    /** 视图树还没搭好时的窗口广播直接跳过（首次挂载发生在构造过程中）。 */
    private fun refreshShapeVisuals() {
        if (!::surface.isInitialized) return
        applyShapeVisuals()
        // 不透明度可能被设置页改过：形态签名没变也要重新取一次。
        applyFloatingAlpha(isLandscapeNow() && LandscapeShapeState.current() == LandscapeShape.FLOATING)
        // 换到九宫格后要撤掉高度预算（它的行高由自己算，压扁会糊字）。
        updateLandscapeBodyLimit()
    }

    private fun applyShapeVisuals() {
        val landscape = isLandscapeNow()
        var shape = if (landscape) LandscapeShapeState.current() else LandscapeShape.NORMAL
        // 九宫格排不了三列网格：停在分割态时回落普通形态，避免「分割按钮已经收起、
        // 形态却还记着分割」的死角。select 会同步 _shape 再回调一次，第二次进来已一致。
        if (landscape && shape == LandscapeShape.SPLIT && !splitShapeAllowed()) {
            LandscapeShapeState.select(service, LandscapeShape.NORMAL)
            shape = LandscapeShape.NORMAL
        }
        val barVisible = shapeBarVisible()
        // 顶栏高度随方向变（横屏 36 dp）。InputView 是复用实例，旋转不会重建视图树，
        // 只在 init 里设一次会把竖屏高度带到横屏，42% 预算也因此对不上最终渲染高度。
        // 顶栏高度随方向变（横屏 52 dp，竖屏 iOS 风格吃掉预编辑格）。InputView 是复用实例，
        // 旋转不会重建视图树，只在 init 里设一次会把竖屏高度带到横屏，面板高度也因此对不上。
        val preeditShown = theme.isIosStyle && preedit.ui.root.visibility == View.VISIBLE
        if (theme.isIosStyle) {
            preedit.ui.root.updateLayoutParams<androidx.constraintlayout.widget.ConstraintLayout.LayoutParams> {
                height = if (!landscape || preeditShown) preedit.embeddedSlotHeight else 0
            }
        }
        inputBar.view.updateLayoutParams<androidx.constraintlayout.widget.ConstraintLayout.LayoutParams> {
            height =
                when {
                    // 横屏顶栏恒为 52 dp：预编辑格在屏上时从这一格里切，候选行让出的那几 dp
                    // 由面板顶上那一格补回来，面板总高不随输入状态变。
                    landscape ->
                        barHeightPx - if (preeditShown) preedit.embeddedSlotHeight else 0
                    // 竖屏 iOS 风格：预编辑格没显示时由顶栏吃掉那一格，与
                    // [preedit.onEmbeddedLayoutChanged] 同一口径。写成常量会让面板顶上
                    // 空出一条 53 px 的透明带（实测可见面板 915 px 而不是 968 px）。
                    theme.isIosStyle ->
                        dp(inputBar.themedHeight) +
                            if (preeditShown) 0 else preedit.embeddedSlotHeight
                    else -> barHeightPx
                }
        }
        // 横屏顶栏只有一行：预编辑格不再单独占高度（竖屏保持原样）。
        if (theme.isIosStyle) {
            preedit.ui.root.updateLayoutParams<androidx.constraintlayout.widget.ConstraintLayout.LayoutParams> {
                height = if (landscape) 0 else preedit.embeddedSlotHeight
            }
        }
        val floating = landscape && shape == LandscapeShape.FLOATING
        // 悬浮形态的键区不留左右白（见 updateKeyboardSize）：形态一变就让键区宽度跟着变，
        // 否则 10 列键帽会一直按 25 dp 留白铺，宽度只有 50 px。
        if (lastPaddingFloating != floating) {
            lastPaddingFloating = floating
            updateKeyboardSize()
        }
        val splitActive = landscape && shape == LandscapeShape.SPLIT && keyboardWindow.splitGeometryActive
        // 基准宽度（用户缩放 1.0 时的面板宽度）：宽度、候选字号系数都以它为参照。
        val baseFloatingWidth = LandscapeShapeGeometry.floatingPanelWidth(
            screenWidth = resources.displayMetrics.widthPixels,
            screenHeight = resources.displayMetrics.heightPixels,
            sidePadding = keyboardSidePaddingPx,
            // 宽度上限 275 dp ≈ 2400×1080 真机上的 782 px（微信同机实测）。
            maxWidthPx = dp(LandscapeShapeGeometry.FLOATING_WIDTH_DP),
        )
        val panelWidth =
            if (floating) {
                // 面板宽度 = 基准宽度（屏宽比例与竖屏键盘取小）× 用户拖角缩放的比例。
                LandscapeShapeGeometry.floatingScaledWidth(
                    baseWidth = baseFloatingWidth,
                    scale = LandscapeShapeState.floatingScale,
                    screenWidth = resources.displayMetrics.widthPixels,
                )
            } else {
                ViewGroup.LayoutParams.MATCH_PARENT
            }
        // 悬浮形态下候选字号随面板宽度收敛（V1.0.11）：面板只有屏宽四成出头，沿用主题字号
        // 一行只放得下两三枚词。其余形态恢复主题原值，NORMAL / SPLIT 的观感不受影响。
        val previousCandidateScale = LandscapeShapeState.candidateTextScale
        LandscapeShapeState.candidateTextScale =
            if (floating && panelWidth > 0) {
                LandscapeShapeGeometry.floatingCandidateScale(panelWidth, baseFloatingWidth)
            } else {
                1f
            }
        // 字号系数变了（切形态、缩放面板）必须整条候选行重绑：回收的 item 各自留着上次
        // bind 的字号，不重绑就会出现「前 3 枚 34 px、后 4 枚 54 px」的混排。
        if (LandscapeShapeState.candidateTextScale != previousCandidateScale) {
            inputBar.rebindCandidates()
        }
        // 横屏字号管线：键面跟随主题 per-key 字号（20 sp），悬浮按 16/20 收一档；
        // 候选按绝对 sp 给（全宽 18 sp、悬浮 15 sp），竖屏两处都写回「跟主题/原值」。
        LandscapeShapeState.keyTextScale = if (floating) 0.8f else 1f
        LandscapeShapeState.candidateTextSizeSp = when {
            !landscape -> 0f
            floating -> 15f
            else -> 18f
        }
        // 顶栏图标（左端应用图标 + 右端三枚形态圆钮）随面板等比缩放（BUG-02）：
        // 悬浮面板缩到 0.7 时图标仍是 32 dp 圆钮，就会「头大身小」并在窄顶栏里挤到字符。
        // 竖屏与其余形态恢复主题原值；两处写入都幂等。
        inputBar.landscapeShapes.panelScale = if (floating) LandscapeShapeState.floatingScale else 1f
        inputBar.setPanelIconScale(if (floating) LandscapeShapeState.floatingScale else 1f)
        // 横屏九宫格的键面字号：T9 键帽比 26 键大得多，主题字号套上去几乎填满键帽、
        // 与窄的悬浮面板比例失衡。按「横屏 + 九宫格在屏」收敛到主题值的 75%，键帽不动。
        val t9OnScreen = keyboardWindow.t9BoardVisible ||
            com.liyu.ime.smart.SmartInputPrefs(service).layout == "t9"
        val t9Scale = if (isLandscapeNow() && t9OnScreen) LANDSCAPE_T9_TEXT_SCALE else 1f
        if (LandscapeShapeState.t9TextScale != t9Scale) {
            LandscapeShapeState.t9TextScale = t9Scale
            if (::surface.isInitialized) {
                surface.invalidate()
                keyboardWindow.refreshKeyboards(false)
            }
        }
        // 顶栏右端的形态按钮：只有横屏主键盘（含九宫格）显示，竖屏与面板不显示。
        //
        // 这一组赋值必须在下面「签名没变就返回」之前：面板看起来没变（旋转前后同宽、
        // 九宫格切回全键盘）时也要把三枚圆钮的选中态重刷一遍，否则按钮会停在上一轮的
        // 深色选中态上，和屏幕上的实际形态不一致。写入是幂等的，多刷一次没有副作用。
        inputBar.landscapeShapes.bind(
            shape = shape,
            layoutIsT9 = SmartInputPrefs(service).layout == "t9",
            // 只有九宫格排不了三列网格；悬浮形态下也保留分割按钮（V1.0.10 起不再收起，
            // 三枚圆钮永远同一套样式、同一个位置），点它直接切到分割。
            splitAvailable = splitShapeAllowed(),
        )
        inputBar.setLandscapeShapesVisible(barVisible)

        // 悬浮面板底边还要留出 [floatingBottomGapPx]（含手势条），面板因此不再贴着屏幕底边；
        // 其余形态贴底（分割的底栏就是屏幕最下面那条灰）。这段空隙必须是全透明的。
        val bottomGap = if (floating) floatingBottomGapPx() else 0
        val signature = "$shape|$barVisible|$splitActive|$panelWidth|$bottomGap|" +
            "${resources.configuration.orientation}|" + keyboardWindow.t9BoardVisible
        // 形态相关的布局参数**每次都落**（幂等），签名短路只留给「要不要重建键盘」。
        // 旧实现把宽度/高度更新放在签名短路之后：签名一旦被一次并发刷新写成目标形态，
        // 第二次 FLOAT→SPLIT 就只亮按钮、面板仍停在 1008 px 的悬浮宽度。
        // 任何形态变化都先清掉预览残留的缩放：命中坐标要跟真实布局一致。
        surface.scaleX = 1f
        surface.scaleY = 1f
        surface.renderShape = shape
        surface.splitKeysActive = splitActive
        surface.applyPanelOutline(floating)
        surface.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            width = panelWidth
            bottomMargin = bottomGap
            // 悬浮：高度 = 默认基准高 × 缩放因子（与宽度同一个因子，拖角才是等比缩放）；
            // 其余形态恢复「按内容包高」。
            height = if (floating) floatingPanelHeightPx() else ViewGroup.LayoutParams.WRAP_CONTENT
        }
        if (signature == shapeSignature) return
        val shapeChanged = shapeCode != shape.ordinal
        shapeCode = shape.ordinal
        shapeSignature = signature
        // 悬浮形态按偏好调低面板/键帽底面的不透明度；其余形态恢复不透明。
        applyFloatingAlpha(floating)
        floatingGrip.visibility = if (floating) View.VISIBLE else View.GONE
        // 离开悬浮形态就把四角把手收起来：普通/分割形态没有可缩放的自由边。
        if (!floating) showResizeBrackets(false)
        if (floating) {
            applyFloatingOffset(
                panelWidth = if (panelWidth > 0) panelWidth else surface.width,
                screenWidth = resources.displayMetrics.widthPixels,
            )
        } else {
            floatingOffsetX = 0f
            floatingOffsetY = 0f
            surface.translationX = 0f
            surface.translationY = 0f
        }
        surface.invalidate()
        // 普通与分割同宽，光靠布局变化不会重建按键；形态本身变了就显式重建一次。
        if (shapeChanged) keyboardWindow.refreshKeyboards(isAll = true)
    }

    /**
     * 悬浮形态的不透明度：只压键盘背景与键帽底面，键帽文字保持不透明。
     *
     * 候选栏不在这个开关里——它是读取状态的地方，必须始终清楚。
     */
    private fun applyFloatingAlpha(floating: Boolean) {
        // 面板底色必须完全不透明：输入窗口是透明的（见 TrimeInputMethodService.setTheme），
        // 键盘底色只要带一点 alpha，底下的应用内容就会从面板里透出来（实测 ΔRGB≈4 的
        // 2% 透出，用户看得出来）。「面板以外透明」由窗口负责，不靠面板半透明。
        keyboardBackground.alpha = 1f
        keyboardWindow.setPanelCapAlpha(255)
    }

    /** 当前布局能不能做左右分割：九宫格排不了它自己的三列网格，26 键才可以。 */
    private fun splitShapeAllowed(): Boolean =
        !keyboardWindow.t9BoardVisible && SmartInputPrefs(service).layout != "t9"

    /** 悬浮面板当前的纵向平移量（px，≤ 0）：服务上报可视区域时要把它算进去。 */
    fun keyboardTranslationY(): Float = if (::surface.isInitialized) surface.translationY else 0f

    /** 横屏悬浮形态是否生效：由输入法服务决定要不要占用系统 inset。 */
    fun isFloatingPanelActive(): Boolean = ::surface.isInitialized && isFloatingNow()

    /**
     * 悬浮面板在**窗口坐标**里的矩形；非悬浮或未布局时返回 null。
     *
     * 服务层用它把 `touchableRegion` 收敛到面板本身：面板以外的触摸必须穿透到底层 app。
     */
    fun floatingPanelBounds(): android.graphics.Rect? {
        if (!isFloatingPanelActive()) return null
        val location = IntArray(2)
        // 取**整块面板**（surface，含顶栏与三枚圆钮），不是按键区 keyboardView：
        // 悬浮态的窗口可触摸区就是这块矩形（见 onComputeInsets 的 TOUCHABLE_INSETS_REGION），
        // 用按键区算会把顶栏排除在外——点圆钮的事件会穿透到底层 app，按钮看起来「点不动」。
        // getLocationInWindow 给的是窗口相对坐标（面板 translation 已计入），
        // 与系统裁剪触摸区用的坐标系一致（真机 dump 实证：region = inWindow + 窗口原点）。
        surface.getLocationInWindow(location)
        val width = surface.width
        val height = surface.height
        if (width <= 0 || height <= 0) return null
        return android.graphics.Rect(location[0], location[1], location[0] + width, location[1] + height)
    }

    /**
     * 悬浮面板底边与屏幕底边之间的空隙（px）。
     *
     * 90dp 起步，且至少给「导航栏留白 + 8dp」：手势条不会压在面板上，面板也不再贴着
     * 屏幕底边（V1.0.11 对齐微信输入法的悬浮键盘）。
     */
    private fun floatingBottomGapPx(): Int =
        LandscapeShapeGeometry.floatingBottomGap(lastNavInset, resources.displayMetrics.density)

    /** 悬浮面板的横向行程（px）：屏幕宽减面板宽。 */    private fun floatingRangeX(): Float {
        val screenWidth = resources.displayMetrics.widthPixels
        val panelWidth = surface.width
        if (panelWidth <= 0 || panelWidth >= screenWidth) return 0f
        return (screenWidth - panelWidth).toFloat()
    }

    /**
     * 悬浮面板的纵向行程（px）：面板顶边到状态栏下沿还能往上走的距离。
     *
     * 面板默认贴底（translationY = 0），所以只能向上拖；屏幕放不下时返回 0，面板就不动。
     */
    /**
     * 悬浮面板向上的行程（px）：面板顶边到状态栏下方那一格。
     *
     * 旧实现只给「上」一个方向，而面板本来就贴在中下部（+ 底边留白 75 dp），行程只有
     * 二三十像素，手指拖起来等于拖不动。
     */
    private fun floatingRangeUp(): Float {
        val panelTop = keyboardView.top
        if (panelTop <= 0) return 0f
        val keep = dp(LandscapeShapeGeometry.FLOATING_STATUS_GAP_DP).toInt()
        return (panelTop - statusBarInset - keep).coerceAtLeast(0).toFloat()
    }

    /** 悬浮面板向下的行程（px）：可以一直滑到底边留白里，只留一格防误触。 */
    private fun floatingRangeDown(): Float {
        val keep = dp(LandscapeShapeGeometry.FLOATING_STATUS_GAP_DP).toInt()
        return (floatingBottomGapPx() - keep).coerceAtLeast(0).toFloat()
    }

    /** 记忆比例（0.5 = 默认位置）→ translationY：≤0.5 往下、≥0.5 往上。 */
    private fun translationYForRatioY(ratio: Float): Float {
        val t = ratio.coerceIn(0f, 1f)
        return if (t <= 0.5f) {
            floatingRangeDown() * (0.5f - t) / 0.5f
        } else {
            -floatingRangeUp() * (t - 0.5f) / 0.5f
        }
    }

    /** translationY → 记忆比例（0.5 = 默认位置）。 */
    private fun ratioYForTranslationY(y: Float): Float = if (y >= 0f) {
        val down = floatingRangeDown()
        if (down <= 0f) 0.5f else (0.5f - 0.5f * (y / down)).coerceIn(0f, 0.5f)
    } else {
        val up = floatingRangeUp()
        if (up <= 0f) 0.5f else (0.5f + 0.5f * (-y / up)).coerceIn(0.5f, 1f)
    }

    /** 按记忆的位置摆放面板：横向 0 = 贴左、0.5 = 居中、1 = 贴右；纵向 0 = 贴底。 */
    private fun applyFloatingOffset(panelWidth: Int, screenWidth: Int) {
        val rangeX = screenWidth - panelWidth
        if (panelWidth <= 0 || rangeX <= 0) {
            floatingOffsetX = 0f
            surface.translationX = 0f
        } else {
            floatingOffsetX =
                LandscapeShapeGeometry.floatingTranslationX(LandscapeShapeState.floatingOffset, rangeX)
            surface.translationX = floatingOffsetX
        }
        floatingOffsetY = translationYForRatioY(LandscapeShapeState.floatingOffsetY)
        surface.translationY = floatingOffsetY
    }

    /** 按下把手：记下当前面板位置，本次拖动以它为基准（不用逐帧累加，避免自己追自己）。 */
    private fun beginFloatingDrag() {
        floatingBaseX = floatingOffsetX
        floatingBaseY = floatingOffsetY
    }

    /** 拖把手：位移是「相对按下点」的原始坐标差，夹在屏幕内，松手时由调用方落盘。 */
    private fun onFloatingDrag(dx: Float, dy: Float) {
        val rangeX = floatingRangeX()
        if (rangeX > 0f) {
            floatingOffsetX = (floatingBaseX + dx).coerceIn(-rangeX / 2f, rangeX / 2f)
            surface.translationX = floatingOffsetX
        }
        val up = floatingRangeUp()
        val down = floatingRangeDown()
        floatingOffsetY = (floatingBaseY + dy).coerceIn(-up, down)
        surface.translationY = floatingOffsetY
    }

    /** 双击把手：回到默认位置（横向居中、纵向贴底）与原始大小，并立即落盘。 */
    private fun resetFloatingPosition() {
        LandscapeShapeState.resetFloatingOffset(service)
        surface.scaleX = 1f
        surface.scaleY = 1f
        shapeSignature = ""
        applyShapeVisuals()
        applyFloatingOffset(
            panelWidth = if (surface.width > 0) surface.width else resources.displayMetrics.widthPixels,
            screenWidth = resources.displayMetrics.widthPixels,
        )
        updateLandscapeBodyLimit()
    }

    // ---- 悬浮面板：四角等比缩放 -------------------------------------------------

    /** 点拖动条切换四角把手；离开悬浮形态时由 [applyShapeVisuals] 收起。 */
    private fun toggleResizeBrackets() {
        if (!isFloatingNow()) return
        showResizeBrackets(!resizeFrame.bracketsVisible)
    }

    private fun showResizeBrackets(show: Boolean) {
        resizeFrame.bracketsVisible = show
        bracketHideJob?.cancel()
        bracketHideJob = null
        if (!show) return
        scheduleBracketAutoHide()
    }

    /**
     * 排一次「一段时间没动就收起」的计时。
     *
     * 拖动期间**不排**：手指按在角上时把手消失会让拖动中断（用户起手常失败）。
     * 松手后再重新计时。
     */
    private fun scheduleBracketAutoHide() {
        bracketHideJob?.cancel()
        bracketHideJob = service.lifecycleScope.launch {
            delay(BRACKET_AUTO_HIDE_MS)
            if (!resizeFrame.isDragging) resizeFrame.bracketsVisible = false
        }
    }

    /**
     * 开始拖角：把面板的缩放轴心设成自身中心，于是「向外拖 = 等比放大」不会往一边跑。
     *
     * 预览只改 [View.getScaleX]/[View.getScaleY]（纯绘制变换，文字仍是矢量绘制的），
     * 松手才按新尺寸重建键盘——每帧重建会把输入卡住。
     */
    private fun beginFloatingScalePreview() {
        floatingScaleAtDragStart = LandscapeShapeState.floatingScale
        surface.pivotX = surface.width / 2f
        surface.pivotY = surface.height / 2f
    }

    private fun previewFloatingScale(scale: Float) {
        val base = floatingScaleAtDragStart.takeIf { it > 0f } ?: LandscapeShapeState.floatingScale
        val ratio = (scale / base).coerceIn(0.5f, 2f)
        surface.scaleX = ratio
        surface.scaleY = ratio
    }

    /** 松手：落盘比例、清掉预览变换，再按新宽度与高度重铺键盘。 */
    private fun commitFloatingScale(scale: Float) {
        surface.scaleX = 1f
        surface.scaleY = 1f
        LandscapeShapeState.saveFloatingScale(service, scale)
        shapeSignature = ""
        applyShapeVisuals()
        updateLandscapeBodyLimit()
        // 面板尺寸变了，把手层与拖动条必须按**新的面板 bounds** 重新布局，并抬回最上层：
        // 否则它们还停在旧尺寸的坐标上（放大后角点与灰条都点不中，绿框再也唤不出来）。
        // 变换残留同样要清掉——预览时缩放过父容器，命中坐标会整体被放大。
        surface.post {
            surface.scaleX = 1f
            surface.scaleY = 1f
            resizeFrame.requestLayout()
            floatingGrip.requestLayout()
            resizeFrame.bringToFront()
            floatingGrip.bringToFront()
            surface.invalidate()
            // 面板顶边/底边都变了：让系统重新记一次可视区域。
            service.requestInsetsRefresh()
        }
    }

    /**
     * 悬浮面板高度（px）：**默认基准高 × 缩放因子**，与宽度同一个因子，因此拖角是等比缩放。
     *
     * 默认档（scale = 1）固定为「顶栏 + 键区下限」，有候选/无候选都一样高，面板不会因为
     * 候选行出现而上下抖。手动放大后允许长到屏高 60%：默认档的 42/45% 上限只约束默认值，
     * 不该限制用户自己拖出来的尺寸。
     */
    private fun floatingPanelHeightPx(): Int {
        // 悬浮面板整高 236 dp = 708 px：顶栏 69 dp + 4 行键帽 4×32 dp + 3 条行缝 3×7.6 dp
        // + 面板内底部留白 16 dp。与全宽面板同一个算式（见 updateLandscapeBodyLimit），
        // 只是顶栏更高、底部不是导航栏而是面板自己的圆角留白。
        val base = dp(LandscapeShapeGeometry.FLOATING_PANEL_HEIGHT_DP)
        val scale = LandscapeShapeState.floatingScale.coerceIn(
            LandscapeShapeGeometry.FLOATING_SCALE_MIN,
            LandscapeShapeGeometry.FLOATING_SCALE_MAX,
        )
        val cap = resources.displayMetrics.heightPixels *
            LandscapeShapeGeometry.FLOATING_MAX_SCALED_HEIGHT_PERCENT / 100
        return (base * scale).toInt().coerceIn(1, cap)
    }

    /** 当前面板位置占行程的比例，用来写回偏好。 */
    private fun currentFloatingRatioX(): Float =
        LandscapeShapeGeometry.floatingRatioX(floatingOffsetX, floatingRangeX().toInt())

    private fun currentFloatingRatioY(): Float = ratioYForTranslationY(floatingOffsetY)

    /**
     * 形态按钮的入口：所有形态切换都从这里过一遍，保证「悬浮里不能进分割」这条规则。
     *
     * 悬浮形态下分割按钮本来是收起的，这里再挡一次是防脚本/无障碍路径绕过按钮可见性。
     */
    private fun selectLandscapeShape(target: LandscapeShape) {
        if (!isLandscapeNow()) {
            LandscapeShapeState.select(service, LandscapeShape.NORMAL)
            return
        }
        if (target == LandscapeShape.SPLIT && !splitShapeAllowed()) {
            return
        }
        LandscapeShapeState.select(service, target)
    }

    /**
     * 「空格分割比例」在设置里改完了：就地把当前这块键盘按新缝宽重铺。
     *
     * 缝宽是按键几何的一部分：[Keyboard] 构造时按偏好算出 `splitSpacePercent`/`splitGap`，
     * 缓存里的键盘不会自己变；换新输入视图那条路又依赖框架把新视图挂回窗口，实测不可靠。
     * 这里清掉键盘缓存重建当前页，再强制重算一次面板（缺口宽度、分割态），走的是和切换
     * 形态同一条刷新，不另开通道。下一帧就是新比例，不需要杀进程，也不必等下一次唤起。
     */
    internal fun onSplitSpacePercentChanged() {
        if (!::surface.isInitialized) return
        keyboardWindow.refreshKeyboards(isAll = true)
        // 面板宽度/缺口没有布局变化可依赖，签名一致时 applyShapeVisuals 会提前返回：
        // 显式失效一次，保证面板按新缝宽重画（重新调用是幂等的）。
        shapeSignature = ""
        applyShapeVisuals()
        updateLandscapeBodyLimit()
    }

    /**
     * 横屏按键区高度预算：面板总高不超过屏高 55%，扣掉候选栏与底部留白。
     *
     * 全键盘与九宫格共用同一份预算：前者按它缩放按键，后者按它压缩行高，横屏下两种
     * 布局的键盘块高度因此一致。竖屏给 0，表示完全按主题高度渲染，外观与行为不受影响。
     *
     * 「用户高度」取键盘自己算出来的整块高度（[KeyboardWindow.naturalBoardHeight]），
     * 于是把键盘调矮的用户不会被重新拉高，调高的用户被压到可用空间为止。
     */
    private fun updateLandscapeBodyLimit() {
        val floating = isLandscapeNow() && LandscapeShapeState.current() == LandscapeShape.FLOATING
        val limit =
            if (isLandscapeNow()) {
                // 横屏顶栏已经把预编辑并进同一行：不再额外扣 preedit 槽（旧实现扣掉
                // 126 px，按键区只剩 312 px、键帽被压到 20 dp）。
                val header = barHeightPx
                // 键盘底行必须算进去：它不参与缩放，漏掉就会把面板顶出上限、并挤扁顶栏。
                val footer = keyboardWindow.footerHeight
                // 面板总高 = 候选栏 + 按键区 + 键盘底行 + 底部留白。悬浮形态底边那 90 dp
                // 空隙不算在面板之内（它是面板之外的一段空白），面板里面只留圆角那一格。
                val bottomPadding = keyboardBottomPaddingPx + footer +
                    if (floating) dp(LandscapeShapeGeometry.FLOATING_BOTTOM_INSET_DP) else lastNavInset
                // 横屏面板高度以主题的 keyboard_height_land 为准（224 dp = 672 px）：
                // 顶栏 52 dp + 4 行键帽 4×32 dp + 3 条行缝 + 底部导航留白 = 224 dp，
                // 按键区因此恰好 444 px（见 LandscapeShapeGeometry.bodyHeight）。
                // 悬浮形态的面板由 [floatingPanelHeightPx] 定（236 dp = 708 px），
                // 扣掉 69 dp 顶栏与 16 dp 面板内留白后是 453 px。
                val panel =
                    if (floating) {
                        floatingPanelHeightPx()
                    } else {
                        keyboardWindow.naturalBoardHeight()
                            .takeIf { it > 0 }
                            ?: dp(theme.style.keyboardHeightLand)
                    }
                // 屏幕里放得下是唯一硬边界：主题高度再离谱也不会把面板顶出屏幕。
                val body = LandscapeShapeGeometry.bodyHeight(panel, header, bottomPadding)
                val room =
                    LandscapeShapeGeometry.bodyHeight(resources.displayMetrics.heightPixels, header, bottomPadding)
                body.coerceIn(0, room)
            } else {
                0
            }
        // 九宫格按这份预算压自己的板高：它不走 KeyboardWindow 的几何换算，只能从这里取。
        LandscapeShapeState.bodyBudgetPx = limit
        keyboardWindow.updateLandscapeBodyLimit(limit)
    }

    /**
     * 首次测量前估算导航栏留白。
     *
     * 真正的高度要等 `onApplyWindowInsets`；但高度预算必须在第一块键盘构建时就有值，
     * 否则面板会在首帧之后才收紧，系统按面板顶边记录的可视区域就过期了，屏幕上方留下
     * 一条透明带。这里取系统 dimen 并套用与 [onApplyWindowInsets] 相同的 24dp 上限。
     */
    private fun estimateNavBarInset(): Int {
        if (!isLandscapeNow()) return 0
        val id = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val raw = if (id > 0) runCatching { resources.getDimensionPixelSize(id) }.getOrDefault(0) else 0
        return minOf(raw, dp(24))
    }

    /** 最近一次上报给系统的面板顶边（px），用来判断可视区域是否需要重算。 */
    private var lastReportedPanelTop = -1

    /** 上次按哪种形态铺左右留白（悬浮形态键区不留白），形态变了要重铺键区宽度。 */
    private var lastPaddingFloating: Boolean? = null

    private fun onSurfaceSizeChanged(w: Int, h: Int) {
        // 候选栏底边先写：形态裁剪要用它定位分割缺口的上沿，晚一步就会用上一帧（或 0）
        // 的值画一帧被切开的候选栏。
        surface.setKeyAreaTop(inputBar.view.bottom)
        // 旋转或面板尺寸变化后重新摆放形态：这里只改布局参数，重复调用不会再触发重建。
        applyShapeVisuals()
        updateLandscapeBodyLimit()
        // 纵向行程取决于面板顶边，量完尺寸才知道，必须重新摆一次位置。
        if (isLandscapeNow() && LandscapeShapeState.current() == LandscapeShape.FLOATING) {
            applyFloatingOffset(
                panelWidth = if (w > 0) w else surface.width,
                screenWidth = resources.displayMetrics.widthPixels,
            )
        }
        // 面板顶边变了（高度预算收紧、形态切换）：系统缓存的 visibleTopInsets 已经过期，
        // 不重新上报就会在面板上方留一条透明带。
        val top = keyboardView.top + keyboardTranslationY().toInt()
        if (top > 0 && top != lastReportedPanelTop) {
            lastReportedPanelTop = top
            service.requestInsetsRefresh()
        }
    }

    /**
     * 「切换布局」：在 26 键全键盘与九宫格之间切换。
     *
     * 回全键盘走主键盘的挂载路径（[KeyboardWindow.onAttached] 会把 `t9BoardVisible` 归零）；
     * 去九宫格用 [KeyboardWindow.attachT9Board]：它不过编辑器 ASCII 判断，纯 ASCII 输入框里
     * 不会刚切过去就被弹回来。
     */
    private fun toggleKeyboardLayout() {
        val prefs = SmartInputPrefs(service)
        if (isLandscapeNow() && isFloatingNow()) {
            // 悬浮面板是独立窗口：T9 板面换 board 会把面板 detach 掉（实测点完键盘整块消失、
            // 焦点落回 launcher），requestShowSelf 兜不住。悬浮态只记住偏好、刷新按钮态，
            // 等离开悬浮（或回竖屏）再生效——面板与形态一个像素都不动。
            prefs.layout = if (prefs.layout == "t9") "qwerty" else "t9"
            styleShapeBar()
            return
        }
        val wasFloating = isFloatingNow()
        if (prefs.layout == "t9") {
            prefs.layout = "qwerty"
            windowManager.attachWindow(keyboardWindow)
        } else {
            prefs.layout = "t9"
            keyboardWindow.attachT9Board()
        }
        styleShapeBar()
        shapeSignature = ""
        applyShapeVisuals()
        updateLandscapeBodyLimit()
        if (wasFloating) {
            // 悬浮形态换窗口会把面板 detach 掉（实测点完输入法直接收起）：换完立刻把面板
            // 重新铺一次并请求显示，形态、位置、尺寸都保持原样。
            service.requestInsetsRefresh()
            service.requestShowSelf(0)
        }
    }

    /**
     * 设置页改了「键盘布局」（九宫格 ↔ 全键盘）：让在屏的这块键盘立刻换成新板面。
     *
     * 之前只有两条迟到的生效路径：`KeyboardWindow.onAttached()` 在每次挂载主键盘时读一次
     * 布局，`T9Window.onStartInput()` 在输入框重新开始时发现偏好已变才退回全键盘。于是设置
     * 改完返回，屏上还是旧板面，用户得先切一次 123/符 再回字母页（重新挂载主键盘），或者
     * 干脆重启输入法。这里补上「偏好一变当场换板」这一条。
     *
     * 只在**主键盘**（26 键或九宫格）在屏时动手：符号 / 数字 / 表情这些面板不动，等它们
     * 自己回主键盘时由 [KeyboardWindow.onAttached] 按新偏好挂载，免得把用户正在用的面板
     * 顶掉。换完重算横屏形态与高度预算——两套板子的面板高度、分割/悬浮按钮可用性都不同。
     */
    fun applyKeyboardLayoutPref() {
        if (!::surface.isInitialized) return
        val wantT9 = SmartInputPrefs(service).layout == "t9"
        val onT9 = keyboardWindow.t9BoardVisible && !windowManager.isAttached(keyboardWindow)
        // 主键盘在屏：26 键挂的是 KeyboardWindow，九宫格挂的是 T9Window（由标记跟踪）。
        if (!windowManager.isAttached(keyboardWindow) && !onT9) return
        when {
            // 纯 ASCII / 密码输入框里不强行换九宫格（下次主键盘挂载时 onAttached 会按偏好来）。
            wantT9 && !onT9 -> {
                if (!keyboardWindow.allowT9LayoutSwitch) return
                keyboardWindow.attachT9Board()
            }
            !wantT9 && !windowManager.isAttached(keyboardWindow) -> windowManager.attachWindow(keyboardWindow)
            else -> return
        }
        styleShapeBar()
        shapeSignature = ""
        applyShapeVisuals()
        updateLandscapeBodyLimit()
    }

    private fun updateKeyboardSize() {
        bottomPaddingSpace.updateLayoutParams {
            height = keyboardBottomPaddingPx
        }
        val sidePadding = keyboardSidePaddingPx
        // 悬浮面板只有屏宽的三分之一：再留 25 dp 侧边距，10 列键帽会被压到 50 px 宽。
        // 悬浮形态的键区因此直接铺满面板宽度（实测键帽 65 px、缝 18 px），顶栏仍按主题留白。
        val keyAreaPadding = if (isFloatingNow()) 0 else sidePadding
        val unset = LayoutParams.UNSET
        if (keyAreaPadding == 0) {
            // hide side padding space views when unnecessary
            leftPaddingSpace.visibility = View.GONE
            rightPaddingSpace.visibility = View.GONE
            windowManager.view.updateLayoutParams<LayoutParams> {
                startToEnd = unset
                endToStart = unset
                startOfParent()
                endOfParent()
            }
        } else {
            leftPaddingSpace.visibility = View.VISIBLE
            rightPaddingSpace.visibility = View.VISIBLE
            leftPaddingSpace.updateLayoutParams {
                width = keyAreaPadding
            }
            rightPaddingSpace.updateLayoutParams {
                width = keyAreaPadding
            }
            windowManager.view.updateLayoutParams<LayoutParams> {
                startToStart = unset
                endToEnd = unset
                startToEndOf(leftPaddingSpace)
                endToStartOf(rightPaddingSpace)
            }
        }
        preedit.ui.root.setPadding(sidePadding, 0, sidePadding, 0)
        inputBar.view.setPadding(sidePadding, 0, sidePadding, 0)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val rawInset = getNavBarBottomInset(insets)
        // 横屏：系统给的导航栏 frame 高度（约 48dp）含手势指示条留白，键盘只要让开
        // 可见的导航条（约 24dp）即可，否则 55% 的高度预算会被它吃掉一整行按键。
        val navInset = if (isLandscapeNow()) minOf(rawInset, dp(24)) else rawInset
        // 悬浮面板纵向拖到最上时不能压住状态栏，它的行程要从状态栏下沿算起。
        val status = WindowInsetsCompat.toWindowInsetsCompat(insets, this)
            .getInsets(WindowInsetsCompat.Type.statusBars())
            .top
        if (status != statusBarInset) {
            statusBarInset = status
            if (::surface.isInitialized && surface.translationY != 0f) {
                // 行程变了：把当前位置按新行程折回去，避免面板跑到屏幕外。
                floatingOffsetY = translationYForRatioY(LandscapeShapeState.floatingOffsetY)
                surface.translationY = floatingOffsetY
            }
        }
        if (navInset != lastNavInset) {
            lastNavInset = navInset
            updateLandscapeBodyLimit()
        }
        bottomPaddingSpace.updateLayoutParams<LayoutParams> {
            bottomMargin = navInset
        }
        // bottomPaddingSpace already accounts for navigation insets. The sheet is
        // constrained above it, so its own margin must continue reserving the footer.
        voicePanel.updateLayoutParams<LayoutParams> {
            bottomMargin = windowManager.footerHeight
        }
        return insets
    }

    fun startInput(
        info: EditorInfo,
        restarting: Boolean = false,
    ) {
        // A new editor never inherits the previous editor's idle suppression.
        suppressIdleCandidates = false
        tailCompletion.clear()
        // 数字串属于上一个输入框：换框后不能拿旧的前缀去补全新框里的号码。
        com.liyu.ime.smart.NumberAssociationController.shared.reset()
        // 词联想的「上一个词」同理属于上一个输入框，换框即断链。
        com.liyu.ime.smart.WordAssociationController.shared.reset()
        tailCompletionEditor = info.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            info.inputType and InputType.TYPE_MASK_VARIATION in setOf(
                InputType.TYPE_TEXT_VARIATION_NORMAL,
                InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
                InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
            ) && info.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII == 0 &&
            info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0
        updateEnterKeyLabel(info)
        broadcaster.onStartInput(info, restarting)
        if (PinyinTouchCalibration.isCalibrationEditor(service, info)) {
            screenshotChip.onKeyboardHidden()
        } else {
            screenshotChip.onKeyboardShown()
        }
        // 换输入框：敏感判定已在 onStartInput 刷新，提示条在这里重新取一次结论。
        refreshSecureInputNotice()
        if (!restarting) {
            windowManager.attachWindow(KeyboardWindow)
        }
    }

    /** 键盘 dismissed：停掉监听并收起截图提示条。 */
    fun onKeyboardHidden() {
        tailCompletionEditor = false
        tailCompletion.clear()
        voiceUi.onKeyboardHidden()
        screenshotChip.onKeyboardHidden()
        secureInputNotice.hide()
    }

    /** 编辑器结束（`onFinishInput`）：敏感状态已清空，提示条立即撤销。 */
    fun onSensitiveInputChanged() {
        refreshSecureInputNotice()
    }

    /**
     * 「安全输入」提示条只在键盘主页出现。
     *
     * 面板窗口（符号、表情、剪贴板…）把同一格用作了自己的标题与返回键，那是有可见内容的
     * 交互区，提示条压上去会把返回键盖掉，所以让位。
     */
    private fun refreshSecureInputNotice() {
        if (windowManager.isAttached(keyboardWindow)) {
            secureInputNotice.refresh()
        } else {
            secureInputNotice.hide()
        }
    }

    /**
     * Asks for the gallery read permission once per install. The request must
     * come from an activity, so [ScreenshotChipController] starts the
     * transparent one; the IME service only supplies the flag guard.
     */
    private fun requestScreenshotPermissionOnce() {
        // InputView attachment can post this callback before its first editor is bound.
        if (PinyinTouchCalibration.state.value.token != null) return
        if (!screenshotChip.needsPermission) return
        val prefs = service.getSharedPreferences("screenshot_send", Context.MODE_PRIVATE)
        if (prefs.getBoolean("permission_requested", false)) return
        prefs.edit().putBoolean("permission_requested", true).apply()
        screenshotChip.requestPermission(service)
        // The permission activity briefly takes focus and hides the IME; ask the
        // system for the keyboard back so the user can keep typing afterwards.
        keyboardView.postDelayed({ runCatching { service.requestShowSelf(0) } }, 1_500)
    }

    fun updateEnterKeyLabel(info: EditorInfo) {
        enterKeyDisplay.updateLabelOnEditorInfo(info)
    }

    internal fun showTypingPreview(text: String?, native: CompositionProto?) {
        val changed = previewText != text
        previewText = text
        val finalNative = native.takeIf { text == null }
        if (changed || finalNative != null) {
            val actual = if (finalNative != null && candidatesMode == PopupCandidatesMode.ALWAYS_SHOW) {
                CompositionProto()
            } else finalNative
            preedit.showTypingPreview(text, actual)
        }
        if (changed && text != null) {
            tailCompletion.clear()
            dismissCandidateActionMenu()
        }
    }

    internal fun clearTypingEditorDisplay() {
        showTypingPreview(null, CompositionProto())
        compactCandidates.hideShownCandidates()
        broadcaster.onCandidateListUpdate(emptyCandidates)
        tailCompletion.clear()
        dismissCandidateActionMenu()
    }

    /**
     * 空格键的改写提交：当前高亮候选被大小写归一顶替过时返回改写文本，否则 `null`。
     *
     * 交给 [com.liyu.ime.core.TrimeInputMethodService.commitTextDroppingComposition] 后与
     * 点选走完全相同的提交路径，保证「看到什么就上屏什么」。
     */
    internal fun spaceCommitCorrection(): String? = compactCandidates.spaceCommitCorrection()

    override fun handleRimeMessage(it: RimeMessage<*>) {
        when (it) {
            is RimeMessage.SchemaMessage -> {
                tailCompletion.clear()
                broadcaster.onRimeSchemaUpdated(it.data)

                windowManager.attachWindow(KeyboardWindow)
            }

            is RimeMessage.OptionMessage -> {
                broadcaster.onRimeOptionUpdated(it.data)

                if (it.data.option == "_liquid_keyboard") {
                    ContextCompat.getMainExecutor(service).execute {
                        windowManager.attachWindow(LiquidWindow)
                        liquidWindow.setDataByIndex(0)
                    }
                }
                // 简繁/中英切换不产生候选响应，但会改变显示策略（去繁体、去拉丁），
                // 所以按当前响应重排一次候选横条。
                if (it.data.option in DISPLAY_POLICY_OPTIONS) compactCandidates.refreshColors()
            }

            is RimeMessage.StatusMessage -> broadcaster.onInputStatusUpdate(it.data)

            is RimeMessage.CompositionMessage -> {
                tailCompletion.clear()
                val data = if (candidatesMode == PopupCandidatesMode.ALWAYS_SHOW) {
                    CompositionProto()
                } else {
                    it.data
                }
                if (data.length > 0) suppressIdleCandidates = false
                broadcaster.onCompositionUpdate(data)
            }

            is RimeMessage.BulkCandidatesMessage -> renderBulkCandidates(it)

            else -> {}
        }
        broadcastKeyAppearanceUpdate()
    }

    private fun renderBulkCandidates(message: RimeMessage.BulkCandidatesMessage) {
        com.liyu.ime.smart.FastTypeTrace.log(
            "cand render count=${message.data.candidates.size} " +
                "first=${message.data.candidates.take(4).joinToString("|") { it.text }}",
        )
        if (shouldHideIdleCandidates(message)) {
            compactCandidates.hideShownCandidates()
            broadcaster.onCandidateListUpdate(emptyCandidates)
        } else {
            message.context?.let { context -> compactCandidates.updateCandidates(message.data, context) }
            broadcaster.onCandidateListUpdate(message.data)
            tailCompletion.update(message.context, message.data.candidates)
            if (message.data.candidates.isNotEmpty()) suppressIdleCandidates = false
        }
    }

    /**
     * 数字联想上下文变了（数字上屏、数字串结束）。
     *
     * 数字页的「1」…「0」是 `commit` 直提，不产生引擎响应，所以候选条不会自己重建；
     * 由宿主在上屏后调一次。只有确实有联想行要显示或要撤掉时才动候选条，避免打断
     * 正在进行的普通组合。
     */
    fun onNumberAssociationChanged() {
        if (!compactCandidates.showNumberAssociation()) return
        broadcaster.onCandidateListUpdate(emptyCandidates)
    }

    /**
     * 词联想的上下文变了（刚上屏一个词，或联想被「忘记」）。
     *
     * 引擎提交不产生空组合的候选响应，所以候选条不会自己重建；由宿主在上屏后调一次。
     * 词联想行与数字联想行互斥（数字串正在输入时数字行优先），两个重建都试一次：
     * 真正有变化的那个才动候选条，避免打断正在进行的普通组合。
     */
    fun onWordAssociationChanged() {
        if (compactCandidates.showWordAssociation()) {
            broadcaster.onCandidateListUpdate(emptyCandidates)
            return
        }
        // 词联想撤掉后把位置还给数字联想（数字串正在输入时那一行仍然优先）。
        if (compactCandidates.showNumberAssociation()) {
            broadcaster.onCandidateListUpdate(emptyCandidates)
        }
    }

    /** 词联想条目被删掉：按新表重排一次，那一行当场消失。 */
    override fun afterWordAssociationForgotten() {
        compactCandidates.showWordAssociation()
        broadcaster.onCandidateListUpdate(emptyCandidates)
    }

    /** 数字记忆条目被删掉：按新库重排一次，那一行当场消失。 */
    override fun afterNumberMemoryForgotten() {
        compactCandidates.showNumberAssociation()
        broadcaster.onCandidateListUpdate(emptyCandidates)
    }

    fun updateSelection(
        start: Int,
        end: Int,
    ) {
        // Typing again or moving the caret means the user wants suggestions
        // back; the caret reset to the empty start position does not count.
        if (start > 0 || start != end) suppressIdleCandidates = false
        broadcaster.onSelectionUpdate(start, end)
    }

    /**
     * Called by the service when [android.view.inputmethod.InputMethodService.onUpdateSelection]
     * reports a backward jump that the input method itself cannot have caused.
     *
     * The host editor was reset under the composition (a chat app clearing the
     * box after send, or a large external deletion). Prediction candidates for
     * the discarded text are dropped from the strip right away; a composition
     * that is still alive is cleared by the caller. The native menu itself is
     * not cleared, so nothing can desynchronize the engine.
     */
    fun onEditorClearedExternally() {
        tailCompletion.clear()
        suppressIdleCandidates = true
        com.liyu.ime.smart.NumberAssociationController.shared.reset()
        // 编辑器内容被宿主清空：上一个词已经不在光标前，词联想断链。
        com.liyu.ime.smart.WordAssociationController.shared.reset()
        compactCandidates.hideShownCandidates()
        broadcaster.onCandidateListUpdate(emptyCandidates)
    }

    /**
     * True only for a response that carries no composition while idle
     * candidates are suppressed. The response context is the composition of
     * this exact response; the cached status would still describe the previous
     * key when the candidate message arrives.
     */
    private fun shouldHideIdleCandidates(message: RimeMessage.BulkCandidatesMessage): Boolean =
        CandidatePresentation.shouldHideIdleCandidates(
            suppressIdle = suppressIdleCandidates,
            compositionLength = message.context?.composition?.length,
            candidateCount = message.data.candidates.size,
        )

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean = inputBar.handleInlineSuggestions(response)

    override fun onDetachedFromWindow() {
        tailCompletionEditor = false
        tailCompletion.clear()
        if (LandscapeShapeState.onChanged != null) LandscapeShapeState.onChanged = null
        ViewCompat.setOnApplyWindowInsetsListener(this, null)
        // cancel the notification job and clear all broadcast receivers,
        // implies that InputView should not be attached again after detached.
        updateWindowViewHeightJob.cancel()
        modelReloadJob.cancel()
        voiceUi.release()
        screenshotChip.detach()
        secureInputNotice.detach()
        popup.root.removeAllViews()
        broadcaster.clear()
        super.onDetachedFromWindow()
    }

    private companion object {
        /** Height of the dead band under the candidate strip, in dp. */
        const val CANDIDATE_EDGE_GUARD_DP = 4

        /** 四角缩放把手在多久没有操作后自动收起（ms）。 */
        private const val BRACKET_AUTO_HIDE_MS = 10_000L

        /** 悬浮面板顶部拖动条的浅灰（浅色面板 / 深色面板各一档）。 */
        /**
         * 横屏顶栏高度（dp）。
         *
         * 主题的「候选行 32 dp + 注释行 12 dp」= 44 dp 是竖屏两行排版的尺寸；横屏屏高只有
         * 1080 px，44 dp 仍让面板总高落在 42% 预算内（实测 424 px = 39.3%），再往下压
         * 就会让候选行压到键帽上。
         */
        /** 横屏顶栏高度（dp）：微信同机实测全宽 147 px = 52 dp、悬浮 195 px = 69 dp。 */
        private const val LANDSCAPE_BAR_HEIGHT_DP = 52

        /** 悬浮形态的顶栏更高（拖动条 + 候选/工具行都在这条里）。 */
        private const val LANDSCAPE_FLOATING_BAR_HEIGHT_DP = 69

        /** 横屏九宫格键面字号相对主题值的系数：键帽不动，只把字收小。 */
        private const val LANDSCAPE_T9_TEXT_SCALE = 0.75f

        private const val BAR_COLOR_LIGHT = 0xFF8E9299.toInt()
        private const val BAR_COLOR_DARK = 0xFFB9BDC4.toInt()

        /**
         * Engine options that only change how the current menu is displayed.
         *
         * The menu itself is unchanged, so the strip has to re-apply the display
         * policy instead of waiting for the next candidate response.
         */
        val DISPLAY_POLICY_OPTIONS = setOf("traditionalization", "ascii_mode")
    }
}
