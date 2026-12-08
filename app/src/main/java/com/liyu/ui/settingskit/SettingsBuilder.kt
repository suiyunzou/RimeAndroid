/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.settingskit

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.ColorInt
import com.liyu.ime.R

/**
 * Builds the grouped "iOS settings" list used by the reference pages out of raw [LinearLayout]s.
 *
 * ```kotlin
 * val builder = SettingsBuilder(context, dark = true)
 * scrollView.addView(builder.body)
 * builder.section("实验性功能")
 * val card = builder.group()
 * builder.toggle(card, "滑行输入", glide.enabled) { glide.enabled = it }
 * builder.row(card, "拨动输入", "上拨") { open("keys") }
 * builder.segments(listOf("关闭", "上拨", "下拨"), 0) { choose(it) }
 * builder.note("预览随显示设置即时更新。")
 * ```
 *
 * [parent] arguments may be `null`; the builder then uses the most recently created [group],
 * which keeps page code short when a card is filled sequentially.
 */
class SettingsBuilder(
    context: Context,
    dark: Boolean,
) {
    val palette: Palette = Palette.of(dark)

    internal val context: Context = context

    /** Vertical container the page is appended to; host it in a `ScrollView`. */
    val body: LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipToPadding = false
            setBackgroundColor(palette.background)
        }

    /** Last card created by the builder, used when a call omits its parent. */
    var lastGroup: LinearLayout? = null
        private set

    /** 本页所有循环预览；只用于页面暂停时统一停表，不参与排版。 */
    private val motionPreviews = mutableListOf<MotionPreview>()

    internal fun dp(value: Int): Int = SettingsPalette.dp(context, value)

    internal fun rounded(
        color: Int,
        radiusDp: Int = SettingsPalette.RADIUS_GROUP,
    ): GradientDrawable = SettingsKitDrawables.rounded(context, color, radiusDp)

    internal fun pressedBackground(
        color: Int? = null,
        radiusDp: Int = SettingsPalette.RADIUS_GROUP,
    ): StateListDrawable = StateListDrawable().apply {
        // A maskless ripple escapes the tapped row and paints a large circle over
        // the entire group. A bounded row highlight also clears immediately on return.
        val pressed = (0x14000000 or (palette.ink and 0x00FFFFFF))
        addState(intArrayOf(android.R.attr.state_pressed), rounded(pressed, radiusDp))
        addState(intArrayOf(android.R.attr.state_focused), rounded(pressed, radiusDp))
        addState(intArrayOf(), rounded(color ?: Color.TRANSPARENT, radiusDp))
    }

    internal fun label(
        value: String,
        size: Float,
        color: Int,
    ): TextView =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER_VERTICAL
        }

    /** Blank vertical gap between cards; defaults to 16 dp. */
    fun space(heightDp: Int = 16): SettingsBuilder {
        body.addView(
            View(context),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp)),
        )
        return this
    }

    /** Light grey group caption, e.g. `section("实验性功能")`. */
    fun section(title: String): TextView {
        val caption =
            label(title, 15f, palette.muted).apply {
                setPadding(dp(16), dp(8), 0, dp(8))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }
        body.addView(caption)
        return caption
    }

    /** White (or #262628 in dark) rounded card holding rows, toggles and segments. */
    fun group(): LinearLayout {
        val card =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(palette.group)
                clipToOutline = true
            }
        body.addView(
            card,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        lastGroup = card
        return card
    }

    internal fun cardOf(parent: LinearLayout?): LinearLayout = parent ?: lastGroup ?: group()

    /**
     * Plain row: `title` on the left, optional muted `value` on the right and a ` ›` chevron
     * when [onClick] is provided. With a [summary] the title is followed by a muted second line
     * and the row grows past its 54 dp baseline, which is how the launcher home keeps the short
     * explanations of the old preference list without dropping back to that look.
     */
    fun row(
        parent: LinearLayout?,
        title: String,
        value: String = "",
        summary: String? = null,
        onClick: (() -> Unit)? = null,
    ): LinearLayout = attachRow(parent, title, value, summary, onClick, titleAccessory = null)

    /**
     * Row that keeps one short state on the line and moves the whole data set into a dialog.
     *
     * The ⓘ is a real button with its own accessibility label; tapping anywhere on the row does
     * the same thing, so the details are never hidden behind a 15 dp target.
     */
    fun infoRow(
        parent: LinearLayout?,
        title: String,
        value: String = "",
        summary: String? = null,
        onInfo: () -> Unit,
    ): LinearLayout {
        val row = attachRow(parent, title, value, summary, onClick = null, titleAccessory = null)
        row.addView(infoBadge(onInfo), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(4) })
        row.isClickable = true
        row.isFocusable = true
        row.background = pressedBackground()
        row.setOnClickListener { onInfo() }
        return row
    }

    /**
     * Row carrying the green sprout that marks an experimental feature.
     *
     * The icon is only a visual marker: every experimental row must still say what it is in its
     * own text, which is why [summary] is normally the place for the short caveat.
     */
    fun experimentalRow(
        parent: LinearLayout?,
        title: String,
        value: String = "",
        summary: String? = null,
        onInfo: (() -> Unit)? = null,
        onClick: (() -> Unit)? = null,
    ): LinearLayout {
        val row = attachRow(parent, title, value, summary, onClick, sproutBadge())
        onInfo?.let { row.addView(infoBadge(it), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(4) }) }
        if (onClick == null && onInfo != null) {
            row.isClickable = true
            row.isFocusable = true
            row.background = pressedBackground()
            row.setOnClickListener { onInfo() }
        }
        return row
    }

    /** The shared 进阶功能 sprout; every row that shows one uses the same size and colour. */
    private fun sproutBadge(): ImageView = SproutBadge.create(context, palette.dark)

    private fun infoBadge(onInfo: () -> Unit): TextView =
        label("ⓘ", 17f, palette.muted).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(2), dp(4))
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.view_details)
            setOnClickListener { onInfo() }
        }

    private fun attachRow(
        parent: LinearLayout?,
        title: String,
        value: String,
        summary: String?,
        onClick: (() -> Unit)?,
        titleAccessory: View?,
    ): LinearLayout {
        val card = cardOf(parent)
        val visual = SettingsKitState.RowVisual.of(value, onClick != null)
        val row =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), if (summary == null) 0 else dp(9), dp(14), if (summary == null) 0 else dp(9))
                contentDescription = SettingsKitState.rowDescription(title, value)
                if (visual.tappable) {
                    isClickable = true
                    isFocusable = true
                    background = pressedBackground()
                    setOnClickListener { onClick?.invoke() }
                }
            }
        // The title line never wraps; an accessory (sprout) sits right after the title text.
        val titleLine =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val titleView =
                    label(title, 18f, palette.ink).apply {
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                if (titleAccessory == null) {
                    // Alone on the line: fill the space so the row keeps its left alignment.
                    addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                } else {
                    // Shrink first, so a long title cannot push the marker off the row.
                    addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(titleAccessory, LinearLayout.LayoutParams(dp(SproutBadge.SIZE_DP), dp(SproutBadge.SIZE_DP)).apply { leftMargin = dp(7) })
                }
            }
        if (summary == null) {
            row.addView(
                titleLine,
                LinearLayout.LayoutParams(0, dp(SettingsPalette.ROW_HEIGHT_DP), 1f),
            )
        } else {
            val texts =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                }
            texts.addView(titleLine, LinearLayout.LayoutParams(-1, -2))
            texts.addView(
                label(summary, 13f, palette.muted).apply { setPadding(0, dp(3), 0, 0) },
            )
            row.addView(
                texts,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
        }
        if (visual.hasValue) {
            row.addView(
                label(value, 17f, palette.muted),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    if (summary == null) dp(SettingsPalette.ROW_HEIGHT_DP) else LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        if (visual.hasChevron) {
            row.addView(
                label(" ›", 24f, palette.chevron).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END },
                LinearLayout.LayoutParams(
                    dp(19),
                    if (summary == null) dp(SettingsPalette.ROW_HEIGHT_DP) else LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        card.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                if (summary == null) dp(SettingsPalette.ROW_HEIGHT_DP) else LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        return row
    }

    /** Row with a trailing [IosSwitchView]; tapping anywhere on the row toggles the switch. */
    fun toggle(
        parent: LinearLayout?,
        title: String,
        value: Boolean,
        summary: String? = null,
        badge: Boolean = false,
        action: (Boolean) -> Unit,
    ): IosSwitchView {
        val row = row(parent, title, summary = summary)
        return attachSwitch(row, title, value, badge, action)
    }

    /**
     * Adds the switch (and its optional sprout) to an existing row and wires the row tap.
     *
     * Split out of [toggle] so the motion cards in [MotionSettingCard] use the exact same
     * metrics, badge spacing and accessibility contract instead of a second copy.
     */
    internal fun attachSwitch(
        row: LinearLayout,
        title: String,
        value: Boolean,
        badge: Boolean,
        action: (Boolean) -> Unit,
    ): IosSwitchView {
        val switch =
            IosSwitchView(context).apply {
                applyPalette(palette)
                setLabel(title)
                isChecked = value
                setOnCheckedChangeListener { checked -> action(checked) }
            }
        if (badge) {
            // Same sprout as [experimentalRow]; keeps one visual language for advanced rows.
            // The 9 dp right margin already separates it from the switch, so the switch
            // itself drops its usual 8 dp lead-in and the two never add up.
            row.addView(
                sproutBadge(),
                LinearLayout.LayoutParams(dp(SproutBadge.SIZE_DP), dp(SproutBadge.SIZE_DP)).apply {
                    rightMargin = dp(SproutBadge.GAP_DP)
                },
            )
        }
        row.addView(
            switch,
            LinearLayout.LayoutParams(
                dp(SettingsPalette.SWITCH_WIDTH_DP),
                dp(SettingsPalette.SWITCH_HEIGHT_DP),
            ).apply { leftMargin = if (badge) 0 else dp(8) },
        )
        row.isClickable = true
        row.isFocusable = true
        // 禁用态的开关不能被行点击翻转；与 performClick 的 isEnabled 检查保持一致。
        row.setOnClickListener { if (switch.isEnabled) switch.toggle() }
        return switch
    }

    /**
     * 「说明 + 开关 + 循环动态预览」卡片，微信输入法那种让用户先看见效果的写法。
     *
     * 一张卡片只放一个开关，预览播放的就是打开/关闭这一项之后的差别；预览自己循环播放，
     * 卡片不提供重播按钮。页面重建时预览随视图销毁停表，不会叠加第二个动画器。
     *
     * [previewHeightDp] 只是预览的最小高度：实际高度按预览自己量出来（键盘示意图以 384
     * 设计宽度等比缩放），写死的高度会把示意图压扁。
     *
     * ```kotlin
     * builder.motionCard(
     *     title = "滑行输入",
     *     summary = "按住手指划过一个词的字母，抬手直接上词。",
     *     value = glide.enabled,
     *     badge = true,
     *     preview = motionPreview(MotionDemo.GLIDE, glide.enabled),
     * ) { glide.enabled = it; render() }
     * ```
     */
    fun motionCard(
        title: String,
        summary: String,
        value: Boolean,
        badge: Boolean = false,
        preview: View,
        previewHeightDp: Int = MotionSettingCard.PREVIEW_HEIGHT_DP,
        parent: LinearLayout? = null,
        onToggle: (Boolean) -> Unit,
    ): IosSwitchView =
        MotionSettingCard(this).addToggle(
            // 动效卡片永远独占一张卡：行和预览条属于同一个设置，不能并到上一张卡片里
            // （`cardOf(null)` 会复用 `lastGroup`，这里必须自己建卡）。
            parent = parent ?: group(),
            title = title,
            summary = summary,
            value = value,
            badge = badge,
            preview = preview,
            previewHeightDp = previewHeightDp,
            onToggle = onToggle,
        )

    /**
     * 带滑杆的动效卡片：标题与当前值、说明、44 dp 滑杆、下方一条预览。
     *
     * [onValueChanged] 在拖动过程中持续回调，只用于刷新预览；[onValueCommitted] 在松手时
     * 回调一次，用来写偏好。
     */
    fun sliderCard(
        title: String,
        summary: String,
        value: Int,
        min: Int,
        max: Int,
        step: Int = 1,
        unitFormat: String? = null,
        preview: View,
        previewHeightDp: Int = MotionSettingCard.PREVIEW_HEIGHT_DP,
        parent: LinearLayout? = null,
        onValueChanged: (Int) -> Unit = {},
        onValueCommitted: (Int) -> Unit = {},
    ): SeekBar =
        MotionSettingCard(this).addSlider(
            parent = parent ?: group(),
            title = title,
            summary = summary,
            value = value,
            min = min,
            max = max,
            step = step,
            unitFormat = unitFormat,
            preview = preview,
            previewHeightDp = previewHeightDp,
            onValueChanged = onValueChanged,
            onValueCommitted = onValueCommitted,
        )

    /** 记住本页所有能播放的预览，供页面 `onPause` 统一停表（离屏另有预览自己的保护）。 */
    internal fun registerMotionPreview(preview: MotionPreview) {
        if (motionPreviews.none { it === preview }) motionPreviews.add(preview)
    }

    /** 页面不可见时停掉所有预览动画，回到前台后由重建的页面重新开始。 */
    fun stopMotionPreviews() {
        motionPreviews.forEach { runCatching { it.stopMotion() } }
    }

    /** Full-width rounded action button, used by list pages such as 本地规则. */
    fun button(
        text: String,
        onClick: () -> Unit,
    ): TextView {
        val button =
            label(text, 17f, 0xFFFFFFFF.toInt()).apply {
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = text
                background = rounded(SettingsPalette.SWITCH_ON_COLOR, SettingsPalette.RADIUS_PILL)
                setOnClickListener { onClick() }
            }
        body.addView(
            button,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply {
                topMargin = dp(4)
                bottomMargin = dp(8)
            },
        )
        return button
    }

    /** Pill segmented control; [selected] is clamped and selecting a segment calls [onSelect]. */
    fun segments(
        labels: List<String>,
        selected: Int,
        onSelect: (Int) -> Unit,
    ): LinearLayout {
        val control = segmentsView(labels, selected, onSelect)
        body.addView(
            control,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)),
        )
        return control
    }

    /**
     * Builds the same segmented control without attaching it, so a page can place it inside a
     * card or beside other content. [segments] is the `body`-attached shortcut.
     *
     * This exists because [segments] used to attach the control immediately; pages that then
     * called `card.addView(segments(...))` crashed on device with
     * "The specified child already has a parent".
     */
    fun segmentsView(
        labels: List<String>,
        selected: Int,
        onSelect: (Int) -> Unit,
    ): LinearLayout {
        val index = SettingsKitState.selectedSegment(labels, selected)
        val control =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(palette.track, SettingsPalette.RADIUS_PILL)
                setPadding(dp(3), dp(3), dp(3), dp(3))
                contentDescription = SettingsKitState.segmentsDescription(labels, index)
            }
        labels.forEachIndexed { i, segmentLabel ->
            val chosen = i == index
            val item =
                label(segmentLabel, 14f, if (chosen) palette.ink else palette.muted).apply {
                    gravity = Gravity.CENTER
                    isClickable = true
                    isFocusable = true
                    contentDescription =
                        if (chosen) "$segmentLabel，已选中" else segmentLabel
                    background = if (chosen) rounded(palette.selected, SettingsPalette.RADIUS_SEGMENT) else null
                    if (chosen) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                    setOnClickListener { onSelect(i) }
                }
            control.addView(item, LinearLayout.LayoutParams(0, dp(30), 1f))
        }
        return control
    }

    /** Small muted footnote under a card. */
    fun note(text: String): TextView {
        val footnote =
            label(text, 12f, palette.note).apply {
                setPadding(dp(14), 0, dp(10), 0)
                gravity = Gravity.START
            }
        body.addView(footnote)
        return footnote
    }

    /** Row whose trailing widget is supplied by the caller (e.g. an inline segmented control). */
    fun rowWithControl(
        parent: LinearLayout?,
        title: String,
        control: View,
        onClick: (() -> Unit)? = null,
    ): LinearLayout {
        val card = cardOf(parent)
        val row =
            LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(14), 0)
                contentDescription = title
                if (onClick != null) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onClick() }
                }
            }
        row.addView(
            label(title, 18f, palette.ink),
            LinearLayout.LayoutParams(0, dp(SettingsPalette.ROW_HEIGHT_DP), 1f),
        )
        row.addView(control)
        card.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(SettingsPalette.ROW_HEIGHT_DP),
            ),
        )
        return row
    }

    companion object {
        /** Section caption colour of [dark] pages; exposed so callers can tint custom captions. */
        @ColorInt
        fun sectionColor(dark: Boolean): Int = Palette.of(dark).muted
    }
}
