/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.smart.DeleteGestureState
import com.liyu.ime.smart.FastTypeTrace
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor

open class GestureFrame(context: Context) : FrameLayout(context) {
    open val feedbackKeyCode: Int get() = 0
    // This frame disables automatic platform feedback. Explicit keyboard feedback
    // uses the containing surface, whose user/system haptic setting still applies.
    private val feedbackSurface: View get() = parent as? View ?: this
    private val tunedFeedback get() = com.liyu.ime.smart.FeedbackTuningPrefs(context).configured

    private var touchId = 0
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var startTime = 0L

    private var isLongPressed = false
    private var slideActivated = false
    private var swipeTriggered = false

    private var longPressJob: Job? = null
    private var repeatJob: Job? = null
    private var doubleTapJob: Job? = null

    private var lastTapTime = 0L
    private var lastSwipeBehavior: KeyBehavior = KeyBehavior.CLICK

    private val lifecycleScope by lazy {
        findViewTreeLifecycleOwner()?.lifecycleScope!!
    }

    var onClick: (() -> Unit)? = null
    var onDoubleClick: (() -> Unit)? = null
    var onLazyDoubleClick: (() -> Unit)? = null
    var onLongClick: (() -> Unit)? = null

    var onSwipeLeft: (() -> Unit)? = null
    var onSwipeRight: (() -> Unit)? = null
    var onSwipeUp: (() -> Unit)? = null
    var onSwipeDown: (() -> Unit)? = null

    var onSlide: ((delta: Int, x: Float, y: Float) -> Unit)? = null

    /**
     * 长按连删期间右滑回填：参数是本次事件需要回填的段数。只有 `⌫`（[feedbackKeyCode]
     * 为 DEL 且可重复）会用到，其余键保持 nil。
     */
    var onDeleteUndo: ((steps: Int) -> Unit)? = null

    /**
     * 长按删除的距离加速灵敏度，由 `⌫` 键实时判断：返回 0 表示关闭（保持固定节拍，
     * 即传统连删），正数是百分比（100 = 默认）。为 null 时同样保持原有固定节拍。
     */
    var deleteAcceleration: (() -> Int)? = null

    var onPress: (() -> Unit)? = null
    var onRelease: ((behavior: KeyBehavior, longPress: Boolean) -> Unit)? = null
    var onCancel: (() -> Unit)? = null
    var onMove: ((x: Float, y: Float, longPress: Boolean) -> Unit)? = null
    var onSwipe: ((behavior: KeyBehavior) -> Unit)? = null

    var isRepeatable = false
    var isSlideCursor = false
    var isSlideDelete = false

    /** 长按期间向左累计的删除距离（dp），连删节拍按它压缩。 */
    private var deleteTravelDp = 0f
    /** 已经发出的回填段数，配合当前的右移距离做增量。 */
    private var deleteUndoIssued = 0
    /** 本手势在长按期间发生过横向位移：抬手时不再触发长按动作。 */
    private var deleteGestureSlid = false
    /** 正在右滑回填：暂停连删，避免一边删一边往回荡。 */
    private var deleteRestoring = false

    var hasLongPress = false
    var hasDouble = false
    var hasLazyDouble = false
    var hasPopup = false

    /**
     * 是否需要长按计时。默认等于 [hasLongPress]；子类可以在按键没有主题长按动作时
     * 仍然要求长按（如「长按回车换行」），并且必须实时读偏好，不能只在构造时快照。
     */
    open val wantsLongPress: Boolean get() = hasLongPress

    // Settings pages delegate swipes to their parent using Android touch slop.
    // Every other keyboard and liquid item keeps the existing gesture policy.
    var allowSwipeDetection = true

    init {
        // disable system sound effect and haptic feedback
        isSoundEffectsEnabled = false
        isHapticFeedbackEnabled = false
        // avoid gaining focus unexpectedly
        isFocusable = false
        isFocusableInTouchMode = false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!isEnabled) return false
                touchId = (touchId + 1) and 0xFFFF
                val currentTouchId = touchId
                startX = x
                startY = y
                lastX = startX
                startTime = SystemClock.elapsedRealtime()

