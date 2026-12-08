/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.settingskit

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar

/**
 * 预览条的播放契约。
 *
 * 卡片只认这四个动作，不关心预览画的是什么：页面销毁、窗口不可见、滑出屏幕都由实现方
 * 自己停表，卡片只在「换开关状态」和「从头重播」时通知它。键盘预览（
 * `SmartKeyboardPreview`）和以后新的演示视图都实现它。
 */
interface MotionPreview {
    /** 从头开始循环播放；未挂到窗口上时是空操作。 */
    fun startMotion()

    /** 停表并释放驱动；可以重复调用。 */
    fun stopMotion()

    /** 从第一帧重播；不改变当前要演示的效果。 */
    fun replayMotion()

    /**
     * 开关值变了：按新状态更新并重播，不需要重建整页。
     *
     * 默认空操作，方便只有静态画面的预览实现；键盘预览会把自己切成「开」或「关」的样子。
     */
    fun applySwitchState(enabled: Boolean) = Unit
}

/**
 * 「标题 + 一句人话说明 + 右侧开关」在上、循环动态预览在下的设置卡片，供微信输入法那种
 * 「开关有什么效果」的说明使用。
 *
 * 版式与 [SettingsBuilder] 的普通卡片一致（同一圆角、同一行高、同一开关），差别只在行下面
 * 多了一条预览：预览自己一圈接一圈地播，卡片不再配说明文字和重播按钮，视线不会被引到
 * 控件上。
 *
 * 使用约定：
 * - 一张卡片只放**一个**开关或一个滑杆，预览播放的就是这一项的效果；
 * - 预览按自身自然高度排版，宽度给满卡片，由实现方自己按宽高比缩放；[PREVIEW_HEIGHT_DP]
 *   只是最小高度下限，键盘示意图才不会被压扁；
 * - 动画的启停由预览自己负责（离屏、退到后台、页面重建都会停），卡片不持有定时器，
 *   因此 `render()` 重建页面不会叠加第二个动画器。
 */
