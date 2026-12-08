/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.core.view.children
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.theme.Theme
import com.liyu.ime.broadcast.EnterKeyDisplayDelegate
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.ime.popup.PopupDelegate
import com.liyu.ime.smart.FastTypeTrace
import com.liyu.ime.smart.KeyBindingHint
import com.liyu.ime.smart.KeyboardEdgeExclusion
import timber.log.Timber

// TODO: move layout calculation responsibilities from Keyboard to KeyboardView using ConstraintLayout
@SuppressLint("ViewConstructor")
class KeyboardView(
    context: Context,
    private val theme: Theme,
    private val keyboard: Keyboard,
    val popup: PopupDelegate,
    val service: TrimeInputMethodService,
    private val keyboardActionListener: KeyboardActionListener,
    private val enterKeyDisplay: EnterKeyDisplayDelegate,
) : FrameLayout(context) {

    private val keys get() = keyboard.keys
    var smartFeaturesEnabled = true

    /**
     * 横屏形态把按键区等比压矮后，[Keyboard.height] 仍是主题高度。
     * 这里给出实际按键区高度，让测量结果跟着形态走，父容器才会一起收紧。
     */
    var heightOverride: Int = 0
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /**
     * 悬浮形态的键帽不透明度（0–255）。只压键帽底面，键帽上的文字照原样不透明：
     * 面板浮在应用上时既能透出底下的内容，又不会把字也一起冲淡。
     */
    var panelCapAlpha: Int = 255
        set(value) {
            val clamped = value.coerceIn(0, 255)
            if (field == clamped) return
            field = clamped
            children.filterIsInstance<KeyView>().forEach { it.capAlpha = clamped }
            invalidate()
        }

    internal val bindingHint by lazy { KeyBindingHint(context) }

    private val smartTouch by lazy {
        com.liyu.ime.smart.SmartKeyboardPointerDispatcher(this, service, keys, keyboardActionListener)
    }
    internal val pinyinTouchLayout get() = smartTouch.pinyinTouchLayout

    /** Enabled only by KeyboardWindow for the two personal settings boards. */
    var settingsPage: Int = -1
        set(value) {
            field = value
            children.filterIsInstance<KeyView>().forEach { it.allowSwipeDetection = value < 0 }
        }
    var suppressSettingsTouches = false
    private var blockedSettingsGesture = false
    private val settingsSwipe = SettingsPageSwipe(ViewConfiguration.get(context).scaledTouchSlop.toFloat())

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (settingsPage >= 0) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) blockedSettingsGesture = suppressSettingsTouches
            if (suppressSettingsTouches || blockedSettingsGesture) {
                // A touch that began over a moving page stays canceled even
                // when the animation finishes before the finger is released.
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    blockedSettingsGesture = false
                }
                return true
            }
        }
        if (smartFeaturesEnabled && settingsPage < 0 && smartTouch.dispatch(event)) return true
        return super.dispatchTouchEvent(event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (settingsPage < 0) return super.onInterceptTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> settingsSwipe.begin(event.x, event.y)
            MotionEvent.ACTION_POINTER_DOWN -> settingsSwipe.cancel()
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> settingsSwipe.move(event.x, event.y)
            MotionEvent.ACTION_CANCEL -> settingsSwipe.cancel()
        }
        if (settingsSwipe.intercept) {
            // ViewGroup sends ACTION_CANCEL to the originating card. Clear the
            // keyboard's combo anchor too; the destination never inherits it.
            keyboard.firstPressedKeyIndex = -1
            return true
        }
        return super.onInterceptTouchEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (settingsPage < 0) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> settingsSwipe.begin(event.x, event.y)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> settingsSwipe.cancel()
            MotionEvent.ACTION_MOVE -> settingsSwipe.move(event.x, event.y)
            MotionEvent.ACTION_UP -> {
                val direction = settingsSwipe.release(event.x, event.y)
                val action = when {
                    direction < 0 && settingsPage == 0 -> "CleanSettingsPage2"
                    direction > 0 && settingsPage == 1 -> "CleanSettingsPage1"
                    else -> null
                }
                action?.let { keyboardActionListener.onAction(theme.resolveAction(it)) }
            }
        }
        // Blank gaps also belong to the safe paging surface, not the app below.
        return true
    }

    internal val labelEnter: String
        get() = enterKeyDisplay.keyLabel
    internal val keyTextSize = theme.style.keyTextSize
    internal val keyLongTextSize = theme.style.keyLongTextSize.takeIf { it > 0 } ?: keyTextSize
    internal val symbolTextSize = theme.style.symbolTextSize.takeIf { it > 0 } ?: keyTextSize
    internal val popupOnKeyPress by AppPrefs.defaultInstance().keyboard.popupOnKeyPress
    internal val hookShiftArrow: Boolean by AppPrefs.defaultInstance().keyboard.hookShiftArrow
    internal val hideKeySymbol: Boolean by AppPrefs.defaultInstance().keyboard.hideKeySymbol
    internal val hideKeyHint: Boolean by AppPrefs.defaultInstance().keyboard.hideKeyHint
    internal val showFooterBar: Boolean by AppPrefs.defaultInstance().keyboard.showFooterBar

    init {
        setWillNotDraw(false)
        buildKeyViews()
    }

    private fun buildKeyViews() {
        removeAllViews()

        keys.forEachIndexed { index, key ->
            val keyView = createKeyView(index, key)
            keyView.capAlpha = panelCapAlpha
            addView(keyView)
        }
    }

    private fun createKeyView(index: Int, key: Key): KeyView = KeyView(context, theme, key, keyboard, this, keyboardActionListener).apply {
        id = index

        val totalWidth = key.width + key.extraWidthLeft + key.extraWidthRight
        layoutParams = LayoutParams(totalWidth, key.height)

        translationX = (key.x - key.extraWidthLeft).toFloat()
        translationY = key.y.toFloat()

        val referenceRow = keyboard.usesReferenceRowGeometry && key.row < 3
        val contentKey = if (keyboard.usesReferenceLetterGeometry)
            key.getCode(KeyBehavior.CLICK) in android.view.KeyEvent.KEYCODE_A..android.view.KeyEvent.KEYCODE_Z
        else key.getCode(KeyBehavior.CLICK) != android.view.KeyEvent.KEYCODE_DEL
        val horizontal = if (referenceRow && contentKey) {
            (com.liyu.ime.smart.ReferenceQwertyGeometry.GAP_X / 2 * resources.displayMetrics.density).toInt()
        } else {
            keyboard.horizontalGap / 2
        }
        val vertical = when {
            // 横屏的行缝是「行与行之间的空白」，不是压在键帽里的内边距：
            // Keyboard 已把主题行高（32 dp）整块交给键帽，再留内边距键帽就矮回去了。
            keyboard.landscapeMetrics -> 0
            referenceRow && contentKey ->
                (com.liyu.ime.smart.ReferenceQwertyGeometry.GAP_Y / 2 * resources.displayMetrics.density).toInt()
            referenceRow -> ((key.height - keyboard.referenceControlHeight) / 2 + keyboard.verticalGap / 2).coerceAtLeast(keyboard.verticalGap / 2)
            else -> keyboard.verticalGap / 2
        }
        setPadding(horizontal + key.extraWidthLeft, vertical, horizontal + key.extraWidthRight, vertical)
    }

    /** Only an actual globe/corner row is a footer; settings/action rows are not. */
    val footerHeight: Int
        get() {
            if (!showFooterBar || !theme.isIosStyle || keys.isEmpty()) return 0
            val lastRow = keys.filter { it.row == keys.maxOf { key -> key.row } }
            val codes = lastRow.map { it.getCode(KeyBehavior.CLICK) }
            return if (android.view.KeyEvent.KEYCODE_LANGUAGE_SWITCH in codes &&
                android.view.KeyEvent.KEYCODE_VOICE_ASSIST in codes) lastRow.maxOf { it.height } else 0
        }

    /** Fresh copies of the real footer keys: identical geometry, drawing and gestures. */
    fun createFooterView(): FrameLayout {
        val rowHeight = footerHeight
        // Footer bar hidden (or no dedicated globe/voice row): nothing to copy.
        // Callers already skip this via footerHeight == 0; stay non-throwing anyway.
        if (rowHeight <= 0) return FrameLayout(context)
        return object : FrameLayout(context) {
            private fun cancelKeyTouches() {
                val now = SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                children.forEach { it.dispatchTouchEvent(event) }
                event.recycle()
            }

            override fun onVisibilityChanged(changedView: android.view.View, visibility: Int) {
                super.onVisibilityChanged(changedView, visibility)
                if (visibility != VISIBLE) cancelKeyTouches()
            }

            override fun onDetachedFromWindow() {
                cancelKeyTouches()
                super.onDetachedFromWindow()
            }
        }.apply {
            val footerRow = keys.maxOf { it.row }
            keys.forEachIndexed { index, key ->
                if (key.row == footerRow) addView(createKeyView(index, key).apply { translationY = 0f })
            }
            minimumHeight = rowHeight
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fullWidth = keyboard.minWidth + paddingLeft + paddingRight
        val fullHeight =
            if (heightOverride > 0) heightOverride else keyboard.height + paddingTop + paddingBottom

        val measuredWidth = minOf(
            MeasureSpec.getSize(widthMeasureSpec),
            fullWidth,
        )

        measureChildren(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidth, fullHeight)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyEdgeGestureExclusions()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) applyEdgeGestureExclusions()
    }

    /**
     * 把 ⌫ 键所在的右侧条带报给系统，作为手势排除区。
     *
     * 真机 610 次按键里 lag>20ms 的 33 次全部落在 ⌫ 上（ev.x∈[1010,1027]，屏宽 1080，
     * P95=106ms / max=156ms），字母键恒 3~5ms：这是屏幕右边缘的系统防误触在扣事件。
     * API 29 以下没有该接口，直接跳过；系统对单条边还有 200dp 的排除预算，
     * 由 [KeyboardEdgeExclusion.rightEdgeAreas] 先自行裁剪，失败也不影响键盘可用。
     */
    private fun applyEdgeGestureExclusions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (width <= 0 || height <= 0) return
        val areas = KeyboardEdgeExclusion.rightEdgeAreas(
            hostWidth = width,
            hostHeight = height,
            density = resources.displayMetrics.density,
            deleteKeys = keys
                .filter { it.getCode(KeyBehavior.CLICK) == android.view.KeyEvent.KEYCODE_DEL }
                .map {
                    KeyboardEdgeExclusion.Target(
                        it.x - it.extraWidthLeft,
                        it.y,
                        it.x + it.width + it.extraWidthRight,
                        it.y + it.height,
                    )
                },
        )
        val rects = areas.map { Rect(it.left, it.top, it.right, it.bottom) }
        val published = runCatching { systemGestureExclusionRects = rects }
            .onFailure { Timber.w(it, "Unable to publish the keyboard edge exclusion") }
            .isSuccess
        FastTypeTrace.log {
            "edge_exclusion published=$published rects=" +
                rects.joinToString("|") { "${it.left},${it.top},${it.right},${it.bottom}" }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
    }

    fun invalidateAllKeys() {
        children.forEach { it.invalidate() }
    }

    fun invalidateKeyByIndex(index: Int) {
        getChildAt(index)?.invalidate()
    }

    val isCapsOn: Boolean
        get() = keyboard.mShiftKey?.isOn == true

    fun onDetach() {
        smartTouch.cancel()
        if (settingsPage >= 0) {
            // A programmatic page change can detach a still-held card. Stop
            // its long-press job before the old view becomes an overlay/cache.
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            settingsSwipe.cancel()
            keyboard.firstPressedKeyIndex = -1
            blockedSettingsGesture = false
        }
        popup.dismissAll()
    }
}