                isLongPressed = false
                slideActivated = false
                swipeTriggered = false
                lastSwipeBehavior = KeyBehavior.CLICK
                deleteTravelDp = 0f
                deleteUndoIssued = 0
                deleteGestureSlid = false
                deleteRestoring = false
                FastTypeTrace.log("gf down id=$currentTouchId code=$feedbackKeyCode")

                drawableHotspotChanged(x, y)
                isPressed = true
                if (tunedFeedback || vibrateOnKeyPress) InputFeedbackManager.keyPressVibrate(feedbackSurface, keyCode = feedbackKeyCode)
                onPress?.invoke()

                if (wantsLongPress || isRepeatable || hasPopup) {
                    startLongPressJob(currentTouchId)
                }

                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isEnabled) return false
                drawableHotspotChanged(x, y)

                val dx = x - startX
                val dy = y - startY

                onMove?.invoke(x, y, isLongPressed)

                // 长按成立后的横向位移：这里只累计距离、按步回填，不碰 slideActivated
                // 与 swipeTriggered。它们是「长按之前」的判定，长按之后再改会把这一手势
                // 变成滑动或拨动，抢掉连删。
                if (isLongPressed && isRepeatable && feedbackKeyCode == KeyEvent.KEYCODE_DEL) {
                    val density = resources.displayMetrics.density
                    deleteTravelDp = DeleteGestureState.deleteTravelDp(dx, density)
                    val restoreTravel = DeleteGestureState.restoreTravelDp(dx, density)
                    deleteRestoring = restoreTravel > 0f
                    val steps = DeleteGestureState.restoreSteps(restoreTravel)
                    if (steps > deleteUndoIssued) {
                        onDeleteUndo?.invoke(steps - deleteUndoIssued)
                        deleteUndoIssued = steps
                    } else if (steps < deleteUndoIssued) {
                        // 手指又滑回删除方向：回填额度同步收回，再次右移才会重新回填。
                        deleteUndoIssued = steps
                    }
                    if (deleteTravelDp > 0f || restoreTravel > 0f) deleteGestureSlid = true
                }

                if ((isSlideCursor || isSlideDelete) && onSlide != null && !isLongPressed && swipeTravel > 0) {
                    if (!slideActivated) {
                        if (abs(dx) >= swipeTravel) {
                            slideActivated = true
                            lastX = startX
                        }
                    }

                    if (slideActivated) {
                        val step = getNStep(lastX, x, slideStepSize.toFloat())
                        if (step != 0) {
                            onSlide?.invoke(step, x, y)
                            lastX = x
                        }
                    }
                }

                if (!isLongPressed && allowSwipeDetection) {
                    val behavior = detectSwipe(dx, dy)
                    if (behavior != lastSwipeBehavior) {
                        lastSwipeBehavior = behavior
                        if (behavior != KeyBehavior.CLICK) {
                            onSwipe?.invoke(behavior)
                        }
                    }
                }

                return true
            }

            MotionEvent.ACTION_UP -> {
                val dx = x - startX
                val dy = y - startY
                FastTypeTrace.log(
                    "gf up id=$touchId code=$feedbackKeyCode dx=$dx dy=$dy " +
                        "hold=${SystemClock.elapsedRealtime() - startTime}ms long=$isLongPressed swipe=$swipeTriggered",
                )

                isPressed = false
                if (tunedFeedback) {
                    if (!slideActivated && (!isLongPressed || isRepeatable)) InputFeedbackManager.keyReleaseFeedback(feedbackSurface, feedbackKeyCode)
                } else if (vibrateOnKeyRelease) InputFeedbackManager.keyPressVibrate(feedbackSurface, keyCode = feedbackKeyCode)
                cancelJobs()

                if (slideActivated) {
                    onSlide?.invoke(0, x, y)
                    onCancel?.invoke()
                    return true
                }

                if (isLongPressed) {
                    // 长按期间已经横向滑动过：这一手势的语义是「删除/撤销」，抬手不能再
                    // 触发长按动作（否则 ⌫ 的用户长按绑定会在这里被误触发）。
                    if (deleteGestureSlid) {
                        onCancel?.invoke()
                        return true
                    }
                    dispatchBehavior(KeyBehavior.LONG_CLICK, true)
                    return true
                }

                if (swipeTriggered) {
                    dispatchBehavior(lastSwipeBehavior, false)
                    return true
                }

                if (!hasDouble && !hasLazyDouble) {
                    dispatchBehavior(KeyBehavior.CLICK, false)
                    return true
                }

                val now = SystemClock.elapsedRealtime()
                val delta = now - lastTapTime
                if (delta <= doubleTapTimeout) {
                    lastTapTime = 0
                    doubleTapJob?.cancel()
                    if (hasDouble) {
                        dispatchBehavior(KeyBehavior.DOUBLE_CLICK, false)
                    } else {
                        dispatchBehavior(KeyBehavior.LAZY_DOUBLE_CLICK, false)
                    }
                } else {
                    lastTapTime = now
                    if (hasLazyDouble && !hasDouble) {
                        doubleTapJob = lifecycleScope.launch {
                            delay(doubleTapTimeout.toLong())
                            if (lastTapTime == now) {
                                lastTapTime = 0
                                dispatchBehavior(KeyBehavior.CLICK, false)
                            }
                        }
                    } else {
                        dispatchBehavior(KeyBehavior.CLICK, false)
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                cancelJobs()
                FastTypeTrace.log("gf cancel id=$touchId code=$feedbackKeyCode")

                isLongPressed = false
                slideActivated = false
                swipeTriggered = false
                deleteTravelDp = 0f
                deleteUndoIssued = 0
                deleteGestureSlid = false
                deleteRestoring = false

                onCancel?.invoke()
                return true
            }
        }

        return true
    }

    private fun startLongPressJob(currentTouchId: Int) {
        longPressJob = lifecycleScope.launch {
            delay(longPressTimeout.toLong())
            if (touchId != currentTouchId) return@launch
            if (swipeTriggered || slideActivated) return@launch
            isLongPressed = true
            FastTypeTrace.log("gf longpress id=$touchId code=$feedbackKeyCode")

            if (tunedFeedback || vibrateOnKeyPress) InputFeedbackManager.keyPressVibrate(feedbackSurface, true, feedbackKeyCode)

            if (isRepeatable) {
                startRepeatJob()
            } else {
                performLongClick()
            }
        }
    }

    private fun startRepeatJob() {
        val start = SystemClock.uptimeMillis()
        val backspace = feedbackKeyCode == KeyEvent.KEYCODE_DEL
        repeatJob = lifecycleScope.launch {
            try {
                // The schedule is anchored on the planned beat, not on the moment this
                // coroutine wakes up, so a late wake-up catches the missed beat up
                // instead of silently stretching the deletion interval.
                var target = start
                while (true) {
                    // 右滑回填期间不删：否则会在用户往回荡的同时继续往前删。
                    if (!deleteRestoring) {
                        if (tunedFeedback || vibrateOnKeyRepeat) InputFeedbackManager.keyPressVibrate(feedbackSurface, keyCode = feedbackKeyCode)
                        dispatchBehavior(KeyBehavior.CLICK, true)
                    }
                    val now = SystemClock.uptimeMillis()
                    val interval = if (backspace) {
                        // 左移越远节奏越快；灵敏度为 0（开关关闭）时与旧节拍完全一致。
                        DeleteGestureState.intervalMillis(
                            repeatInterval, now - start, deleteTravelDp, deleteAcceleration?.invoke() ?: 0,
                        )
                    } else {
                        repeatInterval.toLong()
                    }
                    target = BackspaceRepeat.nextTarget(target, now, interval)
                    delay(BackspaceRepeat.waitMillis(target, SystemClock.uptimeMillis()).coerceAtLeast(0L))
                }
            } finally {
                onCancel?.invoke()
            }
        }
    }

    private fun detectSwipe(dx: Float, dy: Float): KeyBehavior {
        val absDx = abs(dx)
        val absDy = abs(dy)

        val distance = if (absDx > absDy) absDx else absDy
        val elapsed = SystemClock.elapsedRealtime() - startTime

        val velocity = if (elapsed > 0) {
            (distance / elapsed) * 1000f
        } else {
            0f
        }

        val isSwipe =
            (swipeTravel > 0 && distance >= swipeTravel) ||
                (swipeVelocity > 0 && velocity >= swipeVelocity)
        swipeTriggered = isSwipe

        if (!isSwipe) return KeyBehavior.CLICK
        return if (absDx > absDy) {
            if (dx > 0) KeyBehavior.SWIPE_RIGHT else KeyBehavior.SWIPE_LEFT
        } else {
            if (dy > 0) KeyBehavior.SWIPE_DOWN else KeyBehavior.SWIPE_UP
        }
    }

    private fun dispatchBehavior(
        behavior: KeyBehavior,
        longPress: Boolean,
    ) {
        FastTypeTrace.log("gf dispatch id=$touchId code=$feedbackKeyCode behavior=$behavior longPress=$longPress")
        onRelease?.invoke(behavior, longPress)
        when (behavior) {
            KeyBehavior.CLICK -> performClick()
            KeyBehavior.DOUBLE_CLICK -> onDoubleClick?.invoke()
            KeyBehavior.LAZY_DOUBLE_CLICK -> onLazyDoubleClick?.invoke()
            KeyBehavior.SWIPE_LEFT -> onSwipeLeft?.invoke()
            KeyBehavior.SWIPE_RIGHT -> onSwipeRight?.invoke()
            KeyBehavior.SWIPE_UP -> onSwipeUp?.invoke()
            KeyBehavior.SWIPE_DOWN -> onSwipeDown?.invoke()
            else -> {}
        }
    }

    private fun cancelJobs() {
        longPressJob?.cancel()
        repeatJob?.cancel()
        doubleTapJob?.cancel()
    }

    override fun onDetachedFromWindow() {
        cancelJobs()
        isPressed = false
        lastTapTime = 0
        super.onDetachedFromWindow()
    }

    fun getNStep(start: Float, end: Float, step: Float): Int = (if (start < end) 1 else -1) *
        floor(abs(end - start) / step).toInt()

    override fun setOnLongClickListener(l: OnLongClickListener?) {
        hasLongPress = l != null
        super.setOnLongClickListener(l)
    }

    override fun performClick(): Boolean {
        super.performClick()
        onClick?.invoke()
        return true
    }

    override fun performLongClick(): Boolean {
        val handled = super.performLongClick()
        onLongClick?.invoke()
        return handled || onLongClick != null
    }

    companion object {
        private val swipeTravel by AppPrefs.defaultInstance().keyboard.swipeTravel
        private val swipeVelocity by AppPrefs.defaultInstance().keyboard.swipeVelocity
        private val longPressTimeout by AppPrefs.defaultInstance().keyboard.longPressTimeout
        private val repeatInterval by AppPrefs.defaultInstance().keyboard.repeatInterval
        private val doubleTapTimeout by AppPrefs.defaultInstance().keyboard.doubleTapTimeout
        private val slideStepSize by AppPrefs.defaultInstance().keyboard.slideStepSize
        private val vibrateOnKeyPress by AppPrefs.defaultInstance().keyboard.vibrateOnKeyPress
        private val vibrateOnKeyRelease by AppPrefs.defaultInstance().keyboard.vibrateOnKeyRelease
        private val vibrateOnKeyRepeat by AppPrefs.defaultInstance().keyboard.vibrateOnKeyRepeat
    }
}
