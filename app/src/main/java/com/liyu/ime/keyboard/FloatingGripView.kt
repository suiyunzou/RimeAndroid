/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.ColorInt
import splitties.dimensions.dp

/**
 * 悬浮面板顶沿的拖动条。
 *
 * 参考微信输入法的悬浮键盘：面板顶部正中一条**浅灰圆角短条**，按住它可以把面板拖到任意
 * 位置；点一下这条（不拖动）会亮起四角的绿色把手（见 [FloatingResizeFrameView]），
 * 再拖四角就是等比缩放。双击仍然复位到默认位置与原始大小。
 *
 * 拖动用 [MotionEvent.getRawX]/[getRawY] 而不是 `event.x/y`：把手自己随面板一起移动，
 * 用视图内坐标会把面板位移抵消掉（实测只有手指位移的 0.47–0.5 倍）。原始坐标是屏幕坐标，
 * 不受视图移动影响，因此「手指走多远、面板走多远」。
 */
@SuppressLint("ViewConstructor")
class FloatingGripView(context: Context) : View(context) {

    /** 按下时回调：调用方在这里记录面板当前位置，作为本次拖动的基准。 */
    var onDragStart: (() -> Unit)? = null

    /** 拖动回调：相对按下点的位移（px，屏幕坐标，可正可负），横向与纵向都报。 */
    var onDrag: ((dx: Float, dy: Float) -> Unit)? = null

    /** 松手回调：用来把面板位置落盘。 */
    var onDragEnd: (() -> Unit)? = null

    /** 单击（没拖动）：切换四角缩放把手。 */
    var onTap: (() -> Unit)? = null

    /** 双击复位位置与大小；无障碍的「点击」动作也走这里，便于读屏用户复位。 */
    var onReset: (() -> Unit)? = null

    /** 拖动条颜色：浅灰，和参考设计一致；深色主题下由调用方换成亮一档的灰。 */
    @ColorInt var barColor: Int = DEFAULT_BAR_COLOR
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private fun dp(value: Float): Float = value * density

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val barRect = RectF()

    private var downRawX = 0f
    private var downRawY = 0f
    private var dragging = false

    /** 上一次「未拖动的按下」时间与位置，用来判定双击；0 表示没有可配对的上一次。 */
    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    init {
        isClickable = true
        isFocusable = false
        contentDescription = "拖动悬浮键盘：按住这条可移动位置，单击显示四角缩放把手，双击复位"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize(dp(TOUCH_WIDTH_DP).toInt(), widthMeasureSpec),
            resolveSize(dp(TOUCH_HEIGHT_DP).toInt(), heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = dp(GLYPH_TOP_DP)
        val halfW = dp(BAR_WIDTH_DP) / 2f
        val halfH = dp(BAR_HEIGHT_DP) / 2f
        barRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
        paint.style = Paint.Style.FILL
        paint.color = barColor
        paint.alpha = if (dragging) 255 else IDLE_ALPHA
        canvas.drawRoundRect(barRect, halfH, halfH, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                dragging = false
                onDragStart?.invoke()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && (kotlin.math.abs(dx) >= touchSlop || kotlin.math.abs(dy) >= touchSlop)) {
                    dragging = true
                }
                if (dragging) {
                    onDrag?.invoke(dx, dy)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val moved = dragging
                dragging = false
                invalidate()
                if (moved) {
                    onDragEnd?.invoke()
                } else {
                    val now = SystemClock.uptimeMillis()
                    val nearLast = lastTapTime != 0L &&
                        now - lastTapTime <= doubleTapTimeout &&
                        kotlin.math.abs(event.rawX - lastTapX) <= touchSlop * 2 &&
                        kotlin.math.abs(event.rawY - lastTapY) <= touchSlop * 2
                    if (nearLast) {
                        lastTapTime = 0L
                        onReset?.invoke()
                    } else {
                        lastTapTime = now
                        lastTapX = event.rawX
                        lastTapY = event.rawY
                        onTap?.invoke()
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                val moved = dragging
                dragging = false
                invalidate()
                if (moved) onDragEnd?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    /** 读屏用户没法双击拖动：把「点击」动作直接映射到复位。 */
    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_CLICK) {
            onReset?.invoke()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    companion object {
        /** 触摸带高度：只占面板顶部的 32dp，候选文字仍在下面可点。 */
        const val TOUCH_HEIGHT_DP = 32

        /** 触摸带宽度：比拖动条大得多，横屏下好按住。 */
        private const val TOUCH_WIDTH_DP = 96

        /** 拖动条的宽与高（dp）：短横条，和参考设计一致。 */
        private const val BAR_WIDTH_DP = 48f
        private const val BAR_HEIGHT_DP = 5f

        /** 拖动条画在触摸带顶部，避开候选文字。 */
        private const val GLYPH_TOP_DP = 10f

        /** 静止态透明度（0–255）：看得见但不抢候选文字的注意力。 */
        private const val IDLE_ALPHA = 220

        /** 浅灰条：悬浮面板是灰蓝底，这条要比它深一档才看得见。 */
        private const val DEFAULT_BAR_COLOR = 0xFF8E9299.toInt()
    }
}