internal class MotionSettingCard(
    private val builder: SettingsBuilder,
) {
    private val context: Context get() = builder.context

    private fun dp(value: Int): Int = builder.dp(value)

    /**
     * 带开关的动效卡片。
     *
     * [onToggle] 里写偏好；[preview] 自己决定演示什么。页面若在回调里重建（本仓库的设置页
     * 默认如此），预览会跟着重建；不重建时卡片也会让预览重播一次，开关的状态变化仍能看到。
     */
    fun addToggle(
        parent: LinearLayout?,
        title: String,
        summary: String,
        value: Boolean,
        badge: Boolean,
        preview: View,
        previewHeightDp: Int,
        onToggle: (Boolean) -> Unit,
    ): IosSwitchView {
        val card = builder.cardOf(parent)
        val row = builder.row(card, title, summary = summary)
        val player = preview as? MotionPreview
        val switch =
            builder.attachSwitch(row, title, value, badge) { checked ->
                onToggle(checked)
                // 预览就地切换「开/关」的表现并重播：开关不再要求页面整页重建。
                player?.applySwitchState(checked)
                player?.replayMotion()
            }
        card.addView(
            previewBlock(preview, previewHeightDp),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        player?.let(builder::registerMotionPreview)
        return switch
    }

    /**
     * 带滑杆的动效卡片：标题与当前值一行、说明一行、44 dp 滑杆一条、预览条一条。
     *
     * [onValueChanged] 在拖动过程中持续回调（只用来刷新预览，不要写盘），[onValueCommitted]
     * 在松手时回调一次（写偏好）。
     */
    fun addSlider(
        parent: LinearLayout?,
        title: String,
        summary: String,
        value: Int,
        min: Int,
        max: Int,
        step: Int,
        unitFormat: String?,
        preview: View,
        previewHeightDp: Int,
        onValueChanged: (Int) -> Unit,
        onValueCommitted: (Int) -> Unit,
    ): SeekBar {
        val card = builder.cardOf(parent)
        val row = builder.row(card, title, summary = summary)
        val valueView = builder.label(formatValue(value, unitFormat), 17f, builder.palette.muted)
        row.addView(valueView, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        // 行本身没有值文本语义，读屏直接念「标题，当前值」。
        row.contentDescription = "${title}，${formatValue(value, unitFormat)}"

        val safeStep = step.coerceAtLeast(1)
        val span = (max - min).coerceAtLeast(0)
        val bar =
            SeekBar(context).apply {
                SliderStyle.apply(this, builder.palette)
                this.max = span / safeStep
                progress = ((value.coerceIn(min, max) - min) / safeStep)
                contentDescription = "${title}，${formatValue(value, unitFormat)}"
                setPadding(dp(12), 0, dp(12), 0)
                setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(
                            seekBar: SeekBar?,
                            progress: Int,
                            fromUser: Boolean,
                        ) {
                            val actual = min + progress * safeStep
                            valueView.text = formatValue(actual, unitFormat)
                            // 读屏念出「标题，当前值」，滑杆本身也有同样的描述。
                            val described = "${title}，${formatValue(actual, unitFormat)}"
                            row.contentDescription = described
                            seekBar?.contentDescription = described
                            onValueChanged(actual)
                        }

                        override fun onStartTrackingTouch(seekBar: SeekBar?) {}

                        override fun onStopTrackingTouch(seekBar: SeekBar?) {
                            onValueCommitted(min + progress * safeStep)
                        }
                    },
                )
            }
        card.addView(
            bar,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(SliderStyle.TOUCH_TARGET_DP)),
        )
        card.addView(
            previewBlock(preview, previewHeightDp),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        return bar
    }

    /**
     * 预览条本体：只有预览视图，直接填满卡片下半。
     *
     * 高度交给预览自己量（宽度给满卡片），[PREVIEW_HEIGHT_DP] 只作为容器的最小高度兜底。
     * 之前写死 150 dp 会把按 384 设计宽度等比缩放的键盘示意图压扁，用户看到的就是
     * 「预览偏矮、按键窄、行重叠」。
     */
    private fun previewBlock(
        preview: View,
        heightDp: Int,
    ): LinearLayout {
        val minimumHeight = dp(if (heightDp <= 0) PREVIEW_HEIGHT_DP else heightDp)
        val block =
            PreviewBlockLayout(context, minimumHeight).apply {
                orientation = LinearLayout.VERTICAL
                // 与上方行同一左右留白，预览自身带圆角，不再额外加底色。
                setPadding(dp(10), 0, dp(10), dp(6))
            }
        preview.isFocusable = false
        // 认识 minimumHeight 的控件（TextView 一类）也拿同一档下限。
        preview.minimumHeight = minimumHeight
        block.addView(
            preview,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        return block
    }

    private fun formatValue(
        value: Int,
        unitFormat: String?,
    ): String = if (unitFormat == null) value.toString() else String.format(unitFormat, value)

    companion object {
        /**
         * 预览的最小高度。
         *
         * 预览本身按自然高度排版（键盘示意图以 384 设计宽度等比缩放），这里只兜底：208 dp
         * 放得下候选行和四排键，再矮就会显得局促。
         */
        const val PREVIEW_HEIGHT_DP = 208
    }
}

/**
 * 预览容器：量出的高度不低于构造时给的下限。
 *
 * 预览改成按自然高度排版后，某个实现万一量出 0 高，卡片也不会塌成一条线——容器自己撑到
 * 下限，最差也只是留一块空白。父容器是滚动列，不受 AT_MOST 限制影响。
 */
private class PreviewBlockLayout(
    context: Context,
    private val minimumHeightPx: Int,
) : LinearLayout(context) {
    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (measuredHeight < minimumHeightPx) setMeasuredDimension(measuredWidth, minimumHeightPx)
    }
}
