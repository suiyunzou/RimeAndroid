package com.liyu.ime.smart

import android.graphics.Color
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.ime.keyboard.Key
import com.liyu.ime.keyboard.KeyBehavior
import com.liyu.ime.keyboard.KeyView
import com.liyu.ime.keyboard.KeyboardActionListener
import com.liyu.ime.keyboard.InputFeedbackManager
import kotlin.math.hypot

/** Owns one complete touch stream, so old key handlers cannot emit a second character. */
internal class SmartKeyboardTouchController(
    private val host: FrameLayout,
    private val service: TrimeInputMethodService,
    private val keys: List<Key>,
    private val listener: KeyboardActionListener,
    private val pinyinTouchLayout: () -> PinyinTouchLayout?,
) {
    private val touchSlop = ViewConfiguration.get(host.context).scaledTouchSlop.toFloat()
    private val density = host.resources.displayMetrics.density
    private val prefs = SmartInputPrefs(host.context)
    private val isFullLetterLayout by lazy {
        keys.mapNotNull { it.click?.code }.filter { it in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z }.toSet().size == 26
    }
    private val flick = KeyFlickGesture(density)
    private val glidePrefs = GlidePrefs(host.context)
    private val glide = GlideGestureSession(density)
    private val trail by lazy { GlideTrailView(host.context).also { host.addView(it, FrameLayout.LayoutParams(-1, -1)) } }
    private var glideAllowed = false
    private var glideGeneration = 0
    private var glideJob: Job? = null
    private class ComposingTouch(val editor: Any?, val scrubber: PinyinComposingScrubber, @Volatile var cancelled: Boolean = false) {
        var correction: CorrectionPresentation.Hint? = null
    }
    @Volatile private var composingTouch: ComposingTouch? = null
    private val spatial = SpatialCursorScrubber(density, { service.currentInputConnection }) { direction ->
        CursorDirectionFeedback.perform(host, direction)
    }
    private val wheel by lazy { RadialMenuView(host.context).also { host.addView(it, FrameLayout.LayoutParams(-1, -1)) } }
    private val preview by lazy { ReferenceGestureOverlay(host.context, keys).also { host.addView(it, FrameLayout.LayoutParams(-1, -1)) } }
    private var index = -1
    private var active = false
    private var cancelled = false
    private var mode = Mode.KEY
    private var startX = 0f
    private var startY = 0f
    private var downEventTime = 0L
    private var tapEligible = false
    private var edgeTapEligible = false
    private var lastX = 0f
    private var lastY = 0f
    private var originX = 0f
    private var originY = 0f
    private var composingAtDown = false
    private var cursorNavigated = false
    private var cursorHasPage = false
    private var cursorOriginX = 0f
    private var cursorOriginY = 0f
    private var touchId = 0
    internal var traceSeq = 0
    private var editorAtDown: Any? = null
    private var inCalibrationEditor = false
    private var calibrationPrompt: PinyinTouchCalibration.Prompt? = null
    private enum class Mode { KEY, CURSOR, PINYIN, WHEEL, GLIDE }
    private val heldKey get() = keys.getOrNull(index)
    private val keyView get() = host.getChildAt(index) as? KeyView
    // Resolve the originating key once. A queued engine update must not change
    // the touch stream's identity, and MOVE must not repeatedly resolve labels.
    private var keyCode = 0
    private val longPress = Runnable {
        if (!active || cancelled || mode != Mode.KEY || inCalibrationEditor) return@Runnable
        if (keyCode == KeyEvent.KEYCODE_SPACE) {
            if (!composingAtDown) {
                mode = Mode.WHEEL
                keyView?.setPressedState(false)
                wheel.bringToFront()
                wheel.configureAppearance(prefs.wheelIconVisibility, prefs.wheelFocusStyle, prefs.wheelCursorPlacement, prefs.wheelMotionStyle)
                val footer = keys.filter { it.getCode(KeyBehavior.CLICK) == KeyEvent.KEYCODE_LANGUAGE_SWITCH || it.getCode(KeyBehavior.CLICK) == KeyEvent.KEYCODE_VOICE_ASSIST }.minOfOrNull { it.y }
                wheel.dimmedBottom = footer?.toFloat() ?: host.height.toFloat()
                wheel.traditionalLabel = SpaceKeyLabel.script()
                wheel.begin(originX, originY, prefs.wheelSlots, prefs.wheelStyle, prefs.originGlow, prefs.followFinger,
                    gestureOriginX = startX, gestureOriginY = startY)
            }
        } else if (CursorGesturePrefs(host.context).enabled && flick.advanceTime(SystemClock.uptimeMillis()) == KeyFlickGesture.Action.LONG_PRESS) {
            beginCursor()
        }
    }

    fun dispatch(
        event: MotionEvent,
        downKeyIndex: Int = -1,
        settlingOverlap: Boolean = false,
        edgeEvidence: Boolean = false,
        prompt: PinyinTouchCalibration.Prompt? = null,
    ): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancel()
            listener.clearGlideCandidates()
            index = if (downKeyIndex >= 0) downKeyIndex else keys.indexOfFirst {
                event.x >= it.x - it.extraWidthLeft && event.x < it.x + it.width + it.extraWidthRight &&
                    event.y >= it.y && event.y < it.y + it.height
            }
            keyCode = if (heldKey?.getLabel() == "ɐ") KeyEvent.KEYCODE_SHIFT_LEFT else heldKey?.getCode(KeyBehavior.CLICK) ?: 0
            val code = keyCode
            if (code !in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z && code != KeyEvent.KEYCODE_SPACE && code != KeyEvent.KEYCODE_SHIFT_LEFT && code != KeyEvent.KEYCODE_SHIFT_RIGHT) return false
            active = true
            cancelled = false
            editorAtDown = service.currentInputEditorInfo
            inCalibrationEditor = PinyinTouchCalibration.isCalibrationEditor(host.context, service.currentInputEditorInfo)
            calibrationPrompt = prompt
            mode = Mode.KEY
            startX = event.x; lastX = event.x
            startY = event.y; lastY = event.y
            downEventTime = event.eventTime
            tapEligible = true
            edgeTapEligible = edgeEvidence
            originX = if (prefs.wheelOriginPlacement == "space_center") heldKey!!.x + heldKey!!.width / 2f else startX
            originY = if (prefs.wheelOriginPlacement == "space_center") heldKey!!.y + heldKey!!.height / 2f else startY
            composingAtDown = !inCalibrationEditor && service.isRimeComposing
            glideAllowed = !inCalibrationEditor && glidePrefs.enabled && code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z && !isSensitiveEditor()
            if (glideAllowed) glide.begin(event.x, event.y)
            keyView?.setPressedState(true)
            listener.onPress(code)
            InputFeedbackManager.keyPressVibrate(host, keyCode = code)
            flick.down(event.x, event.y, event.eventTime, !inCalibrationEditor &&
                code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z && CursorGesturePrefs(host.context).enabled)
            host.postDelayed(longPress, if (code == KeyEvent.KEYCODE_SPACE) 350L else
                (flick.longPressDeadlineMs - SystemClock.uptimeMillis()).coerceAtLeast(0L))
            return true
        }
        if (!active) return false
        edgeTapEligible = edgeTapEligible && edgeEvidence
        if (service.currentInputEditorInfo !== editorAtDown) {
            cancelled = true
            composingTouch?.cancelled = true
            clearVisuals()
        }
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancelled = true
            composingTouch?.cancelled = true
            clearVisuals()
        }
        // Handler timers can overtake a queued release or second-thumb DOWN.
        // Compare the original event clock before interpreting that old sample
        // as movement inside a newly opened wheel.
        if (!cancelled && mode == Mode.WHEEL && event.eventTime < downEventTime + 350L &&
            (settlingOverlap || event.actionMasked == MotionEvent.ACTION_UP)) {
            wheel.cancel()
            mode = Mode.KEY
            keyView?.setPressedState(true)
        }
        if (!cancelled && mode == Mode.CURSOR && !cursorNavigated &&
            (event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_UP)) {
            var restore = false
            for (h in 0 until event.historySize) {
                if (flick.restoreBeforeLongPress(event.getHistoricalX(h), event.getHistoricalY(h), event.getHistoricalEventTime(h))) {
                    restore = true
                    break
                }
            }
            if (!restore) restore = flick.restoreBeforeLongPress(event.x, event.y, event.eventTime,
                released = event.actionMasked == MotionEvent.ACTION_UP || settlingOverlap)
            if (restore) {
                mode = Mode.KEY
                preview.close()
                spatial.end()
                keyView?.setPressedState(true)
            }
        }
        // Leaving the original hit region cancels only the letter fallback.
        // Flick, glide, and cursor classifiers still receive the complete path.
        if (!cancelled) {
            for (h in 0 until event.historySize) {
                recordTapPosition(event.getHistoricalX(h), event.getHistoricalY(h), event.getHistoricalEventTime(h))
            }
            recordTapPosition(event.x, event.y, event.eventTime)
        }
        if (!cancelled && mode == Mode.KEY && !glideAllowed && keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
            for (h in 0 until event.historySize) {
                if (flick.move(event.getHistoricalX(h), event.getHistoricalY(h), event.getHistoricalEventTime(h)) == KeyFlickGesture.Action.LONG_PRESS) {
                    beginCursor()
                    break
                }
            }
            if (!flick.longPressPending) host.removeCallbacks(longPress)
        }
        if (!cancelled) when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                when (mode) {
                    Mode.WHEEL -> wheel.update(event.x, event.y)
                    Mode.CURSOR -> if (event.eventTime >= flick.longPressDeadlineMs) {
                        moveCursor(event.x, event.y)
                    } else {
                        // A queued pre-hold sample can refine the origin, but cannot move the caret.
                        cursorOriginX = event.x
                        cursorOriginY = event.y
                    }
                    Mode.PINYIN -> movePinyin(dx, dy)
                    Mode.GLIDE -> { glide.move(event.x, event.y); trail.move(event.x, event.y) }
                    Mode.KEY -> {
                        if (hypot(event.x - startX, event.y - startY) > 8f * density) host.removeCallbacks(longPress)
                        if (keyCode == KeyEvent.KEYCODE_SPACE && composingAtDown && PinyinGesturePrefs(host.context).enabled && hypot(event.x - startX, event.y - startY) > 8f * density) {
                            beginPinyin(event.x - startX, event.y - startY)
                        } else if (glideAllowed) {
                            // 滑行与拨动同时开启：竖直快拨先被识别，它就留在按键模式；
                            // 没有快拨的横向轨迹才升级为滑行。
                            val action = flick.move(event.x, event.y, event.eventTime)
                            if (flick.pendingFlick != KeyFlickGesture.Action.NONE) {
                                val up = flick.pendingFlick == KeyFlickGesture.Action.FLICK_UP ||
                                    flick.pendingFlick == KeyFlickGesture.Action.LOCK_FLICK_UP
                                if (prefs.allowsFlick(up)) {
                                    heldKey?.keyPressOffsetY = 2f
                                    keyView?.showFlickPreview(up)
                                }
                            }
                            if (flick.pendingFlick == KeyFlickGesture.Action.NONE &&
                                action != KeyFlickGesture.Action.LONG_PRESS && glide.move(event.x, event.y)
                            ) {
                                mode = Mode.GLIDE
                                keyView?.setPressedState(false)
                                keyView?.showFlickPreview(null)
                                host.removeCallbacks(longPress)
                                trail.begin(startX, startY)
                                trail.move(event.x, event.y)
                            }
                        } else {
                            val action = flick.move(event.x, event.y, event.eventTime)
                            if (action == KeyFlickGesture.Action.LONG_PRESS) {
                                beginCursor()
                                moveCursor(event.x, event.y)
                            }
                            if (flick.pendingFlick != KeyFlickGesture.Action.NONE) {
                                val up = flick.pendingFlick == KeyFlickGesture.Action.FLICK_UP || flick.pendingFlick == KeyFlickGesture.Action.LOCK_FLICK_UP
                                if (prefs.allowsFlick(up)) {
                                    heldKey?.keyPressOffsetY = 2f
                                    keyView?.showFlickPreview(up)
                                }
                            }
                        }
                    }
                }
                lastX = event.x; lastY = event.y
            }
            MotionEvent.ACTION_UP -> when (mode) {
                Mode.WHEEL -> wheel.release(event.x, event.y)?.let { listener.onSmartAction(it) }
                Mode.CURSOR -> moveCursor(event.x, event.y)
                Mode.PINYIN -> movePinyin(event.x - lastX, event.y - lastY)
                Mode.GLIDE -> {
                    val result = glide.finish(event.x, event.y)
                    if (result.kind == GlideGestureSession.Kind.GLIDE) decodeGlide(result.points)
                }
                Mode.KEY -> {
                    // Glide and flick are classified side by side: a vertical flick wins over
                    // the glide trace, a horizontal trace decodes as a glide.
                    val glideResult = if (glideAllowed) glide.finish(event.x, event.y) else null
                    if (glideResult != null) {
                        FastTypeTrace.log { "decide seq=$traceSeq glide=${glideResult.kind} code=$keyCode" }
                    }
                    // UP can carry the first motion sample. Classify it before
                    // retaining a tap, so a queued flick is not mistaken for a letter.
                    val finalMotion = flick.move(event.x, event.y, event.eventTime)
                    val stationary = finalMotion != KeyFlickGesture.Action.LONG_PRESS &&
                        isStationaryTapOnHeldKey(event.x, event.y, event.eventTime)
                    val released = if (stationary) KeyFlickGesture.Action.NONE else flick.up(event.x, event.y, event.eventTime)
                    when {
                        stationary -> {
                            FastTypeTrace.log { "decide seq=$traceSeq branch=stationary code=$keyCode" }
                            dispatchTap(event.x, event.y, event.eventTime)
                        }
                        released == KeyFlickGesture.Action.FLICK_UP -> {
                            FastTypeTrace.log { "decide seq=$traceSeq branch=FLICK_UP code=$keyCode" }
                            dispatchFlick(true)
                        }
                        released == KeyFlickGesture.Action.FLICK_DOWN -> {
                            FastTypeTrace.log { "decide seq=$traceSeq branch=FLICK_DOWN code=$keyCode" }
                            dispatchFlick(false)
                        }
                        released == KeyFlickGesture.Action.LOCK_FLICK_UP -> {
                            FastTypeTrace.log { "decide seq=$traceSeq branch=LOCK_UP code=$keyCode" }
                            dispatchFlick(true, lock = true)
                        }
                        released == KeyFlickGesture.Action.LOCK_FLICK_DOWN -> {
                            FastTypeTrace.log { "decide seq=$traceSeq branch=LOCK_DOWN code=$keyCode" }
                            dispatchFlick(false, lock = true)
                        }
                        glideResult?.kind == GlideGestureSession.Kind.GLIDE -> decodeGlide(glideResult.points)
                        released == KeyFlickGesture.Action.TAP -> {
                            val key = heldKey
                            if (key != null && ReleasedTapRetention.releases(
                                    flickAction = released,
                                    travelX = event.x - startX,
                                    travelY = event.y - startY,
                                    keyWidth = key.width,
                                    keyHeight = key.height,
                                )
                            ) {
                                // A small slip off the key face is still that key's
                                // letter: fouze lost its first `o` to a 29px, 96ms
                                // slide on a 106px-wide key. Only the release path is
                                // relaxed here; the settle gate is untouched (T7).
                                FastTypeTrace.log { "decide seq=$traceSeq branch=TAP_RELEASED code=$keyCode" }
                                dispatchTap(event.x, event.y, event.eventTime)
                            } else {
                                // The classifier called this a tap but the boundary gate
                                // refused it: the finger had left its key face. The letter
                                // is intentionally not produced, and the drop is counted
                                // instead of vanishing from the timeline.
                                FastTypeTrace.log { "decide seq=$traceSeq branch=TAP_DROPPED code=$keyCode" }
                                FluencyMetrics.noteDroppedTap()
                                recordTouchSample(
                                    event.x, event.y, event.eventTime,
                                    settled = false, dropped = true, edgeAlt = null, substituted = false,
                                )
                            }
                        }
                        else -> FastTypeTrace.log { "decide seq=$traceSeq branch=CANCEL code=$keyCode" }
                    }
                }
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP && !cancelled && mode == Mode.KEY &&
            FeedbackTuningPrefs(host.context).configured) InputFeedbackManager.keyReleaseFeedback(host, keyCode)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) cancel(
            finishPinyin = event.actionMasked == MotionEvent.ACTION_UP && !cancelled,
            preserveGlide = event.actionMasked == MotionEvent.ACTION_UP && !cancelled && mode == Mode.GLIDE,
        )
        return true
    }

    /** UP and overlapping DOWN share the same bounded, irreversible tap decision. */
    private fun isStationaryTapOnHeldKey(x: Float, y: Float, eventTime: Long): Boolean {
        recordTapPosition(x, y, eventTime)
        return KeyTapSettle.canSettle(flick.state, flick.pendingFlick, tapEligible)
    }

    private fun recordTapPosition(x: Float, y: Float, eventTime: Long) {
        val key = heldKey ?: run { tapEligible = false; return }
        tapEligible = KeyTapSettle.retainEligibility(
            tapEligible, eventTime - downEventTime, x, y,
            (key.x - key.extraWidthLeft).toFloat(),
            (key.x + key.width + key.extraWidthRight).toFloat(),
            key.y.toFloat(), (key.y + key.height).toFloat(), touchSlop,
        )
    }

    /** Commit an earlier letter/space tap before the next thumb starts, even if it lifts last. */
    fun settleOverlappingTap(x: Float, y: Float, eventTime: Long): Boolean {
        FastTypeTrace.log { "settle_in seq=$traceSeq idx=$index code=$keyCode active=$active cancelled=$cancelled mode=$mode" }
        FluencyMetrics.noteSettleAttempt()
        if (!active || cancelled || mode != Mode.KEY ||
            (keyCode !in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z && keyCode != KeyEvent.KEYCODE_SPACE) ||
            (glideAllowed && !glide.isStationaryTap)) return false
        // A fast two-thumb rollover can move the first finger past the old 8dp
        // stationary limit while still staying on its key. Settling only the
        // perfectly still press made the second thumb's letter land first, which
        // users see as a left-hand letter turning into the right-hand one.
        //
        // The cumulative tap flag is deliberately not used here: it dies for good
        // once the finger leaves the key face, which turns an ordinary two-thumb
        // rollover into a dropped letter. Geometry decides instead — a finger that
        // is back inside its original key is still that key's press.
        if (!KeyTapSettle.canSettle(flick.state, flick.pendingFlick, isInsideHeldKeyFace(x, y))) return false
        dispatchTap(x, y, eventTime, settled = true)
        FluencyMetrics.noteSettleCommitted()
        if (FeedbackTuningPrefs(host.context).configured) InputFeedbackManager.keyReleaseFeedback(host, keyCode)
        // The physical finger stays tracked by the dispatcher, but its eventual UP is inert.
        cancel()
        return true
    }

    /** Original key face plus the gap fill the hit test already grants, in host coordinates. */
    private fun isInsideHeldKeyFace(x: Float, y: Float): Boolean {
        val key = heldKey ?: return false
        return KeyTapSettle.isInsideKey(
            x, y,
            (key.x - key.extraWidthLeft).toFloat(),
            (key.x + key.width + key.extraWidthRight).toFloat(),
            key.y.toFloat(),
            (key.y + key.height).toFloat(),
        )
    }

    private fun dispatchTap(x: Float, y: Float, eventTime: Long, settled: Boolean = false) {
        val view = keyView ?: return
        val calibration = PinyinTouchCalibration
        if (inCalibrationEditor) {
            if (edgeTapEligible && keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z && prefs.layout == "qwerty" &&
                eventTime - downEventTime < KeyFlickGesture.LONG_PRESS_MS && service.isWanxiangTouchInput
            ) {
                pinyinTouchLayout()?.let {
                    calibration.record(host.context, service.currentInputEditorInfo, it, startX, startY, calibrationPrompt)
                }
            }
            return
        }
        if (!edgeTapEligible || keyCode !in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z ||
            prefs.layout != "qwerty" || !isFullLetterLayout || isSensitiveEditor()
        ) {
            FluencyMetrics.noteLetterCommit(traceSeq)
            recordTouchSample(
                x, y, eventTime,
                settled = settled, dropped = false, edgeAlt = null, substituted = false,
            )
            view.smartTap()
            return
        }
        FluencyMetrics.noteLetterCommit(traceSeq)
        val alternate = if (prefs.correction) edgeAlternate(x, y) else null
        // The action listener already checks the active scheme before forwarding a hint.
        val calibrationEnabled = calibration.isEnabled(host.context)
        val layout = if (alternate != null && calibrationEnabled) {
            pinyinTouchLayout()
        } else null
        val scored = alternate?.takeIf {
            layout == null || calibration.allowsAlternate(host.context, layout, keyCode, it, startX, startY)
        }
        // How suspicious this letter is, in hundredths of one repair point.  It
        // rides the same hint channel (KeyView -> onEdgeTap -> dispatchKey ->
        // postPinyinLetter) and the native side only lets it reorder variants that
        // already cost the same, so it can never buy a query or widen the budget.
        // 0 = no evidence: the switch is off, the calibration profile is off, or
        // the finger never crossed the key boundary.
        val edgeCost = if (scored != null && layout != null && prefs.strictRepairTouch) {
            calibration.evidence(host.context, layout, keyCode, scored, startX, startY)
        } else {
            0
        }
        // The hint below still never changes the emitted letter: KeyView -> onEdgeTap ->
        // dispatchKey only forwards it to postPinyinLetter, and the native repair
        // processor records it as evidence while still applying the typed letter.
        // `edgeCost` only lets the engine prefer a same-cost repair of that letter.
        // This decision is kept for observation only (TypingBlackBox sub:true); whether
        // it also replaces the letter is SmartInputPrefs.neighborCommitEnabled, default
        // off, because 3 of the 5 recorded edge samples were the primary key.
        val substitute = PinyinNeighborCommit.commits(
            primary = keyCode,
            alternate = scored,
            dxRatio = offsetRatioX(),
            dyRatio = offsetRatioY(),
            settled = settled,
            pendingFlick = flick.pendingFlick,
            glideAllowed = glideAllowed,
            calibrationEnabled = calibrationEnabled,
            calibrationEditor = inCalibrationEditor,
        )
        if (substitute) FastTypeTrace.log { "decide seq=$traceSeq branch=EDGE_ALT code=$keyCode alt=$scored" }
        recordTouchSample(
            x, y, eventTime,
            settled = settled, dropped = false, edgeAlt = scored, substituted = substitute,
        )
        view.smartTap(scored, substitute, edgeCost)
    }

    /** 触点相对键心的偏移比例：−0.5..+0.5 正好对应键面边界。 */
    private fun offsetRatioX(): Float {
        val key = heldKey ?: return 0f
        if (key.width <= 0) return 0f
        return (startX - (key.x + key.width / 2f)) / key.width.toFloat()
    }

    private fun offsetRatioY(): Float {
        val key = heldKey ?: return 0f
        if (key.height <= 0) return 0f
        return (startY - (key.y + key.height / 2f)) / key.height.toFloat()
    }

    private fun recordTouchSample(
        x: Float,
        y: Float,
        eventTime: Long,
        settled: Boolean,
        dropped: Boolean,
        edgeAlt: Int?,
        substituted: Boolean,
    ) {
        val key = heldKey
        val dxRatio = offsetRatioX()
        val dyRatio = offsetRatioY()
        val codeLabel = when (keyCode) {
            in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> ('a'.code + keyCode - KeyEvent.KEYCODE_A).toChar().toString()
            KeyEvent.KEYCODE_SPACE -> "SPACE"
            KeyEvent.KEYCODE_DEL -> "DEL"
            else -> key?.getLabel()?.takeIf { it.isNotEmpty() } ?: keyCode.toString()
        }
        val altLabel = edgeAlt?.takeIf { it in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z }
            ?.let { ('a'.code + it - KeyEvent.KEYCODE_A).toChar().toString() }
        TypingBlackBox.noteTouchKey(
            seq = traceSeq,
            code = codeLabel,
            dxRatio = dxRatio,
            dyRatio = dyRatio,
            holdMs = (eventTime - downEventTime).coerceAtLeast(0L),
            downTimeMs = downEventTime,
            upTimeMs = eventTime,
            settled = settled,
            dropped = dropped,
            edgeAlt = altLabel,
            substituted = substituted,
        )
    }

    private fun edgeAlternate(x: Float, y: Float): Int? {
        val held = heldKey ?: return null
        val heldBounds = held.hitBounds()
        val inset = minOf(3f * density, held.width * 0.12f)
        if (!heldBounds.nearEdge(startX, startY, inset) || !heldBounds.nearEdge(x, y, inset)) return null
        var alternate: Int? = null
        for (neighbor in keys) {
            if (neighbor === held || !heldBounds.sharesTapEdge(neighbor.hitBounds(), startX, startY, x, y, inset)) continue
            val action = neighbor.getAction(KeyBehavior.CLICK) ?: return null
            if (alternate != null || action.code !in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z || action.code == keyCode ||
                action.modifier != 0 || action.commit.isNotEmpty() || action.text.isNotEmpty()) return null
            alternate = action.code
        }
        return alternate
    }

    private fun Key.hitBounds() = PinyinEdgeTap(
        x - extraWidthLeft,
        y,
        x + width + extraWidthRight,
        y + height,
    )

    private fun dispatchFlick(up: Boolean, lock: Boolean = false) {
        if (inCalibrationEditor) return
        // 滑行与拨动可以同时开启：竖直方向的快拨永远优先，横向轨迹留给滑行。
        if (!prefs.allowsFlick(up)) return
        val name = when (keyCode) {
            KeyEvent.KEYCODE_SPACE -> "space"
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> "shift"
            else -> ('a'.code + keyCode - KeyEvent.KEYCODE_A).toChar().toString()
        }
        val symbolAction = if (lock) "lock_flick_symbol:" else "flick_symbol:"
        val custom = prefs.binding(name, up)
        FastTypeTrace.log { "flick seq=$traceSeq name=$name up=$up lock=$lock custom=${custom != null}" }
        when {
            custom != null -> listener.onSmartAction(resolveFlickBinding(custom, lock))
            name == "shift" -> if (heldKey?.keyActions?.containsKey(KeyBehavior.SWIPE_DOWN) == true) keyView?.smartFlick(up) else listener.onSmartAction("english")
            name.length == 1 && name[0] in "qwertyuiop" -> {
                val emitted = symbolAction + "1234567890"["qwertyuiop".indexOf(name[0])]
                FastTypeTrace.log { "flick_emit seq=$traceSeq $emitted" }
                listener.onSmartAction(emitted)
            }
            else -> {
                val behavior = if (up) KeyBehavior.SWIPE_UP else KeyBehavior.SWIPE_DOWN
                val mapped = heldKey?.keyActions?.get(behavior)
                    ?: if (up) heldKey?.keyActions?.get(KeyBehavior.SWIPE_DOWN) else null
                val symbol = mapped?.commit?.takeIf { it.isNotEmpty() }
                    ?: if (mapped == null) heldKey?.symbolLabel?.trim()?.takeIf { it.isNotEmpty() } else null
                if (symbol != null) listener.onSmartAction(symbolAction + symbol)
                else keyView?.smartFlick(up)
            }
        }
        InputFeedbackManager.keyPressVibrate(host, keyCode = keyCode)
    }

    companion object {
        /** Text bindings still participate in hold-to-lock; commands and empty bindings do not. */
        internal fun resolveFlickBinding(binding: String, lock: Boolean): String =
            if (lock && binding.startsWith("text:") && binding.length > 5)
                "lock_flick_symbol:" + binding.removePrefix("text:") else binding
    }

    private fun decodeGlide(points: List<GlideDecoder.Point>) {
        val editor = editorAtDown ?: return
        val generation = glideGeneration
        val keyCenters = keys.mapNotNull { key ->
            val code = key.getCode(KeyBehavior.CLICK)
            if (code !in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) null
            else GlideDecoder.KeyCenter(('a'.code + code - KeyEvent.KEYCODE_A).toChar(), key.x + key.width / 2f, key.y + key.height / 2f, key.width.toFloat())
        }
        service.postRimeJob {
            val englishOnly = statusCached.isAsciiMode
            host.post {
                if (generation != glideGeneration || service.currentInputEditorInfo !== editor || !host.isAttachedToWindow) return@post
                glideJob = service.lifecycleScope.launch {
                    val candidates = runCatching { GlideRuntime.decode(host.context, points, keyCenters, englishOnly) }.getOrDefault(emptyList())
                    if (!isActive || generation != glideGeneration || service.currentInputEditorInfo !== editor || !host.isAttachedToWindow) return@launch
                    listener.showGlideCandidates(candidates) { candidate ->
                        if (generation == glideGeneration && service.currentInputEditorInfo === editor) {
                            glideGeneration++
                            listener.onSmartAction("text:${candidate.word}")
                        }
                    }
                }
            }
        }
    }

    private fun beginCursor() {
        host.removeCallbacks(longPress)
        if (service.currentInputEditorInfo !== editorAtDown) {
            cancelled = true
            clearVisuals()
            return
        }
        mode = Mode.CURSOR
        cursorNavigated = false
        cursorOriginX = lastX
        cursorOriginY = lastY
        keyView?.setPressedState(false)
        val page = spatial.begin(allowText = !isSensitiveEditor())
        cursorHasPage = page != null
        if (page != null) preview.showCursor(page.text, page.end, cursorOriginY)
        InputFeedbackManager.keyPressVibrate(host, true, keyCode)
    }

    private fun isSensitiveEditor(): Boolean {
        val info = service.currentInputEditorInfo ?: return true
        return OfflinePrivacyPolicy.isSensitive(info.inputType, info.imeOptions)
    }

    private fun moveCursor(x: Float, y: Float) {
        if (cancelled || (x == lastX && y == lastY)) return
        cursorNavigated = true
        if (!cursorHasPage) {
            spatial.move(x - lastX, y - lastY)
            return
        }
        val hit = preview.cursorHit(x - cursorOriginX, y - cursorOriginY) ?: return
        val actual = spatial.selectPageCaret(hit)
        if (actual == null) {
            cancelled = true
            clearVisuals()
            return
        }
        preview.updateCursor(actual)?.let { CursorDirectionFeedback.perform(host, it) }
    }

    private fun beginPinyin(dx: Float, dy: Float) {
        mode = Mode.PINYIN
        keyView?.setPressedState(false)
        val touch = ComposingTouch(editorAtDown, PinyinComposingScrubber(density)).also { composingTouch = it }
        service.postRimeJob {
            if (touch.cancelled || service.currentInputEditorInfo !== touch.editor || !statusCached.isComposing) return@postRimeJob
            val raw = getRawInput()
            val byteCaret = getRawCaret().coerceIn(0, raw.toByteArray(Charsets.UTF_8).size)
            val charCaret = raw.toByteArray(Charsets.UTF_8).copyOfRange(0, byteCaret).toString(Charsets.UTF_8).length
            if (touch.cancelled || service.currentInputEditorInfo !== touch.editor || !statusCached.isComposing) return@postRimeJob
            touch.scrubber.begin(raw, charCaret)
            touch.correction = if (isSensitiveEditor()) null else getCandidates(0, 5).asSequence()
                .mapNotNull { CorrectionPresentation.parse(it.comment) }.firstOrNull { !it.sentence }
            touch.scrubber.move(dx, dy)?.let { moveCursorPos(touch.scrubber.rimeCaretPosition()) }
            val rawPreview = touch.scrubber.preview
            host.post {
                if (composingTouch === touch && mode == Mode.PINYIN && !touch.cancelled && !isSensitiveEditor()) {
                    preview.showPinyin(rawPreview, touch.correction)
                }
            }
        }
    }

    private fun movePinyin(dx: Float, dy: Float) {
        val touch = composingTouch ?: return
        service.postRimeJob {
            if (touch.cancelled || service.currentInputEditorInfo !== touch.editor || !statusCached.isComposing) return@postRimeJob
            touch.scrubber.move(dx, dy)?.let { moveCursorPos(touch.scrubber.rimeCaretPosition()) }
            val rawPreview = touch.scrubber.preview
            host.post { if (composingTouch === touch && mode == Mode.PINYIN && !touch.cancelled && !isSensitiveEditor()) preview.showPinyin(rawPreview, touch.correction) }
        }
    }

    private fun clearVisuals() {
        host.removeCallbacks(longPress)
        keyView?.showFlickPreview(null)
        keyView?.setPressedState(false)
        heldKey?.keyPressOffsetY = 0f
        if (mode == Mode.WHEEL) wheel.cancel()
        if ((mode == Mode.CURSOR && cursorHasPage) || mode == Mode.PINYIN) preview.close()
        cursorHasPage = false
        spatial.end()
        flick.cancel()
        glide.cancel()
        if (mode == Mode.GLIDE) trail.clear()
    }

    fun cancel(finishPinyin: Boolean = false, preserveGlide: Boolean = false) {
        if (active) FastTypeTrace.log { "cancel seq=$traceSeq idx=$index mode=$mode finishPinyin=$finishPinyin" }
        if (!preserveGlide) {
            glideGeneration++
            glideJob?.cancel()
            glideJob = null
            listener.clearGlideCandidates()
        }
        if (!finishPinyin) composingTouch?.cancelled = true
        composingTouch = null
        clearVisuals()
        active = false
        cancelled = false
        index = -1
        keyCode = 0
        edgeTapEligible = false
        inCalibrationEditor = false
        calibrationPrompt = null
        touchId++
    }
}
