// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ui.settingskit

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import com.liyu.ime.R

/**
 * 「进阶功能」小绿芽标记。
 *
 * 输入页的「整句候选」「滑行输入」这类进阶项在开关左侧放一枚低饱和绿芽。它只是
 * 视觉标记：不参与点击、不改变行语义，读屏念作「进阶功能」。尺寸、间距和颜色
 * 集中在这里，页面不要再自行 new ImageView 或写死颜色。
 *
 * 尺寸从 17 dp 提到 21 dp：17 dp 在 1080p 上只有 51 像素，用户反馈「太细、看不清」。
 * 浅色卡片上用 [TINT]（比原来的 #6FA56F 深一档），深色卡片用 [TINT_DARK] 提亮，
 * 两种主题都保持低饱和绿，不变成荧光色。
 */
object SproutBadge {
    /** 与行文字大致等高，处于 20–22 dp 的参考区间。 */
    const val SIZE_DP = 21

    /** 与右侧开关的距离，处于 8–10 dp 的参考区间；尺寸变大后同步 +1 dp。 */
    const val GAP_DP = 10

    /** 浅色卡片上的低饱和绿：比 #6FA56F 深一档，白底对比度约 3.9:1。 */
    const val TINT = 0xFF4C8F58.toInt()

    /** 深色卡片上的同一抹绿：提亮后仍低饱和，压得住 #262628 的卡片底色。 */
    const val TINT_DARK = 0xFF8FC894.toInt()

    /**
     * 建一枚绿芽；[dark] 只决定颜色，尺寸与读屏文案两种主题一致。
     *
     * 调用方（[SettingsBuilder]）必须把它放进宽度为 [SIZE_DP] 的槽位，否则矢量图会
     * 按 FIT_CENTER 缩回原来的观感。
     */
    fun create(
        context: Context,
        dark: Boolean = false,
    ): ImageView =
        ImageView(context).apply {
            setImageResource(R.drawable.ic_sprout)
            imageTintList = ColorStateList.valueOf(if (dark) TINT_DARK else TINT)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = context.getString(R.string.advanced_feature)
            // 标记永远不接管触摸：点击属于整行开关。
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
}
