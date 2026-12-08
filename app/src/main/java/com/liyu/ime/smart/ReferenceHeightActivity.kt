package com.liyu.ime.smart

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.liyu.data.prefs.AppPrefs
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsDialogs
import com.liyu.ui.settingskit.SettingsKitActivity
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.util.SliderAccent
import java.util.Locale

/**
 * 「全键盘布局」编辑器：字母区高度 + 真实生效的全键盘布局项。
 *
 * 高度属于字母区；数字、符号和表情页同步适应，底部工具栏保持原尺寸。高度读写
 * [SmartInputPrefs.referenceKeyboardHeight]，上下限就是 [SmartInputPrefs.MIN_REFERENCE_KEYBOARD_HEIGHT]
 * 与 [SmartInputPrefs.MAX_REFERENCE_KEYBOARD_HEIGHT]（144–320 dp）：拖动、− / + 步进与三档预设
 * 全部夹在这个范围，不会出现无限调高或调低。
 *
 * 「显示 → 键盘高度」和「键盘布局 → 全键盘」两个入口都进这一页，标题统一为「全键盘布局」。
 */
class ReferenceHeightActivity : SettingsKitActivity() {
    private val prefs by lazy { SmartInputPrefs(this) }
    private val keyboardPrefs by lazy { AppPrefs.defaultInstance().keyboard }
    private lateinit var preview: SmartKeyboardPreview
    private lateinit var valueLabel: TextView
    private var presetControl: LinearLayout? = null
    private var previewModeControl: LinearLayout? = null
    private val presetLabels = listOf("紧凑", "标准", "加高")
    // Bodies that render 42 / 46 / 52 dp keycap faces at the current 7 dp row gap.
    private val presetHeights = listOf(200, ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT, 230)
    private val previewModes = listOf("字母页", "数字页")

    /**
     * 本页正在编辑的高度（dp，含动作行）。
     *
     * 首帧（[heightLoaded] 为 `false`）从偏好读入，之后页内以它为准：拖动起点、数值标签
     * 和三档预设选中态都读它，不在手势中回读偏好，所以一次拖动不会中途跳动。
     */
    private var bodyHeight = ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT
    private var heightLoaded = false

    /** 顶部预览画哪一页：`false` 字母页，`true` 数字页（按当前 [SmartInputPrefs.numberPageStyle] 画）。 */
    private var numberPagePreview = false

    override fun pageTitle(): String = "全键盘布局"

