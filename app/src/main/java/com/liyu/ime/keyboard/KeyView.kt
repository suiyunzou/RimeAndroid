/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import com.mikepenz.iconics.IconicsDrawable
import com.mikepenz.iconics.utils.sizeDp
import com.liyu.data.theme.Theme
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.ime.popup.PopupAction
import com.liyu.ime.popup.PopupDelegate
import com.liyu.ime.smart.FlickDirection
import com.liyu.ime.smart.KeyBadgePolicy
import com.liyu.ime.smart.KeyBindingLabels
import com.liyu.ime.smart.KeycapMark
import com.liyu.ime.smart.OfflinePrivacyPolicy
import com.liyu.util.sp
import splitties.dimensions.dp
import timber.log.Timber

/**
 * Corner marks are drawn at 65% of the theme's symbol ink. The alpha composites against the
 * key face underneath, so one constant reads as #999999 on the white keys of the light theme
 * and stays a matching grey against the grey keys of the dark theme.
 */
private const val CORNER_SYMBOL_ALPHA = 166

/** 长按连删时一次性读取的窗口长度（UTF-16 字符），之后按窗口尾部逐字记账。 */
private const val DELETE_WINDOW_CHARS = 64

/** 手势内删除栈最多保留多少个字符，超过就不再记账（回填也到此为止）。 */
private const val DELETE_UNDO_MAX_CHARS = 512

/**
 * 横屏字母墨迹系数（占键帽内高）。
 *
 * 横屏键帽内高只有 96 px，0.76 会把主题 24/26/40 sp 一起锁在约 45 px 墨迹；
 * 0.80 时 24 sp 的字母墨迹约 47 px，主题字号才真正生效。竖屏保持 0.76。
 */
private const val LANDSCAPE_LETTER_FIT = 0.80f

/**
 * 悬浮形态的字母墨迹系数。
 *
 * 悬浮键宽只有 65 px，0.80 会让 19.2 sp 的字（墨迹 43 px）几乎占满键面；
 * 0.60 把它压到约 36 px（目标 36 ±2），字与键面留出呼吸。只作用于横屏悬浮。
 */
private const val LANDSCAPE_FLOATING_LETTER_FIT = 0.60f

/**
 * 横屏角标带宽（占键帽高的比例）。
 *
 * 目标墨迹约为键帽高的 1/9（96 px 帽 → 约 11 px）。竖屏沿用 27%（墨迹 26 px）。
 */
private const val LANDSCAPE_BADGE_BAND = 0.19f

/** 悬浮角标带宽：与悬浮主字同比例收一档（墨迹约 9 px），不抢主字。 */
private const val LANDSCAPE_FLOATING_BADGE_BAND = 0.16f

