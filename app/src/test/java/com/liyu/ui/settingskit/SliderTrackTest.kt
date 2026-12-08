/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.settingskit

import com.liyu.util.SliderAccent
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe

private val lightTrack = SliderAccent.track(darkTheme = false)
private val lightAccent = SliderAccent.green(darkTheme = false)
private val darkTrack = SliderAccent.track(darkTheme = true)
private val darkAccent = SliderAccent.green(darkTheme = true)

/** 把 [SliderTrackPainter] 画进一条像素行：忽略竖直方向，只记录每一列最后落下的颜色。 */
private class RasterRow(
    private val width: Int,
) : SliderFill {
    val pixels = IntArray(width)
    var firstBandTop = Float.NaN
    var firstBandBottom = Float.NaN

    override fun roundRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radii: FloatArray,
        color: Int,
    ) {
        if (firstBandTop.isNaN()) {
            firstBandTop = top
            firstBandBottom = bottom
        }
        val from = left.toInt().coerceIn(0, width)
        val to = right.toInt().coerceIn(0, width)
        for (x in from until to) pixels[x] = color
    }
}

private fun renderRow(
    width: Int,
    level: Int,
    trackColor: Int,
    accentColor: Int,
): IntArray {
    val row = RasterRow(width)
    SliderTrackPainter(trackColor, accentColor, trackHeightPx = 18)
        .paint(row, width, height = 132, level = level)
    // 轨道带必须落在 44dp 触摸区的中线上，不从 0 开始铺满整块高度。
    row.firstBandTop shouldBe 57f
    row.firstBandBottom shouldBe 75f
    return row.pixels
}

/**
 * 「绿色只覆盖已选段」的自动断言。
 *
 * 上一版把 `GradientDrawable` 当 progress 层，SeekBar 的 level 传下去也不会裁剪，于是
 * 30% / 80% / 100% 三档的轨道像素完全一致（整条纯绿）。这里用生产代码里的
 * [SliderTrackPainter] 把一条像素行光栅化出来（纯 JVM，不需要 Robolectric）：同一行里
 * 绿色像素数与 level 成正比，30% 时右侧 70% 必须仍是轨道灰。
 */
class SliderTrackTest : StringSpec(
    {
        "30% 与 100% 的已选段宽度不同，未选段保持轨道灰" {
            val rowWidth = 1000
            val thirty = renderRow(rowWidth, SliderTrackGeometry.progressLevel(30, 0, 100), lightTrack, lightAccent)
            val hundred = renderRow(rowWidth, SliderTrackGeometry.progressLevel(100, 0, 100), lightTrack, lightAccent)

            thirty.count { it == lightAccent } shouldBe 300
            thirty.count { it == lightTrack } shouldBe 700
            // 左端是已选段，右端仍是未选段——不是「整条绿」。
            thirty[0] shouldBe lightAccent
            thirty[299] shouldBe lightAccent
            thirty[300] shouldBe lightTrack
            thirty[rowWidth - 1] shouldBe lightTrack

            hundred.count { it == lightAccent } shouldBe rowWidth
            hundred.count { it == lightTrack } shouldBe 0

            (hundred.count { it == lightAccent }) shouldBeGreaterThan thirty.count { it == lightAccent }
        }

        "80% 落在 30% 与 100% 之间" {
            val rowWidth = 1000
            fun accent(percent: Int) =
                renderRow(rowWidth, SliderTrackGeometry.progressLevel(percent, 0, 100), lightTrack, lightAccent)
                    .count { it == lightAccent }

            accent(30) shouldBe 300
            accent(80) shouldBe 800
            accent(100) shouldBe 1000
            accent(80) shouldBeGreaterThan accent(30)
            accent(100) shouldBeGreaterThan accent(80)
        }

        "深浅主题都按同一比例分段" {
            val rowWidth = 1200
            val dark = renderRow(rowWidth, SliderTrackGeometry.progressLevel(30, 0, 100), darkTrack, darkAccent)
            dark.count { it == darkAccent } shouldBe 360
            dark.count { it == darkTrack } shouldBe 840
            // 深浅两套轨道色不能相同，否则深色主题上轨道看不见。
            (darkTrack != lightTrack) shouldBe true
            (darkAccent != lightAccent) shouldBe true
        }

        "轨道条竖直居中且不撑满 44dp 触摸区" {
            val boundsHeight = 132
            val trackHeight = 18
            SliderTrackGeometry.bandHeight(boundsHeight, trackHeight) shouldBe 18f
            SliderTrackGeometry.bandTop(boundsHeight, trackHeight) shouldBe 57f
            SliderTrackGeometry.bandRadius(boundsHeight, trackHeight) shouldBe 9f
            // 控件比设计高度还矮时轨道跟着缩，不会画到外面。
            SliderTrackGeometry.bandHeight(10, 18) shouldBe 10f
            SliderTrackGeometry.bandTop(10, 18) shouldBe 0f
        }

        "level 与宽度越界都收敛到 0..满宽" {
            SliderTrackGeometry.selectedWidth(1000, SliderTrackGeometry.MAX_LEVEL) shouldBe 1000
            SliderTrackGeometry.selectedWidth(1000, SliderTrackGeometry.MAX_LEVEL + 500) shouldBe 1000
            SliderTrackGeometry.selectedWidth(1000, -1) shouldBe 0
            SliderTrackGeometry.selectedWidth(0, 5000) shouldBe 0
            SliderTrackGeometry.progressLevel(200, 0, 200) shouldBe SliderTrackGeometry.MAX_LEVEL
            SliderTrackGeometry.progressLevel(0, 20, 120) shouldBe 0
            SliderTrackGeometry.progressLevel(120, 20, 120) shouldBe SliderTrackGeometry.MAX_LEVEL
            // 区间退化（max == min）时不该除零，落回 0 而不是 NaN。
            SliderTrackGeometry.progressLevel(5, 5, 5) shouldBe 0
        }
    },
)
