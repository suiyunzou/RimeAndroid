/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.settingskit

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * 滑杆轨道的纯几何：给定轨道宽度与 level，算出「已选段」到哪儿为止。
 *
 * 这里刻意不引用 `android.graphics`：上一版把 [android.graphics.drawable.GradientDrawable]
 * 直接当 SeekBar 的 progress 层，而 `GradientDrawable` 不响应 `setLevel`，于是 progress
 * 层永远铺满整条轨道——30%、80%、100% 三档的轨道像素完全一样，滑块怎么拖都是整条绿。
 * 现在「已选段宽度」只由这个纯函数算，进度层是自绘的 [SliderTrackDrawable]（按 level
 * 画到 [selectedWidth] 为止），并且 JVM 单测直接拿同一个函数把一条像素行光栅化出来比较
 * 30% 与 100% 的绿色像素数，回归成整条绿会立刻失败。
 *
 * [MAX_LEVEL] 与系统 `ProgressBar` 的 level 量程一致（0..10000）。
 */
object SliderTrackGeometry {
    /** SeekBar 的 level 满值，与 `ProgressBar.getMax()` 无关。 */
    const val MAX_LEVEL = 10_000

    /** progress/min/max 换算成 0..[MAX_LEVEL]；与系统内部换算同式。 */
    fun progressLevel(
        progress: Int,
        min: Int = 0,
        max: Int = 100,
    ): Int {
        val span = (max - min).coerceAtLeast(1)
        return ((progress - min).toLong() * MAX_LEVEL / span).toInt().coerceIn(0, MAX_LEVEL)
    }

    /** 已选段的像素宽度：从轨道左端画到 thumb 所在的进度位置。 */
    fun selectedWidth(
        trackWidth: Int,
        level: Int,
    ): Int {
        if (trackWidth <= 0) return 0
        val clamped = level.coerceIn(0, MAX_LEVEL)
        return (trackWidth.toLong() * clamped / MAX_LEVEL).toInt().coerceIn(0, trackWidth)
    }

    /** 轨道条的高度：不超过设计高度，控件再高也不会变成一根粗带。 */
    fun bandHeight(
        boundsHeight: Int,
        trackHeight: Int,
    ): Float = minOf(boundsHeight, trackHeight).coerceAtLeast(0).toFloat()

    /** 轨道条的顶边：在控件里竖直居中。 */
    fun bandTop(
        boundsHeight: Int,
        trackHeight: Int,
    ): Float = (boundsHeight - bandHeight(boundsHeight, trackHeight)) / 2f

    /** 胶囊半径：等于带宽的一半。 */
    fun bandRadius(
        boundsHeight: Int,
        trackHeight: Int,
    ): Float = bandHeight(boundsHeight, trackHeight) / 2f
}

/**
 * 一次圆角矩形填充，形状与 `Canvas.drawRoundRect(RectF, FloatArray, Paint)` 同构。
 *
 * 抽出来是为了让 [SliderTrackPainter] 能在 JVM 单测里被光栅化成一条像素行，不必拉起
 * Android 运行时；生产实现是 [SliderTrackDrawable]，把坐标平移到 Drawable 的 bounds。
 */
internal fun interface SliderFill {
    fun roundRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radii: FloatArray,
        color: Int,
    )
}

/**
 * 轨道上色：先铺满整条浅灰轨道，再把已选段（左端到 level 对应位置）涂成绿色。
 *
 * 已选段右端在这一档还没到轨道尽头时是**方角**（半径 0），因为它的尽头永远压在
 * 20×12dp 的滑块胶囊底下；画成圆角会露出一个「绿色小胶囊压在灰胶囊上」的第二层形状。
 * 纯 Kotlin，单测直接核对像素。
 */
internal class SliderTrackPainter(
    private val trackColor: Int,
    private val accentColor: Int,
    private val trackHeightPx: Int,
) {
    private val radii = FloatArray(8)

    fun paint(
        fill: SliderFill,
        width: Int,
        height: Int,
        level: Int,
    ) {
        if (width <= 0 || height <= 0) return
        val bandHeight = SliderTrackGeometry.bandHeight(height, trackHeightPx)
        if (bandHeight <= 0f) return
        val top = SliderTrackGeometry.bandTop(height, trackHeightPx)
        val bottom = top + bandHeight
        val radius = SliderTrackGeometry.bandRadius(height, trackHeightPx)

        // 未选段：整条浅灰轨道。
        fillRoundRect(fill, 0f, top, width.toFloat(), bottom, radius, radius, radius, radius, trackColor)

        // 已选段：左端圆角贴住轨道起点，右端方角藏在滑块下面。
        val selected = SliderTrackGeometry.selectedWidth(width, level)
        if (selected <= 0) return
        val selectedRightRadius = if (selected >= width) radius else 0f
        fillRoundRect(
            fill,
            0f,
            top,
            selected.toFloat(),
            bottom,
            radius,
            radius,
            selectedRightRadius,
            selectedRightRadius,
            accentColor,
        )
    }

    private fun fillRoundRect(
        fill: SliderFill,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        topLeft: Float,
        topRight: Float,
        bottomRight: Float,
        bottomLeft: Float,
        color: Int,
    ) {
        radii[0] = topLeft
        radii[1] = topLeft
        radii[2] = topRight
        radii[3] = topRight
        radii[4] = bottomRight
        radii[5] = bottomRight
        radii[6] = bottomLeft
        radii[7] = bottomLeft
        fill.roundRect(left, top, right, bottom, radii, color)
    }
}

/**
 * SeekBar 的 progressDrawable：浅灰轨道 + 只覆盖已选段的绿色。
 *
 * 这是上一版真正的缺陷所在——不能拿一个忽略 `setLevel` 的 shape 当进度层。这里把
 * [SliderTrackPainter] 画到自己的 bounds 上，`onLevelChange` 每次都重画，所以 level
 * 直接决定绿色画到哪一列，和滑块位置同步（SeekBar 的 thumb 左右各让出半个滑块宽，
 * 缝隙始终被 20dp 宽的胶囊盖住）。
 */
internal class SliderTrackDrawable(
    trackColor: Int,
    accentColor: Int,
    trackHeightPx: Int,
) : Drawable(),
    SliderFill {
    private val painter = SliderTrackPainter(trackColor, accentColor, trackHeightPx)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private val path = Path()

    private var canvas: Canvas? = null
    private var drawAlpha = 255

    override fun draw(canvas: Canvas) {
        val area = bounds
        if (area.width() <= 0 || area.height() <= 0) return
        this.canvas = canvas
        painter.paint(this, area.width(), area.height(), level)
        this.canvas = null
    }

    override fun roundRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radii: FloatArray,
        color: Int,
    ) {
        val target = canvas ?: return
        if (right <= left) return
        val area = bounds
        paint.color = color
        paint.alpha = drawAlpha
        rect.set(area.left + left, area.top + top, area.left + right, area.top + bottom)
        // 四个角可以各自不同半径（已选段右端是方角），Canvas 只提供统一半径的 drawRoundRect，
        // 所以走 Path。Path 复用，每帧不额外分配。
        path.reset()
        path.addRoundRect(rect, radii, Path.Direction.CW)
        target.drawPath(path, paint)
    }

    override fun onLevelChange(level: Int): Boolean {
        invalidateSelf()
        return true
    }

    override fun setAlpha(alpha: Int) {
        val clamped = alpha.coerceIn(0, 255)
        if (clamped == drawAlpha) return
        drawAlpha = clamped
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
