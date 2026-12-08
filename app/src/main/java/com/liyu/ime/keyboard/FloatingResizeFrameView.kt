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
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import androidx.annotation.ColorInt
import splitties.dimensions.dp
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 悬浮面板四角的等比缩放把手。
 *
 * 参考微信输入法的悬浮键盘：点一下顶部的拖动条，四角亮起**绿色折角**；按住任意一个角
 * 向外拖就把整块面板等比放大、向内拖则缩小，松手落盘（[onScaleCommit]）。
 *
 * 这个视图铺满整块面板，但只有四角那一小块会拦截触摸：按下点不在角上时 `onTouchEvent`
 * 直接返回 false，事件继续传给下面的键盘，因此它盖在按键上也不会挡住打字。
 */
@SuppressLint("ViewConstructor")
class FloatingResizeFrameView(context: Context) : View(context) {

    /** 当前已生效的缩放比例；拖动时以它为基准乘距离比。 */
    var scaleProvider: (() -> Float)? = null

    /** 开始拖某个角：调用方在这里记录基准并准备好实时预览。 */
    var onScaleStart: (() -> Unit)? = null

    /** 拖动中：给出**绝对**缩放比例，调用方只做视觉预览（不重建键盘）。 */
    var onScalePreview: ((Float) -> Unit)? = null

    /** 松手：把最终比例交给调用方落盘并按新尺寸重建。 */
    var onScaleCommit: ((Float) -> Unit)? = null

    /** 四角折角是否亮着。 */
    var bracketsVisible: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            visibility = if (value) View.VISIBLE else View.GONE
            invalidate()
        }

    @ColorInt var bracketColor: Int = DEFAULT_BRACKET_COLOR
        set(value) {
            field = value
            invalidate()
        }

    /**
     * 面板圆角半径（px），由输入视图按 `FLOATING_CORNER_DP` 写入。
     *
     * 折角要**沿圆角画弧**：面板是 18 dp 圆角，四角如果仍画直角 L 形，弧线下面会露出
     * 一条没有把手覆盖的直角边（实测内缩 14 px 的直角 L 形，与外轮廓不同心）。
     */
    var cornerRadiusPx: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private fun dp(value: Float): Float = value * density

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(BRACKET_STROKE_DP)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val corner = FloatArray(2)

    private var startScale = 1f
    private var startDistance = 0f

    /** 正在拖角：调用方据此暂停「自动隐藏把手」的计时。 */
    var isDragging: Boolean = false
        private set

    /**
     * 找出被按住的角：返回它在 [corner] 里的归一化坐标（0 或 1），没有命中返回 false。
     *
     * 命中区是一个以角为圆心、[HIT_RADIUS_DP] 为半径的圆——比折角本身大得多，手指按得住。
     */
    private fun hitCorner(x: Float, y: Float): Boolean {
        val inset = dp(BRACKET_INSET_DP)
        val radius = dp(HIT_RADIUS_DP)
        val candidates = arrayOf(
            floatArrayOf(inset, inset),
            floatArrayOf(width - inset, inset),
            floatArrayOf(inset, height - inset),
            floatArrayOf(width - inset, height - inset),
        )
        var best = Float.MAX_VALUE
        var found = false
        candidates.forEach { point ->
            val distance = hypot(x - point[0], y - point[1])
            if (distance <= radius && distance < best) {
                best = distance
                corner[0] = point[0]
                corner[1] = point[1]
                found = true
            }
        }
        return found
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!bracketsVisible) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!hitCorner(event.x, event.y)) return false
                isDragging = true
                startScale = scaleProvider?.invoke() ?: 1f
                startDistance = distanceToCenter(event.x, event.y).coerceAtLeast(1f)
                onScaleStart?.invoke()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return false
                val ratio = distanceToCenter(event.x, event.y) / startDistance
                val next = startScale * ratio
                onScalePreview?.invoke(
                    next.coerceIn(
                        LandscapeShapeGeometry.FLOATING_SCALE_MIN,
                        LandscapeShapeGeometry.FLOATING_SCALE_MAX,
                    ),
                )
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isDragging) return false
                isDragging = false
                val ratio = distanceToCenter(event.x, event.y) / startDistance
                val next = (startScale * ratio).coerceIn(
                    LandscapeShapeGeometry.FLOATING_SCALE_MIN,
                    LandscapeShapeGeometry.FLOATING_SCALE_MAX,
                )
                onScaleCommit?.invoke(next)
                return true
            }
        }
        return false
    }

    private fun distanceToCenter(x: Float, y: Float): Float =
        hypot(x - width / 2f, y - height / 2f).coerceAtLeast(1f)

    override fun onDraw(canvas: Canvas) {
        if (!bracketsVisible) return
        val inset = dp(BRACKET_INSET_DP)
        val arm = dp(BRACKET_ARM_DP)
        val left = inset
        val right = width - inset
        val top = inset
        val bottom = height - inset
        paint.color = bracketColor

        // 圆弧半径 = 面板圆角 - 内缩，与外轮廓同心：四角弧落在面板圆角内侧固定距离上。
        val radius = (cornerRadiusPx - inset).coerceAtLeast(0f)
        val c = radius
        path.reset()
        // 左上：竖臂 -> 四分之一弧 -> 横臂
        path.moveTo(left, top + c + arm)
        path.lineTo(left, top + c)
        if (c > 0f) path.arcTo(left, top, left + 2 * c, top + 2 * c, 180f, 90f, false)
        path.lineTo(left + c + arm, top)
        // 右上
        path.moveTo(right - c - arm, top)
        path.lineTo(right - c, top)
        if (c > 0f) path.arcTo(right - 2 * c, top, right, top + 2 * c, 270f, 90f, false)
        path.lineTo(right, top + c + arm)
        // 右下
        path.moveTo(right, bottom - c - arm)
        path.lineTo(right, bottom - c)
        if (c > 0f) path.arcTo(right - 2 * c, bottom - 2 * c, right, bottom, 0f, 90f, false)
        path.lineTo(right - c - arm, bottom)
        // 左下
        path.moveTo(left + c + arm, bottom)
        path.lineTo(left + c, bottom)
        if (c > 0f) path.arcTo(left, bottom - 2 * c, left + 2 * c, bottom, 90f, 90f, false)
        path.lineTo(left, bottom - c - arm)
        canvas.drawPath(path, paint)
    }

    companion object {
        /** 折角的边长（dp）。 */
        private const val BRACKET_ARM_DP = 23.8f

        /** 折角距面板边缘的内缩（dp）。 */
        private const val BRACKET_INSET_DP = 6f

        /** 折角线宽（dp）：和形态圆钮的描边同一档。 */
        private const val BRACKET_STROKE_DP = 3.6f

        /** 角的命中半径（dp）：手指按得住的圆。 */
        private const val HIT_RADIUS_DP = 44f

        /** 绿色折角：与设置页滑杆、轻提示同一套强调绿。 */
        private const val DEFAULT_BRACKET_COLOR = 0xFF83D4B2.toInt()
    }
}
