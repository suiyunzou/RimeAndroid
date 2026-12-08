// SPDX-FileCopyrightText: 2015 - 2026 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.liyu.util

import kotlin.math.pow

/**
 * 滑杆与拖拽把手的统一配色：「浅灰轨道 + 绿色已选段 + 灰色圆角滑块」。
 *
 * 绿色只画滑块左侧的已选段，滑块右侧保持浅灰轨道——之前让绿色铺满整条轨道再拿灰画进度，
 * 看起来「整条都是绿的」，反而没有进度参照。滑块本身用灰（深浅主题各一档），压在同色
 * 已选段上时靠卡片底色的描边分界。悬浮面板上沿把手和键盘高度页把手不改，它们不是进度条，
 * 绿色圆点是强调标记：
 * - 绿色取 `#3FA34D` 一档（深浅主题各一套；深色主题用亮一档的绿，保证暗底上仍清楚）；
 * - 灰用浅灰（深色主题用中灰），做未选轨道与滑块；
 * - 轨道、滑块与底色都保证有足够明度差，不是黑色也不低到看不见。
 *
 * 纯 Kotlin：不引用 `android.graphics` / androidx，JVM 单测能直接核对对比度。
 */
object SliderAccent {
    /** 浅色主题的强调绿：比纯绿沉一档，铺在白卡片上不刺眼。 */
    const val GREEN_LIGHT = 0xFF3FA34D.toInt()

    /** 深色主题的强调绿：亮一档，压在深卡片上仍然清楚。 */
    const val GREEN_DARK = 0xFF5BC46E.toInt()

    /** 浅色主题的灰：滑杆的已选段和滑块用它，压在绿轨道上仍能看出进度。 */
    const val TRACK_LIGHT = 0xFFE6E6EB.toInt()

    /** 深色主题的灰：比深卡片亮一档，压在绿轨道上仍能分辨。 */
    const val TRACK_DARK = 0xFF4A4A50.toInt()

    fun green(darkTheme: Boolean): Int = if (darkTheme) GREEN_DARK else GREEN_LIGHT

    fun track(darkTheme: Boolean): Int = if (darkTheme) TRACK_DARK else TRACK_LIGHT

    /**
     * 画在 [backgroundColor] 上的绿色：按底色明暗自动选深/亮一档。
     *
     * 悬浮面板与设置卡片都可能是浅色或深色，把手不读主题标记、只读它实际坐在什么颜色上，
     * 这样第三方主题也不会出现「深色面板配深绿看不见」。
     */
    fun greenOn(backgroundColor: Int): Int = green(isDark(backgroundColor))

    /** 底色是不是深色；忽略 alpha。 */
    fun isDark(backgroundColor: Int): Boolean = relativeLuminance(backgroundColor) < 0.5

    /** WCAG 相对亮度，供对比度计算与单测使用；忽略 alpha。 */
    fun relativeLuminance(color: Int): Double =
        0.2126 * channelLuminance((color shr 16) and 0xFF) +
            0.7152 * channelLuminance((color shr 8) and 0xFF) +
            0.0722 * channelLuminance(color and 0xFF)

    /** 两色的对比度（WCAG 公式）；前景带透明时先按 [background] 合成。 */
    fun contrastRatio(
        foreground: Int,
        background: Int,
    ): Double {
        val solid = compositeOver(foreground, background)
        val a = relativeLuminance(solid) + 0.05
        val b = relativeLuminance(background) + 0.05
        return if (a > b) a / b else b / a
    }

    /** 把带 alpha 的前景合成到不透明背景上，得到实际看到的颜色。 */
    fun compositeOver(
        foreground: Int,
        background: Int,
    ): Int {
        val alpha = ((foreground ushr 24) and 0xFF) / 255.0
        if (alpha >= 1.0) return foreground or 0xFF000000.toInt()
        fun mix(shift: Int): Int {
            val fg = (foreground shr shift) and 0xFF
            val bg = (background shr shift) and 0xFF
            return (fg * alpha + bg * (1 - alpha)).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    private fun channelLuminance(value: Int): Double {
        val s = value.coerceIn(0, 255) / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
}
