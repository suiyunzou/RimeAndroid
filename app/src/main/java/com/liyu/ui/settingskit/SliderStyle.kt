/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.settingskit

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.widget.SeekBar
import com.liyu.util.SliderAccent

/**
 * The one look every slider in the app uses.
 *
 * 统一成「浅灰轨道 + 绿色已选段 + 灰色圆角滑块」：轨道铺 [SliderAccent.track] 的浅灰，
 * 只把从轨道左端到滑块位置的**已选段**画成 [SliderAccent.green] 的绿；滑块是 20×12 dp
 * 的灰色胶囊（深浅主题各一档灰），描边是卡片底色 `palette.background`。44 dp 高的控件
 * 保证触摸目标。调用方设置的 `*TintList` 会被替换，避免系统主题把滑块染回不可见的颜色。
 *
 * 绿色**不铺满整条轨道**：滑块右侧保持浅灰，否则整条轨道看起来全是绿的，进度没有参照。
 *
 * 进度层不再是 `GradientDrawable`：它不认识 `setLevel`，SeekBar 每帧把 level 传下去也
 * 不会被裁剪，整条轨道永远是纯绿。现在用 [SliderTrackDrawable] 自绘「绿底 + 只到已选
 * 段为止的灰色」，已选段宽度由 [SliderTrackGeometry.selectedWidth] 按 level 算出。
 */
object SliderStyle {
    /** Height the control should be given by its layout, in dp, so the thumb stays tappable. */
    const val TOUCH_TARGET_DP = 44

    /** Drawable height used by [apply]; also the vertical inset callers should not add. */
    const val TRACK_DP = 6

    /** 灰色滑块（胶囊）的尺寸，单位 dp。 */
    private const val THUMB_WIDTH_DP = 20
    private const val THUMB_HEIGHT_DP = 12

    private const val THUMB_STROKE_DP = 1

    fun apply(
        bar: SeekBar,
        palette: Palette,
    ) {
        val density = bar.resources.displayMetrics.density
        val trackHeight = (TRACK_DP * density).toInt().coerceAtLeast(1)
        // 绿色只画到滑块为止：滑块左边是已选段（绿），滑块右边回到浅灰轨道，不再整条绿。
        val selected = SliderAccent.green(palette.dark)
        bar.progressDrawable =
            SliderTrackDrawable(
                trackColor = SliderAccent.track(palette.dark),
                accentColor = selected,
                trackHeightPx = trackHeight,
            ).apply {
                // 调用方可能在 apply 之前就设好了 progress（设置页弹窗就是这样），
                // 新 drawable 的 level 初值是 0，不同步一次会把已选段画成空。
                level = levelFor(bar)
            }
        bar.splitTrack = false
        val thumbWidth = (THUMB_WIDTH_DP * density).toInt().coerceAtLeast(1)
        val thumbHeight = (THUMB_HEIGHT_DP * density).toInt().coerceAtLeast(1)
        bar.thumb =
            GradientDrawable().apply {
                // 圆角胶囊而不是圆点：和轨道同一条水平线上，看起来像滑块的把手。
                shape = GradientDrawable.RECTANGLE
                cornerRadius = thumbHeight / 2f
                setColor(SliderAccent.track(palette.dark))
                setStroke((THUMB_STROKE_DP * density).toInt().coerceAtLeast(1), palette.background)
                setSize(thumbWidth, thumbHeight)
            }
    }

    /** 当前 progress 对应的 level（0..10000），供 [SliderTrackDrawable] 初始化。 */
    internal fun levelFor(bar: SeekBar): Int {
        @Suppress("DEPRECATION")
        val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) bar.min else 0
        return SliderTrackGeometry.progressLevel(bar.progress, min, bar.max)
    }
}