@SuppressLint("ClickableViewAccessibility", "ViewConstructor")
class KeyView(
    context: Context,
    private val theme: Theme,
    private val key: Key,
    private val keyboard: Keyboard,
    private val keyboardView: KeyboardView,
    private val keyboardActionListener: KeyboardActionListener,
) : GestureFrame(context) {
    override val feedbackKeyCode: Int get() = key.getCode(KeyBehavior.CLICK)

    private val service: TrimeInputMethodService
        get() = keyboardView.service

    private val popup: PopupDelegate
        get() = keyboardView.popup

    /**
     * 手势内删除栈：左滑删除、长按连删都把删下来的字压在这里，右滑/上拨按原样 `commitText` 回填。
     * 作用域是一次手势——抬手或取消就清空，不做跨手势恢复。
     */
    private val deletedTextBuffer = ArrayDeque<String>()

    /**
     * 长按连删的可删文本窗口：**首拍只读一次** `getTextBeforeCursor`，之后每拍从窗口尾部取一个字。
     * 逐拍回读宿主文本会在 30ms 的节拍里同步等编辑器，直接拖慢触摸派发（见
     * `TrimeInputMethodService` 里 “读选区会同步等宿主” 的注释），所以这里只读一次。
     * [deleteWindowRemoved] 记录窗口尾部已经删掉几个字，回填时用得到。
     */
    private var deleteWindow: String? = null
    private var deleteWindowRemoved = 0

    private val smartPrefs = com.liyu.ime.smart.SmartInputPrefs(context)
    private val glidePrefs = com.liyu.ime.smart.GlidePrefs(context)
    private val flypyPrefs = com.liyu.ime.smart.FlypyPrefs(context)
    /**
     * Reused across draws. It used to be constructed twice per drawn key, i.e. thousands
     * of allocations a second on a full keyboard. The getters still read the live store,
     * so a changed display preference is picked up on the next frame.
     */
    private val referenceDisplayPrefs by lazy { com.liyu.ime.smart.ReferenceDisplayPrefs(context) }
    /** Bottom-right rebindable key (offline voice by default). */
    private val isCornerKey = key.getCode(KeyBehavior.CLICK) == KeyEvent.KEYCODE_VOICE_ASSIST
    private val isGlobeKey = key.getCode(KeyBehavior.CLICK) == KeyEvent.KEYCODE_LANGUAGE_SWITCH
    private val isShiftKey = key.click?.modifierKeyOnMask == KeyEvent.META_SHIFT_ON
    private val isReturnKey = key.getCode(KeyBehavior.CLICK) == KeyEvent.KEYCODE_ENTER

    /**
     * 长按回车换行（默认开）。主题自己给回车配了长按动作时让给主题，其余情况按住回车
     * 输入换行、点按仍是编辑器动作（发送/搜索）。
     */
    private val holdReturnLineBreak: Boolean
        get() = com.liyu.ime.smart.HoldReturnPolicy.takesOver(
            holdReturnEnabled = smartPrefs.holdReturnLineBreak,
            smartFeaturesEnabled = keyboardView.smartFeaturesEnabled,
            isReturnKey = isReturnKey,
            hasThemeLongPress = key.hasAction(KeyBehavior.LONG_CLICK),
        )

    override val wantsLongPress: Boolean get() = hasLongPress || holdReturnLineBreak
    private val isReferenceGlobe get() = isGlobeKey && theme.isIosStyle && key.click?.select.isNullOrEmpty()
    private val cornerIconPainter by lazy {
        com.liyu.ime.smart.RadialMenuView(context).apply { traditionalLabel = "简" }
    }
    private var variantDownX: Float? = null
    private var variantDownY: Float? = null
    internal var flickPreviewLabel: String? = null
        private set

    private fun bindingName(): String = when (val code = key.getCode(KeyBehavior.CLICK)) {
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> ('a'.code + code - KeyEvent.KEYCODE_A).toChar().toString()
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> ('0'.code + code - KeyEvent.KEYCODE_0).toChar().toString()
        KeyEvent.KEYCODE_SPACE -> "space"
        KeyEvent.KEYCODE_DEL -> "backspace"
        KeyEvent.KEYCODE_ENTER -> "enter"
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> "shift"
        else -> if (isEmojiKey()) "emoji" else key.getLabel().lowercase()
    }

    internal fun showFlickPreview(up: Boolean?) {
        if (up != null) dismissPopupPreview()
        flickPreviewLabel = if (up == null || !smartPrefs.allowsFlick(up)) null else {
            val code = key.getCode(KeyBehavior.CLICK)
            val name = bindingName()
            val custom = smartPrefs.binding(name, up)
            when {
                custom?.startsWith("text:") == true -> custom.removePrefix("text:").take(5)
                custom != null -> KeyBindingLabels.corner(custom)
                code == KeyEvent.KEYCODE_SHIFT_LEFT || code == KeyEvent.KEYCODE_SHIFT_RIGHT -> "EN"
                // 没有自定义绑定时，气泡也要预告这次拨动真正上屏的字，而不是主题的角标字段。
                else -> KeycapMark.resolve(null, flickCommitText(up), key.symbolLabel)
                    .trim().takeIf { it.isNotEmpty() }
            }
        }
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            variantDownX = event.x
            variantDownY = event.y
        }
        return super.onTouchEvent(event)
    }
    private fun variants(): List<String> = com.liyu.ime.smart.SymbolVariants.forKey(key.getLabel())
    private fun isEmojiKey(): Boolean = key.click?.let { (it.command == "liquid_keyboard" && (it.option.contains("表情") || it.option.contains("emoji"))) || (it.command == "smart_input" && it.option.startsWith("emoji")) || it.select.contains("emoji") } == true

    private var keyPressed = false
    override fun isPressed(): Boolean = keyPressed

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val symbolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val labelInk = Rect()

    private var cachedIcon: IconicsDrawable? = null
    private var cachedIconName: String? = null

    /**
     * 键帽底面的不透明度（0–255）。悬浮形态把它调低，让面板透出应用；文字、角标与图标
     * 都按原色画，所以半透明只发生在「面」上，可读性不受影响。
     */
    var capAlpha: Int = 255
        set(value) {
            val clamped = value.coerceIn(0, 255)
            if (field == clamped) return
            field = clamped
            invalidate()
        }

    private val cachedLocation = intArrayOf(0, 0)
    private val cachedBounds = Rect()
    private var boundsValid = false

    val bounds: Rect
        get() = cachedBounds.also {
            if (!boundsValid) updateBounds()
        }

    fun updateBounds() {
        val (x, y) = cachedLocation.also { getLocationInWindow(it) }
        cachedBounds.set(x + key.extraWidthLeft, y, x + width - key.extraWidthRight, y + height)
        boundsValid = true
    }

    init {
        setWillNotDraw(false)
        isRepeatable = key.click?.isRepeatable ?: false
        isSlideCursor = key.click?.isSlideCursor ?: false
        isSlideDelete = key.click?.isSlideDelete ?: false
        hasLongPress = key.hasAction(KeyBehavior.LONG_CLICK) || variants().isNotEmpty() || isEmojiKey() ||
            (keyboardView.smartFeaturesEnabled && (isCornerKey || (isGlobeKey && theme.isIosStyle)))
        hasDouble = key.hasAction(KeyBehavior.DOUBLE_CLICK)
        hasLazyDouble = key.hasAction(KeyBehavior.LAZY_DOUBLE_CLICK)
        hasPopup = key.popup.isNotEmpty()

        onPress = {
            if (keyboard.firstPressedKeyIndex == -1) keyboard.firstPressedKeyIndex = id
            setPressedState(true)
            key.getCode(KeyBehavior.CLICK).let { keyboardActionListener.onPress(it) }
            showPopupPreview()
        }

        onRelease = { behavior, isFromLongPress ->
            Timber.d("KeyView release: label=${key.getLabel()}, behavior=$behavior, fromLongPress=$isFromLongPress")
            com.liyu.ime.smart.FastTypeTrace.log(
                "keyview release label=${key.getLabel()} behavior=$behavior long=$isFromLongPress firstIdx=${keyboard.firstPressedKeyIndex}",
            )
            if (isFromLongPress) {
                if (com.liyu.ime.smart.SymbolVariantPopup.release(this)) {
                    setPressedState(false)
                    dismissPopupPreview()
                } else if (hasPopup) {
                    val triggerAction = PopupAction.TriggerAction(id)
                    popup.listener.onPopupAction(triggerAction)
                    triggerAction.outAction?.let { action ->
                        keyboardActionListener.onAction(theme.resolveAction(action))
                        dismissPopupPreview()
                    }
                    setPressedState(false)
                } else if (isRepeatable && (feedbackKeyCode != KeyEvent.KEYCODE_DEL || behavior == KeyBehavior.CLICK)) {
                    if (feedbackKeyCode == KeyEvent.KEYCODE_DEL) captureRepeatDelete()
                    key.getAction(KeyBehavior.CLICK)?.let { processKeyAction(it, KeyBehavior.CLICK) }
                }
            } else {
                when (behavior) {
                    KeyBehavior.CLICK -> {
                        val pressedIdx = keyboard.firstPressedKeyIndex
                        val actionBehavior = if (pressedIdx != -1 && pressedIdx != id) KeyBehavior.COMBO else behavior
                        if (actionBehavior == KeyBehavior.COMBO) {
                            com.liyu.ime.smart.FastTypeTrace.log("keyview combo label=${key.getLabel()} firstIdx=$pressedIdx")
                        }
                        key.getAction(actionBehavior)?.let { processKeyAction(it, actionBehavior) }
                    }

                    KeyBehavior.DOUBLE_CLICK, KeyBehavior.LAZY_DOUBLE_CLICK,
                    KeyBehavior.SWIPE_UP, KeyBehavior.SWIPE_DOWN, KeyBehavior.SWIPE_LEFT, KeyBehavior.SWIPE_RIGHT,
                    ->
                        if (behavior == KeyBehavior.SWIPE_UP || behavior == KeyBehavior.SWIPE_DOWN) {
                            val up = behavior == KeyBehavior.SWIPE_UP
                            if (handleBackspaceFlick(up)) {
                                // 删除键的拨动语义由台账接管，这里不再走角标绑定。
                                setPressedState(false)
                                dismissPopupPreview()
                            } else if (keyboardView.smartFeaturesEnabled && !smartPrefs.allowsFlick(up)) {
                                // 方向关闭时只有 ⌫ 的专属开关会继续拨动，其它键不拨。
                                setPressedState(false)
                                dismissPopupPreview()
                            } else {
                                val name = bindingName()
                                val binding = if (keyboardView.smartFeaturesEnabled) smartPrefs.binding(name, up) else null
                                if (binding != null) keyboardActionListener.onSmartAction(binding)
                                else if (keyboardView.smartFeaturesEnabled) smartFlick(up)
                                else key.getAction(behavior)?.let { processKeyAction(it, behavior) }
                            }
                        } else key.getAction(behavior)?.let { processKeyAction(it, behavior) }

                    else -> {}
                }

                setPressedState(false)
                dismissPopupPreview()
            }
            if (keyboard.firstPressedKeyIndex == id) keyboard.firstPressedKeyIndex = -1
        }

        onSwipe = { direction ->
            setPressedState(true)
            showPopupPreview(direction)
        }

        onSlide = { delta, _, _ ->
            if (isSlideCursor) {
                when {
                    delta > 0 -> keyboardActionListener.onAction(theme.resolveAction("Right"))
                    delta < 0 -> keyboardActionListener.onAction(theme.resolveAction("Left"))
                }
            } else if (isSlideDelete) {
                val ic = service.currentInputConnection
                when {
                    delta < 0 -> {
                        val beforeText = ic.getTextBeforeCursor(1, 0) ?: ""
                        if (beforeText.isNotEmpty() && deletedTextBuffer.size < DELETE_UNDO_MAX_CHARS) {
                            deletedTextBuffer.addFirst(beforeText.toString())
                            ic.deleteSurroundingText(1, 0)
                        }
                    }

                    // 回填与长按连删共用一套实现，避免两条路径各记一份账。
                    delta > 0 -> restoreDeletedText(delta)
                }
            }
        }

        // 长按连删期间：向左滑按距离加速，右滑按步回填本次删掉的字。
        deleteAcceleration = {
            if (!keyboardView.smartFeaturesEnabled || !smartPrefs.backspaceGesture || !smartPrefs.backspaceSwipeAccel) {
                0
            } else {
                smartPrefs.backspaceSwipeSpeed
            }
        }
        onDeleteUndo = { steps -> restoreDeletedText(steps) }

        onLongClick = {
            if (holdReturnLineBreak) {
                // 按住回车＝换行；点按仍走编辑器动作，不抢「发送/搜索」。
                dismissPopupPreview()
                setPressedState(false)
                keyboardActionListener.onSmartAction(com.liyu.ime.smart.CommonSmartActions.LINE_BREAK)
            } else if (keyboardView.smartFeaturesEnabled && isCornerKey) {
                dismissPopupPreview()
                setPressedState(false)
                com.liyu.ime.smart.CornerKeyMenu.show(this) { action ->
                    smartPrefs.cornerAction = action
                    invalidate()
                }
            } else if (keyboardView.smartFeaturesEnabled && isGlobeKey && theme.isIosStyle &&
                key.click?.select.isNullOrEmpty()
            ) {
                dismissPopupPreview()
                setPressedState(false)
                keyboardActionListener.onSmartAction("ime_picker")
            } else {
                val variants = if (keyboardView.smartFeaturesEnabled) variants() else emptyList()
                if (variants.isNotEmpty()) {
                    dismissPopupPreview()
                    com.liyu.ime.smart.SymbolVariantPopup.show(
                        this, variants,
                        onCommit = { keyboardActionListener.onSmartAction("text:$it") },
                        initialX = variantDownX, initialY = variantDownY,
                    )
                    setPressedState(false)
                } else if (keyboardView.smartFeaturesEnabled && (isEmojiKey() || key.getLabel().contains("表情") || key.getLabel() in listOf("☺", "😊", "😀", "☻"))) {
                    com.liyu.ime.smart.SymbolVariantPopup.show(this,
                        com.liyu.ime.smart.ReferenceEmojiCatalog.emoticons,
                        onCommit={keyboardActionListener.onSmartAction("text:$it")},
                        initialX=variantDownX, initialY=variantDownY,
                        onExpand={keyboardActionListener.onSmartAction("emoji_expand")})
                    setPressedState(false)
                    dismissPopupPreview()
                } else if (key.popup.isNotEmpty()) {
                    dismissPopupPreview()
                    showPopupKeyboard()
                } else if (hasLongPress) {
                    key.getAction(KeyBehavior.LONG_CLICK)?.let {
                        processKeyAction(it, KeyBehavior.LONG_CLICK)
                        setPressedState(false)
                        dismissPopupPreview()
                    }
                }
            }
        }

        onMove = { x, y, isLongPress ->
            if (isLongPress && !com.liyu.ime.smart.SymbolVariantPopup.move(this, x, y) && hasPopup) {
                popup.listener.onPopupAction(PopupAction.ChangeFocusAction(id, x, y))
            }
        }

        onCancel = {
            com.liyu.ime.smart.SymbolVariantPopup.cancel(this)
            deletedTextBuffer.clear()
            resetDeleteCapture()
            setPressedState(false)
            dismissPopupPreview()
        }
    }

    /**
     * 长按连删的一拍：记账本次要删掉的那个字，真正的删除仍由原来的按键路径完成
     * （保持 `sendKeyEvent(DEL)` 的兼容性，宿主不支持 `deleteSurroundingText` 时也不受影响）。
     *
     * 首次调用读取一次窗口，后续每拍从窗口尾部取一个字，不在节拍里回读宿主。
     */
    private fun captureRepeatDelete() {
        if (!keyboardView.smartFeaturesEnabled || !smartPrefs.backspaceGesture) return
        if (!smartPrefs.backspaceGestureUndo) return
        if (OfflinePrivacyPolicy.sensitiveEditor) return
        // 组合态下退格删的是输入串，不是上屏文本，没有可以 commitText 回填的东西。
        if (service.isRimeComposing) return
        if (deletedTextBuffer.size >= DELETE_UNDO_MAX_CHARS) return
        val window = deleteWindow ?: run {
            val read = runCatching {
                service.currentInputConnection?.getTextBeforeCursor(DELETE_WINDOW_CHARS, 0)?.toString()
            }.getOrNull()
            if (read.isNullOrEmpty()) return
            deleteWindow = read
            deleteWindowRemoved = 0
            read
        }
        val index = window.length - deleteWindowRemoved
        if (index <= 0) return
        val start = window.offsetByCodePoints(index, -1)
        deletedTextBuffer.addFirst(window.substring(start, index))
        deleteWindowRemoved++
    }

    /**
     * 回填本手势删掉的内容。只认手势内的删除栈，栈空即止；敏感输入不补。
     *
     * 回填走 `commitText`（按键事件插不进文本），并且排进编辑器任务队列，保证排在本次手势
     * 已经投递出去的删除之后。补之前回读一次光标前文本：那个字还在，说明宿主没真的删掉，
     * 此时跳过而不是再插一遍，避免重复出字。
     */
    private fun restoreDeletedText(steps: Int) {
        if (steps <= 0 || !keyboardView.smartFeaturesEnabled) return
        if (!smartPrefs.backspaceGesture || !smartPrefs.backspaceGestureUndo) {
            deletedTextBuffer.clear()
            resetDeleteCapture()
            return
        }
        if (OfflinePrivacyPolicy.sensitiveEditor) {
            deletedTextBuffer.clear()
            resetDeleteCapture()
            return
        }
        val pending = ArrayList<String>(steps)
        repeat(steps) {
            val text = deletedTextBuffer.removeFirstOrNull() ?: return@repeat
            pending.add(text)
        }
        if (pending.isEmpty()) return
        val connection = service.currentInputConnection ?: return
        service.postEditorJob {
            val live = service.currentInputConnection ?: return@postEditorJob
            if (live !== connection) return@postEditorJob
            for (text in pending) {
                if (service.currentInputConnection !== connection) break
                val before = runCatching { live.getTextBeforeCursor(text.length, 0)?.toString() }.getOrNull()
                if (before != null && before.endsWith(text)) continue
                service.commitText(text)
            }
        }
    }

    private fun resetDeleteCapture() {
        deleteWindow = null
        deleteWindowRemoved = 0
    }

    /**
     * 删除键的拨动：沿当前拨动方向（默认下拨）清空本输入法本次连续上屏的文本，反方向原样恢复。
     *
     * 返回 true 表示这次拨动已经被接管，不要再落到角标绑定或 `smartFlick`。
     */
    private fun handleBackspaceFlick(up: Boolean): Boolean {
        if (!keyboardView.smartFeaturesEnabled || !smartPrefs.backspaceGesture) return false
        if (!smartPrefs.backspaceFlickClear) return false
        if (feedbackKeyCode != KeyEvent.KEYCODE_DEL) return false
        val name = bindingName()
        val mode = com.liyu.ime.smart.DeleteGestureState.modeFor(
            smartPrefs.flickDirection,
            smartPrefs.binding(name, up = false),
            smartPrefs.binding(name, up = true),
            backspaceOnly = smartPrefs.flickBackspaceOnly,
        )
        return when (com.liyu.ime.smart.DeleteGestureState.swipeAction(up, mode)) {
            com.liyu.ime.smart.DeleteGestureState.SwipeAction.CLEAR -> {
                resetDeleteCapture()
                keyboardActionListener.onSmartAction(com.liyu.ime.smart.CommitSegmentRecord.CLEAR_ACTION)
                true
            }

            com.liyu.ime.smart.DeleteGestureState.SwipeAction.RESTORE -> {
                keyboardActionListener.onSmartAction(com.liyu.ime.smart.CommitSegmentRecord.RESTORE_ACTION)
                true
            }

            null -> false
        }
    }

    fun setPressedState(pressed: Boolean) {
        if (keyPressed != pressed) {
            keyPressed = pressed
            if (pressed) {
                key.onPressed()
            } else {
                key.onReleased()
            }
            invalidate()
            if (theme.isIosStyle && key.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
                if (pressed) showPopupPreview() else dismissPopupPreview()
            }
        }
    }

    internal fun smartTap(
        alternateKeyCode: Int? = null,
        substitute: Boolean = false,
        edgeCost: Int = 0,
    ) {
        key.getAction(KeyBehavior.CLICK)?.let {
            processKeyAction(it, KeyBehavior.CLICK, alternateKeyCode, substitute, edgeCost)
        }
    }

    internal fun smartFlick(up: Boolean) {
        // 滑行与拨动可同时开启：竖直快拨不再因为滑行开着而失效。
        if (!smartPrefs.allowsFlick(up)) return
        val behavior = if (up) KeyBehavior.SWIPE_UP else KeyBehavior.SWIPE_DOWN
        val symbol = key.symbolLabel.trim()
        val mapped = key.keyActions[behavior] ?: if (up) key.keyActions[KeyBehavior.SWIPE_DOWN] else null
        when {
            mapped != null && mapped.commit.isNotEmpty() -> keyboardActionListener.onSmartAction("text:${mapped.commit}")
            mapped != null -> processKeyAction(mapped, behavior)
            symbol.isNotEmpty() && key.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> keyboardActionListener.onSmartAction("text:$symbol")
        }
    }

    /**
     * 这次拨动真正会提交的文字，键面角标与拨动气泡据此取值（见 [KeycapMark]）。
     *
     * 与 [smartFlick] 同一条解析：先取该方向的映射，上拨没有映射时沿用下拨；只有带文本
     * `commit` 的动作才算有字可提交。切中英、剪切、粘贴这类动作返回 null，角标继续用主题符号。
     */
    private fun flickCommitText(up: Boolean): String? = KeycapMark.flickCommitText(
        direction = if (up) FlickDirection.UP else FlickDirection.DOWN,
        upAction = key.keyActions[KeyBehavior.SWIPE_UP]?.commit,
        downAction = key.keyActions[KeyBehavior.SWIPE_DOWN]?.commit,
    )

    private fun processKeyAction(
        action: KeyAction,
        behavior: KeyBehavior,
        alternateKeyCode: Int? = null,
        substitute: Boolean = false,
        edgeCost: Int = 0,
    ) {
        Timber.d("processKeyAction: label=${key.getLabel()}, code=${action.code}, type=$behavior")
        com.liyu.ime.smart.FastTypeTrace.log("action label=${key.getLabel()} code=${action.code} behavior=$behavior")

        // 参考主题的地球键只做语言切换（点按中/英，长按选输入法）。它曾经被改写成
        // 「切换九宫格与全键盘」，于是数字页/字母页上一点地球就把用户的布局偏好写成 t9
        // 并挂上九宫格——数字页只是临时数字输入，不该改变输入方式。布局切换有独立入口
        // （横屏形态条与设置页），这里不再代劳。

        if (keyboard.flickSymbolsLocked && (behavior == KeyBehavior.CLICK || behavior == KeyBehavior.COMBO)) {
            if (key.click?.select == "number") {
                keyboard.flickSymbolsLocked = false
                keyboardView.invalidateAllKeys()
                return
            }
            if (key.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
                val up = smartPrefs.flickDirection == com.liyu.ime.smart.FlickDirection.UP
                val behavior = if (up) KeyBehavior.SWIPE_UP else KeyBehavior.SWIPE_DOWN
                val mapped = key.keyActions[behavior] ?: if (up) key.keyActions[KeyBehavior.SWIPE_DOWN] else null
                val defaultSymbol = mapped?.commit?.takeIf { it.isNotEmpty() }
                    ?: key.symbolLabel.trim().takeIf { it.isNotEmpty() }
                val symbol = com.liyu.ime.smart.FlickSymbolBinding.lockedText(
                    smartPrefs.binding(bindingName(), up), defaultSymbol)
                if (symbol != null) {
                    if (symbol.isNotEmpty()) keyboardActionListener.onSmartAction("locked_symbol:$symbol")
                    return
                }
            }
        }
        if (keyboard.flickSymbolsLocked && (action.isModifierKey || action.toggle == "ascii_mode")) {
            keyboard.flickSymbolsLocked = false
            keyboardView.invalidateAllKeys()
        }

        if (action.isModifierKey) {
            keyboard.clickModifierKey(
                action.isShiftLock xor (behavior == KeyBehavior.LONG_CLICK),
                action.modifierKeyOnMask,
            )
            keyboardView.invalidateAllKeys()
            return
        }

        if (keyboardView.smartFeaturesEnabled && isCornerKey && action.code == KeyEvent.KEYCODE_VOICE_ASSIST) {
            val corner = smartPrefs.cornerAction
            if (corner != "voice") {
                keyboardActionListener.onSmartAction(corner)
                return
            }
        }

        if (alternateKeyCode != null && action.code == key.getCode(KeyBehavior.CLICK) &&
            action.code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z && !keyboard.flickSymbolsLocked
        ) {
            keyboardActionListener.onEdgeTap(action, alternateKeyCode, substitute, edgeCost)
        } else {
            keyboardActionListener.onAction(action)
        }

        val hookArrow = if (keyboardView.hookShiftArrow) {
            when (action.code) {
                in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END -> true
                else -> false
            }
        } else {
            false
        }

        if (!hookArrow) {
            if (keyboard.refreshModifier()) {
                keyboardView.invalidateAllKeys()
            }
        }
    }

    private fun showPopupKeyboard() {
        val popupKeys = key.popup
        if (popupKeys.isEmpty()) return

        popup.listener.onPopupAction(
            PopupAction.ShowKeyboardAction(id, popupKeys, bounds),
        )
    }

    private fun showPopupPreview(behavior: KeyBehavior = KeyBehavior.CLICK) {
        val letter = theme.isIosStyle && key.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z
        if (!letter && !keyboardView.popupOnKeyPress) return
        key.getPreviewText(behavior).takeIf { it.isNotEmpty() }?.let { previewText ->
            val context = if (previewText.isIconFont) {
                previewText
            } else {
                String(Character.toChars(previewText.codePointAt(0)))
            }
            val label = if (letter && smartPrefs.uppercaseLabels) context.uppercase() else context
            val anchor = if (letter) {
                updateBounds()
                Rect(bounds.left + paddingLeft - key.extraWidthLeft, bounds.top + paddingTop,
                    bounds.right - paddingRight + key.extraWidthRight, bounds.bottom - paddingBottom)
            } else bounds
            popup.listener.onPopupAction(PopupAction.PreviewAction(id, label, anchor, letter))
        }
    }

    private fun dismissPopupPreview() {
        popup.listener.onPopupAction(
            PopupAction.DismissAction(id),
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalWidth = key.width + key.extraWidthLeft + key.extraWidthRight
        val desiredWidth = totalWidth + paddingLeft + paddingRight
        val desiredHeight = key.height + paddingTop + paddingBottom

        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        boundsValid = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        drawBackground(canvas)

        val reference = theme.isIosStyle
        // Paint from the cached status: drawing a key must not wait for native input work.
        val languageKey = reference && (key.code == KeyEvent.KEYCODE_SPACE || key.click?.toggle == "ascii_mode")
        // One session lookup per drawn key, not two: the query is a synchronised list
        // snapshot and this runs for every visible key on every frame.
        val rimeSession = com.liyu.daemon.RimeDaemon.getFirstSessionOrNull()
        val asciiMode = keyboard.displayedAsciiMode
            ?: (rimeSession?.run { statusCached.isAsciiMode } == true)
        val label = when {
            flickPreviewLabel != null -> flickPreviewLabel!!
            keyboard.flickSymbolsLocked && key.click?.select == "number" -> "ABC"
            languageKey && key.code == KeyEvent.KEYCODE_SPACE -> ""
            // The space bar draws its own trailing badge (§简/繁 in Chinese, §EN in English),
            // so it must not also render a centred label.
            languageKey -> if (key.code == KeyEvent.KEYCODE_SPACE) "" else if (asciiMode) "EN" else "中"
            else -> key.getLabel().let {
                if (it == "enter_labels") keyboardView.labelEnter
                else if (it.length == 1 && it[0].isLetter() && smartPrefs.uppercaseLabels) it.uppercase()
                else it
            }
        }
        val flypyHint = if (!asciiMode && !keyboard.flickSymbolsLocked && !OfflinePrivacyPolicy.sensitiveEditor &&
            flickPreviewLabel == null && flypyPrefs.showFinals &&
            key.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z &&
            rimeSession?.run { schemaCached.schemaId } == com.liyu.ime.smart.FlypyLayout.SCHEMA_ID
        ) com.liyu.ime.smart.FlypyLayout.hintFor(bindingName().first()) else ""

        val cornerAction = if (keyboardView.smartFeaturesEnabled && isCornerKey) smartPrefs.cornerAction else "voice"

        // Assignment only when the text actually changes: setContentDescription notifies the
        // accessibility tree, and doing that for every key on every frame kept the UI thread
        // busy with work unrelated to drawing.
        val description = when (key.getCode(KeyBehavior.CLICK)) {
            KeyEvent.KEYCODE_SPACE -> "空格"
            KeyEvent.KEYCODE_DEL -> "退格"
            KeyEvent.KEYCODE_LANGUAGE_SWITCH -> if (isReferenceGlobe) "切换中英文，长按切换输入法" else "切换输入法"
            KeyEvent.KEYCODE_VOICE_ASSIST -> "右下角功能：" + (com.liyu.ime.smart.SmartInputPrefs.LABELS[cornerAction] ?: "语音")
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> "Shift"
            else -> if (isEmojiKey()) "表情" else if (flypyHint.isNotEmpty()) "$label，声韵母 $flypyHint" else label
        }
        if (contentDescription != description) contentDescription = description
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES

        val labelTop =
            if (isCornerKey && cornerAction != "voice") {
                val cx = (width - paddingLeft - paddingRight) / 2f + paddingLeft
                val cy = (height - paddingTop - paddingBottom) / 2f + paddingTop
                cornerIconPainter.drawIcon(canvas, cornerAction, cx, cy, dp(10f), key.getTextColor())
                Float.POSITIVE_INFINITY
            } else if (flypyHint.isNotEmpty()) {
                com.liyu.ime.smart.FlypyKeyHint.draw(canvas,
                    RectF(paddingLeft.toFloat(), paddingTop.toFloat(), (width - paddingRight).toFloat(), (height - paddingBottom).toFloat()),
                    label, flypyHint, flypyPrefs.hintStyle, key.getTextColor(), key.getSymbolColor(), theme.fonts.key,
                    resources.displayMetrics.scaledDensity)
                paddingTop + dp(12f)
            } else if (label.isNotEmpty()) drawLabel(canvas, label) else Float.POSITIVE_INFINITY

        if (reference && key.code == KeyEvent.KEYCODE_SPACE) {
            textPaint.apply {
                color = key.getSymbolColor()
                textSize = dp(13f)
                typeface = theme.fonts.key
                textAlign = Paint.Align.RIGHT
                clearShadowLayer()
            }
            // English shows "EN"; Chinese shows the active script, 「简」 or 「繁」.
            canvas.drawText(com.liyu.ime.smart.SpaceKeyLabel.of(asciiMode),
                width - paddingRight - dp(12f), height - paddingBottom - dp(8f) - textPaint.descent(), textPaint)
            textPaint.textAlign = Paint.Align.CENTER
        }

        val direction = smartPrefs.flickDirection
        // 滑行与拨动可以同时开启，角标不再因为滑行开着而消失；方向关闭时只有 ⌫ 还留角标。
        // 判据统一在 KeyBadgePolicy：设置页预览调用同一处，两边不会再各写一套条件。
        val backspaceKey = feedbackKeyCode == KeyEvent.KEYCODE_DEL
        val showFlick = KeyBadgePolicy.flickEnabled(
            direction = direction,
            backspaceOnly = smartPrefs.flickBackspaceOnly,
            backspaceKey = backspaceKey,
        )
        val binding = if (keyboardView.smartFeaturesEnabled && showFlick) {
            smartPrefs.binding(bindingName(), direction == FlickDirection.UP)
        } else null
        // Same guard as contentDescription: this compatibility setter notifies the
        // accessibility tree on every call.
        val stateHint = KeyBindingLabels.actionHint(binding, direction == FlickDirection.UP)
        if (ViewCompat.getStateDescription(this) != stateHint) {
            ViewCompat.setStateDescription(this, stateHint)
        }
        // 角标与提交同源（KeycapMark）：没有自定义绑定时画这次拨动**真正会提交的文字**，
        // 只有那条拨动本来就不提交字符（Shift 拨 Mode_switch 切中英）时才回退主题的
        // label_symbol。旧实现直接取 label_symbol，于是主题把 label_symbol 写成半角、
        // 拨动 commit 写成全角时，键面画 `/`、按下去上屏 `、`——显示与设置不一致。
        var defaultSymbol = KeycapMark.resolve(
            binding = binding,
            committedText = if (showFlick) flickCommitText(direction == FlickDirection.UP) else null,
            themeMark = key.symbolLabel,
        )
        // The theme pins "EN" to the shift cap. Case it by state instead:
        // lowercase while typing Chinese unshifted, uppercase once shifted
        // (or already in English mode), matching Apple's shift key.
        if (theme.isIosStyle && defaultSymbol == "EN" &&
            key.getCode(KeyBehavior.CLICK) in intArrayOf(KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT)
        ) {
            defaultSymbol = if (key.isOn || asciiMode) "EN" else "en"
        }
        if (KeyBadgePolicy.showsCornerBadge(
                smartFeaturesEnabled = keyboardView.smartFeaturesEnabled,
                direction = direction,
                backspaceOnly = smartPrefs.flickBackspaceOnly,
                backspaceKey = backspaceKey,
                hideKeySymbol = keyboardView.hideKeySymbol,
                hasBinding = binding != null,
                mark = defaultSymbol,
                markIsIcon = defaultSymbol.isIconFont,
            )
        ) {
            val area = RectF(
                paddingLeft + dp(3f), paddingTop + dp(1.5f),
                width - paddingRight - dp(3f),
                minOf(
                    labelTop - dp(2f),
                    paddingTop + (height - paddingTop - paddingBottom) *
                        when {
                            !keyboard.landscapeMetrics -> .27f
                            // 悬浮键面更窄：角标跟着主字收一档，墨迹约 9 px。
                            LandscapeShapeState.current() == LandscapeShape.FLOATING ->
                                LANDSCAPE_FLOATING_BADGE_BAND
                            // 横屏键帽 96 px：角标带宽取 1/9 帽高那一档（墨迹 ≈11 px）。
                            else -> LANDSCAPE_BADGE_BAND
                        },
                ),
            )
            keyboardView.bindingHint.draw(canvas, binding, defaultSymbol, area,
                sp(key.symbolTextSize.takeIf { it > 0f } ?: keyboardView.symbolTextSize),
                cornerSymbolColor(), theme.fonts.symbol, centered = binding == null && !isShiftKey)
        } else if ((!keyboardView.smartFeaturesEnabled || showFlick) && defaultSymbol.isNotEmpty()) {
            drawSymbol(canvas, defaultSymbol)
        }

        val hint = key.hint
        if (hint.isNotEmpty() && flypyHint.isEmpty()) {
            drawSymbol(canvas, hint, isTop = false)
        }
    }

    /**
     * The corner mark is a reference, not a label: 55% of [Key.getSymbolColor] lets the key
     * face show through, which lands at ~2.4:1 against a white key and ~2.2:1 against the
     * grey key of the dark scheme. The letter itself stays at ~18:1 / ~5.5:1, so the mark
     * remains readable while clearly sitting behind the letter.
     */
    private fun cornerSymbolColor(): Int =
        ColorUtils.setAlphaComponent(key.getSymbolColor(), CORNER_SYMBOL_ALPHA)

    private fun drawBackground(canvas: Canvas) {
        // Both one-shot Shift and Caps Lock keep the iOS-style function-key background.
        val bg =
            key.getBackgroundDrawable(
                ignoreOnState = theme.isIosStyle && (isShiftKey || key.isOn && key.click?.isModifierKey == true),
            ) ?: return

        if (bg is GradientDrawable) {
            val radius = if (keyboard.usesReferenceLetterGeometry && key.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z)
                com.liyu.ime.smart.ReferenceQwertyGeometry.RADIUS else key.roundCorner
            radius.takeIf { it > 0f }?.let { bg.cornerRadius = dp(it) }
            key.keyBorder.takeIf { it > 0 }?.let { bg.setStroke(dp(it), key.getBorderColor()) }
        }

        bg.setBounds(
            paddingLeft,
            paddingTop,
            width - paddingRight,
            height - paddingBottom,
        )
        // 悬浮形态：只让键帽底面半透明，文字与角标仍在 onDraw 里按原色画。
        val savedAlpha = bg.alpha
        if (capAlpha < 255) bg.alpha = savedAlpha * capAlpha / 255
        bg.draw(canvas)
        if (bg.alpha != savedAlpha) bg.alpha = savedAlpha
    }

    private fun drawLabel(canvas: Canvas, label: String): Float {
        val dimLetter = keyboard.flickSymbolsLocked && flickPreviewLabel == null &&
            key.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z &&
            label.length == 1 && label[0].isLetter()
        val textColor = if (dimLetter) androidx.core.graphics.ColorUtils.setAlphaComponent(key.getTextColor(), 102)
            else key.getTextColor()
        val reference = theme.isIosStyle && !label.isIconFont
        if (reference && isEmojiKey()) {
            val contentWidth = (width - paddingLeft - paddingRight).toFloat()
            val contentHeight = (height - paddingTop - paddingBottom).toFloat()
            val size = minOf(sp(21f) * (referenceDisplayPrefs.keyTextSize / 24f),
                contentWidth * .6f, contentHeight * .66f)
            val cy = paddingTop + contentHeight / 2
            com.liyu.ime.smart.ReferenceEmojiIcon.draw(canvas,
                paddingLeft + contentWidth / 2, cy, size, textColor)
            return cy - size / 2
        }
        if (reference && key.getCode(KeyBehavior.CLICK) == KeyEvent.KEYCODE_ENTER && label in setOf("↵", "⏎", "⤶")) {
            val contentWidth = (width - paddingLeft - paddingRight).toFloat()
            val contentHeight = (height - paddingTop - paddingBottom).toFloat()
            com.liyu.ime.smart.ReferenceReturnIcon.draw(
                canvas, paddingLeft + contentWidth / 2f, paddingTop + contentHeight / 2f,
                minOf(dp(29f), contentWidth * .7f, contentHeight * .76f), textColor,
            )
            return paddingTop + contentHeight * .12f
        }
        // 横屏：主题的横屏族已经写了 per-key 字号（20 sp），这里**不能再拿参考图的
        // 23 sp 覆盖**——旧实现在 iOS 风格主题下无条件用 23 sp，主题值一个都不生效。
        val landscape = keyboard.landscapeMetrics
        val display = if (reference && !landscape) referenceDisplayPrefs else null
        val letterSize = if (!landscape && keyboard.usesReferenceLetterGeometry &&
            key.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z
        ) {
            23f
        } else {
            null
        }
        val textSize = sp(letterSize ?: key.keyTextSize.takeIf { it > 0 } ?: if (label.length > 1 && !label.isIconFont) keyboardView.keyLongTextSize else keyboardView.keyTextSize) *
            ((display?.keyTextSize ?: 24) / 24f) *
            // 横屏形态字号系数：悬浮面板按 16/20 收一档，其余形态 1（= 主题原值）；
            // 九宫格另有自己的键面系数。两者都不改竖屏。
            (if (landscape) com.liyu.ime.keyboard.LandscapeShapeState.keyTextScale else 1f) *
            com.liyu.ime.keyboard.LandscapeShapeState.t9TextScale

        if (label.isIconFont) {
            drawIcon(canvas, label, textSize.toInt(), textColor, key.keyTextOffsetX, key.keyTextOffsetY)
            return (height - paddingTop - paddingBottom) / 2f + paddingTop + sp(key.keyTextOffsetY) - textSize / 2f
        } else {
            textPaint.apply {
                color = textColor
                this.textSize = textSize
                textAlign = Paint.Align.CENTER
                typeface = if (display != null) android.graphics.Typeface.create(theme.fonts.key, if (display.keyBold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL) else theme.fonts.key
                clearShadowLayer()
            }

            if (reference) {
                // Landscape rows are shorter, and system font scaling can exceed a key's face.
                // Fit the label to the actual drawn key, not the screen or its expanded hit area.
                val availableWidth = (width - paddingLeft - paddingRight - dp(4f)).coerceAtLeast(1f)
                val availableHeight =
                    ((height - paddingTop - paddingBottom) *
                        when {
                            !keyboard.landscapeMetrics -> .76f
                            // 悬浮键面窄、字大：单独再收一档（墨迹 43 → 约 36 px）。
                            LandscapeShapeState.current() == LandscapeShape.FLOATING ->
                                LANDSCAPE_FLOATING_LETTER_FIT
                            // 横屏键帽内高只有 96 px：0.76 会把 24/26/40 sp 一起锁在 ≈45 px 墨迹，
                            // 0.80 才让主题字号真正生效（24 sp ≈47 px）。
                            else -> LANDSCAPE_LETTER_FIT
                        }).coerceAtLeast(1f)
                val metrics = textPaint.fontMetrics
                val fit = minOf(1f, availableWidth / textPaint.measureText(label).coerceAtLeast(1f),
                    availableHeight / (metrics.descent - metrics.ascent).coerceAtLeast(1f))
                textPaint.textSize *= fit
            }

            val centerX = (width - paddingLeft - paddingRight) / 2f + paddingLeft
            val centerY = (height - paddingTop - paddingBottom) / 2f + paddingTop
            val fontMetrics = textPaint.fontMetrics
            val adjustmentY = -(fontMetrics.ascent + fontMetrics.descent) / 2f

            val offsetX = sp(key.keyTextOffsetX)
            val offsetY = sp(key.keyTextOffsetY)
            val x = if (reference) (centerX + offsetX).coerceIn(
                paddingLeft + textPaint.measureText(label) / 2f,
                width - paddingRight - textPaint.measureText(label) / 2f,
            ) else centerX + offsetX
            val baseline = if (reference) (centerY + adjustmentY + offsetY).coerceIn(
                paddingTop - fontMetrics.ascent,
                height - paddingBottom - fontMetrics.descent,
            ) else centerY + adjustmentY + offsetY
            // The shift arrow reads thin at key size: widen it a touch and
            // double-stroke for a slightly bolder cut, iOS-style.
            val widenShift = reference && label in setOf("⇧", "⇪")
            if (widenShift && (if (isShiftKey) keyboard.isShifted else key.isOn)) {
                // Engaged shift: filled arrow in the active-state text color,
                // matching Apple/Gboard; the outline glyph stays for idle state.
                val faceHeight = (height - paddingTop - paddingBottom).toFloat()
                val faceWidth = (width - paddingLeft - paddingRight).toFloat()
                com.liyu.ime.smart.ReferenceShiftIcon.drawFilled(
                    canvas, x, baseline - textPaint.textSize * 0.34f,
                    minOf(dp(21f), faceHeight * .48f, faceWidth * .62f), textColor,
                )
                textPaint.getTextBounds(label, 0, label.length, labelInk)
                return baseline + labelInk.top
            }
            if (widenShift) {
                textPaint.isFakeBoldText = true
                val glyphCheckpoint = canvas.save()
                canvas.translate(x, baseline)
                canvas.scale(1.15f, 1f)
                canvas.translate(-x, -baseline)
                canvas.drawText(label, x, baseline, textPaint)
                canvas.translate(dp(0.75f), 0f)
                canvas.drawText(label, x, baseline, textPaint)
                canvas.restoreToCount(glyphCheckpoint)
                textPaint.isFakeBoldText = false
            } else {
                canvas.drawText(label, x, baseline, textPaint)
            }
            textPaint.getTextBounds(label, 0, label.length, labelInk)
            return baseline + labelInk.top
        }
    }

    private fun drawIcon(
        canvas: Canvas,
        iconName: String,
        size: Int,
        color: Int,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        isTop: Boolean? = null,
    ) {
        val halfSize = size / 2

        val cmdName = iconName.toIconName()
        val icon = if (cachedIconName == cmdName) {
            cachedIcon!!
        } else {
            IconicsDrawable(context, cmdName).apply {
                sizeDp = size
            }.also {
                cachedIcon = it
                cachedIconName = cmdName
            }
        }

        icon.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)

        val centerX = (width - paddingLeft - paddingRight) / 2f + paddingLeft + sp(offsetX)

        val centerY = when (isTop) {
            true -> paddingTop + halfSize + sp(offsetY)
            false -> height - paddingBottom - size + sp(offsetY)
            null -> (height - paddingTop - paddingBottom) / 2f + paddingTop + sp(offsetY)
        }

        icon.setBounds(
            (centerX - halfSize).toInt(),
            (centerY - halfSize).toInt(),
            (centerX + halfSize).toInt(),
            (centerY + halfSize).toInt(),
        )
        icon.draw(canvas)
    }

    private fun drawSymbol(canvas: Canvas, text: String, isTop: Boolean = true) {
        if(isTop && keyboardView.smartFeaturesEnabled && glidePrefs.enabled) return
        // 角标位与提示位共用同一条开关判据：实机与设置预览都走 KeyBadgePolicy。
        if (isTop && !KeyBadgePolicy.showsKeyHint(keyboardView.hideKeySymbol, text)) return
        if (!isTop && !KeyBadgePolicy.showsKeyHint(keyboardView.hideKeyHint, text)) return

        val lockedSymbol = keyboard.flickSymbolsLocked &&
            key.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z
        val textColor = if (lockedSymbol) 0xff1c1c1e.toInt()
            else if (isTop) cornerSymbolColor() else key.getSymbolColor()
        val textSize = sp(key.symbolTextSize.takeIf { it > 0f } ?: keyboardView.symbolTextSize) *
            com.liyu.ime.keyboard.LandscapeShapeState.t9TextScale
        val offsetX = if (isTop) key.keySymbolOffsetX else key.keyHintOffsetX
        val offsetY = if (isTop) key.keySymbolOffsetY else key.keyHintOffsetY

        if (text.isIconFont) {
            drawIcon(canvas, text, textSize.toInt(), textColor, offsetX, offsetY, isTop)
        } else {
            symbolPaint.apply {
                color = textColor
                this.textSize = textSize
                typeface = if (lockedSymbol) android.graphics.Typeface.create(theme.fonts.symbol, android.graphics.Typeface.BOLD)
                    else theme.fonts.symbol
            }

            val lines = text.split("\n")
            val fontMetrics = symbolPaint.fontMetrics
            val lineHeight = fontMetrics.descent - fontMetrics.ascent
            val totalHeight = lineHeight * lines.size

            val centerX = (width - paddingLeft - paddingRight) / 2f + paddingLeft + sp(offsetX)
            val startY = if (isTop) {
                paddingTop - fontMetrics.top + sp(offsetY) - (totalHeight - lineHeight) / 2
            } else {
                height - paddingBottom - fontMetrics.bottom + sp(offsetY) - (totalHeight - lineHeight) / 2
            }

            for (i in lines.indices) {
                val lineY = startY + lineHeight * i
                canvas.drawText(lines[i], centerX, lineY, symbolPaint)
            }
        }
    }
}