    @Suppress("ClickableViewAccessibility")
    override fun buildPage(builder: SettingsBuilder) {
        if (!heightLoaded) {
            bodyHeight = prefs.referenceKeyboardHeight
            heightLoaded = true
        }
        builder.space(7)
        val card = builder.group()
        // 拖动手柄：绿色圆点（圆角而非矩形），按住并上下拖动调整字母区高度。
        // 与设置页滑杆、横屏悬浮面板上沿的把手同一套「绿色强调」观感。
        val handle =
            FrameLayout(this).apply {
                contentDescription = "拖动调整键盘高度"
                isClickable = true
            }
        handle.addView(
            View(this).apply { background = dot() },
            FrameLayout.LayoutParams(dp(HANDLE_DIAMETER_DP), dp(HANDLE_DIAMETER_DP), Gravity.CENTER),
        )
        card.addView(handle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)))
        preview =
            SmartKeyboardPreview(this).apply {
                dark = palette.dark
                showGestureHints = false
                // 这一页只编辑 26 键：即使当前生效的布局是九宫格，预览也按全键盘画。
                layoutOverride = "qwerty"
                // 真实键盘的总高包含底部工具栏；预览跟随「显示底部功能栏」偏好（State 快照）。
                showBottomBar = true
                keyboardBodyHeight = bodyHeight
                numberPage = if (numberPagePreview) prefs.numberPageStyle else null
                isClickable = false
            }
        card.addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        // 预览形态：字母页 / 数字页。数字页按当前形态画，拖动高度时两页一起变，
        // 不用回键盘就能看出「数字、符号和表情页同步适应」。
        val modeControl =
            builder.segmentsView(previewModes, if (numberPagePreview) 1 else 0) { index ->
                showPreviewPage(index == 1)
            }
        previewModeControl = modeControl
        card.addView(
            modeControl,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)).apply { setMargins(dp(12), dp(10), dp(12), 0) },
        )
        var downY = 0f
        var startHeight = bodyHeight
        handle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    startHeight = bodyHeight
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                }

                MotionEvent.ACTION_MOVE ->
                    update((startHeight + (downY - event.rawY) / resources.displayMetrics.density).toInt(), false)

                MotionEvent.ACTION_UP -> {
                    update(bodyHeight, true)
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    view.performClick()
                }

                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    update(startHeight, false)
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            true
        }

        // 数值行与步进器
        val valueRow =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(10), 0)
            }
        valueLabel =
            TextView(this).apply {
                textSize = 17f
                setTextColor(palette.ink)
                gravity = Gravity.CENTER_VERTICAL
                includeFontPadding = false
            }
        valueRow.addView(valueLabel, LinearLayout.LayoutParams(0, dp(52), 1f))
        val stepper =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = rounded(palette.track, 18)
                gravity = Gravity.CENTER_VERTICAL
            }
        listOf("−" to -STEP_DP, "+" to STEP_DP).forEach { (name, delta) ->
            stepper.addView(
                TextView(this).apply {
                    text = name
                    textSize = 25f
                    setTextColor(palette.ink)
                    gravity = Gravity.CENTER
                    contentDescription = if (delta < 0) "降低键盘高度" else "增加键盘高度"
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { update(bodyHeight + delta, true) }
                },
                LinearLayout.LayoutParams(dp(42), dp(34)),
            )
        }
        valueRow.addView(stepper, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)))
        card.addView(valueRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))

        builder.space(12)
        builder.section("键盘高度")
        presetControl =
            builder.segments(presetLabels, presetHeights.indexOf(bodyHeight)) { index ->
                update(presetHeights[index], true)
            }

        builder.space(12)
        builder.section("按键布局")
        val layout = builder.group()
        builder.row(layout, "数字页形态", numberPageLabel(), summary = "只影响 123 数字页") { chooseNumberPageStyle() }
        builder.toggle(
            layout,
            "显示底部功能栏",
            keyboardPrefs.showFooterBar.getValue(),
            summary = "收起后键盘变矮",
        ) { checked ->
            // 与设置页「显示底部功能栏」同一个偏好（AppPrefs.keyboard.showFooterBar）：写盘后
            // 立刻换预览的偏好快照，预览的 showBottomBar 随之变化，整页不重建。
            keyboardPrefs.showFooterBar.setValue(checked)
            preview.applyState(SmartKeyboardPreview.State.fromPrefs())
        }
        builder.row(layout, "恢复全键盘默认布局", "恢复") { confirmResetLayout() }
        update(bodyHeight, false)
    }

    /**
     * 写入并显示一个高度。
     *
     * 任何来源（拖动、− / +、预设）都先夹到
     * [SmartInputPrefs.MIN_REFERENCE_KEYBOARD_HEIGHT]–[SmartInputPrefs.MAX_REFERENCE_KEYBOARD_HEIGHT]，
     * 所以到达边界后再拖动或连点只会停在边界。
     */
    private fun update(
        height: Int,
        save: Boolean,
    ) {
        val value =
            height.coerceIn(
                SmartInputPrefs.MIN_REFERENCE_KEYBOARD_HEIGHT,
                SmartInputPrefs.MAX_REFERENCE_KEYBOARD_HEIGHT,
            )
        bodyHeight = value
        if (save) prefs.referenceKeyboardHeight = value
        preview.keyboardBodyHeight = value
        valueLabel.text = String.format(Locale.getDefault(), "键盘高度  %d dp", value)
        paintSegments(presetControl, presetLabels, presetHeights.indexOf(value))
    }

    /** 切换预览页：只换预览画的页并给分段控件重新着色，不重建整页。 */
    private fun showPreviewPage(numberPage: Boolean) {
        numberPagePreview = numberPage
        preview.numberPage = if (numberPage) prefs.numberPageStyle else null
        paintSegments(previewModeControl, previewModes, if (numberPage) 1 else 0)
    }

    /** 数字页形态：与设置页「全键盘 123」同一个偏好，读写 [SmartInputPrefs.numberPageStyle]。 */
    private fun chooseNumberPageStyle() {
        val current = if (prefs.numberPageStyle == NumberPageLayout.STYLE_T9) 0 else 1
        SettingsDialogs.choose(this, "数字页形态", listOf(NUMBER_PAGE_T9, NUMBER_PAGE_ROW), current) { index ->
            prefs.numberPageStyle = if (index == 0) NumberPageLayout.STYLE_T9 else NumberPageLayout.STYLE_ROW
            // 行摘要和（数字页预览中的）画面都要跟着换：本页重建一次，滚动位置由 rerender 保留。
            rerender()
        }
    }

    /**
     * 恢复默认：高度回到 [ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT]，
     * 数字页形态回到 [NumberPageLayout.DEFAULT_STYLE]。
     */
    private fun confirmResetLayout() {
        SettingsDialogs.confirm(
            this,
            "恢复全键盘默认布局？",
            "高度回到 ${ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT} dp，数字页形态回到「" +
                "${numberPageLabel(NumberPageLayout.DEFAULT_STYLE)}」。九宫格键盘的设置不变。",
            "恢复",
        ) {
            prefs.referenceKeyboardHeight = ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT
            prefs.numberPageStyle = NumberPageLayout.DEFAULT_STYLE
            // 页内的高度以本字段为准，重建后仍显示刚恢复的标准值。
            bodyHeight = ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT
            rerender()
        }
    }

    /** 数字页形态的显示名：只认 [NumberPageLayout.STYLE_T9]，其余都是横排页（与偏好读取同一判定）。 */
    private fun numberPageLabel(style: String = prefs.numberPageStyle): String =
        if (style == NumberPageLayout.STYLE_T9) NUMBER_PAGE_T9 else NUMBER_PAGE_ROW

    /** 分段控件按当前选择就地重新着色：整页重建会打断拖动，所以只改视图（预设与预览形态共用）。 */
    private fun paintSegments(
        control: LinearLayout?,
        labels: List<String>,
        selected: Int,
    ) {
        control ?: return
        control.background = rounded(palette.track, SettingsPalette.RADIUS_PILL)
        labels.forEachIndexed { index, name ->
            val item = control.getChildAt(index) as? TextView ?: return@forEachIndexed
            val chosen = index == selected
            item.setTextColor(if (chosen) palette.ink else palette.muted)
            item.background = if (chosen) rounded(palette.selected, SettingsPalette.RADIUS_SEGMENT) else null
            item.setTypeface(Typeface.DEFAULT, if (chosen) Typeface.BOLD else Typeface.NORMAL)
            item.contentDescription = if (chosen) "$name，已选中" else name
            item.isSelected = chosen
        }
    }

    private fun rounded(
        color: Int,
        radiusDp: Int,
    ): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    /**
     * 圆点把手：与横屏悬浮面板上沿、设置页滑杆同一套「绿色强调」观感。
     *
     * 绿色按卡片底色自动选深浅档：浅色卡片用 #3FA34D，深色卡片用亮一档的绿，两种主题下
     * 都一眼可见，也不再是灰色或黑色。
     */
    private fun dot(): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(SliderAccent.greenOn(palette.group))
        }

    private companion object {
        /** 圆点直径（dp）：小圆点，比原来的 38×4dp 胶囊更容易被认为是「可拖的点」。 */
        const val HANDLE_DIAMETER_DP = 10

        /** − / + 每一步的高度（dp）。 */
        const val STEP_DP = 4

        /** 数字页形态的两个选项文字（与设置页「全键盘 123」的两档同名）。 */
        const val NUMBER_PAGE_T9 = "九宫格面板"
        const val NUMBER_PAGE_ROW = "横排数字页"
    }
}
