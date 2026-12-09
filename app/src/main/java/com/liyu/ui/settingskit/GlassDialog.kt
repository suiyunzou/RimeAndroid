/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.settingskit

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.liyu.data.prefs.AppPrefs

/**
 * 设置弹窗的实色卡片与共用按钮。卡片外可点按关闭，背景页面只加浅色遮罩。
 */
class GlassDialog(
    context: Context,
    private val dark: Boolean,
) : Dialog(context, if (dark) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert) {
    internal val palette = Palette.of(dark)
    private val actionColor = if (dark) 0xFF55DC7D.toInt() else 0xFF30D958.toInt()
    private val secondaryColor = if (dark) 0xFFB4B4BA.toInt() else 0xFF5F6067.toInt()
    private val density = context.resources.displayMetrics.density
    private val card =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(16))
        }

    init {
        window?.let { configure(it) }
        super.setContentView(card)
        setCanceledOnTouchOutside(true)
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun configure(window: Window) {
        window.requestFeature(Window.FEATURE_NO_TITLE)
        window.setBackgroundDrawable(cardBackground())
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(if (dark) .22f else .16f)
        val width = (context.resources.displayMetrics.widthPixels - dp(36)).coerceIn(dp(160), dp(480))
        window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
    }

    private fun cardBackground(): GradientDrawable =
        GradientDrawable().apply {
            setColor(palette.group)
            cornerRadius = dp(24).toFloat()
            setStroke(
                dp(1),
                if (dark) 0x2EFFFFFF.toInt() else 0x26000000.toInt(),
            )
        }

    fun title(text: CharSequence): TextView {
        val view =
            TextView(context).apply {
                this.text = text
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.ink)
            }
        card.addView(
            view,
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) },
        )
        return view
    }

    fun message(text: CharSequence): TextView {
        val view =
            TextView(context).apply {
                this.text = text
                textSize = 15f
                setTextColor(secondaryColor)
            }
        card.addView(
            view,
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) },
        )
        return view
    }

    /** 主内容区；单选列表、输入框、滑杆都通过它放进卡片。 */
    fun content(content: LinearLayout.() -> Unit): LinearLayout {
        val area =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                content()
            }
        card.addView(area, LinearLayout.LayoutParams(-1, -2))
        return area
    }

    /** 底部按钮行：先 cancel 再 neutral 再 positive，主按钮为绿色胶囊。 */
    class Buttons internal constructor(val cancel: TextView?, val positive: TextView?)

    fun buttons(
        cancelLabel: String? = null,
        neutralLabel: String? = null,
        positiveLabel: String? = null,
        onCancel: (() -> Unit)? = null,
        onNeutral: (() -> Unit)? = null,
        validatePositive: (() -> Boolean)? = null,
        dismissOnPositive: Boolean = true,
        onPositive: (() -> Unit)? = null,
    ): Buttons {
        val row = LinearLayout(context).apply { gravity = Gravity.END }
        val cancel = cancelLabel?.let { label ->
            textButton(label, secondaryColor) {
                dismiss()
                onCancel?.invoke()
            }.also(row::addView)
        }
        neutralLabel?.let { label ->
            row.addView(
                textButton(label, palette.ink) {
                    dismiss()
                    onNeutral?.invoke()
                },
            )
        }
        val positive = positiveLabel?.let { label ->
            val pill =
                TextView(context).apply {
                    this.text = label
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(if (dark) 0xFF102515.toInt() else 0xFFFFFFFF.toInt())
                    setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
                    minimumHeight = dp(44)
                    isClickable = true
                    isFocusable = true
                    background =
                        RippleDrawable(
                            ColorStateList.valueOf(if (dark) 0x22102515 else 0x30FFFFFF),
                            SettingsKitDrawables.rounded(context, actionColor, 22),
                            null,
                        )
                    setOnClickListener {
                        if (validatePositive?.invoke() != false) {
                            if (dismissOnPositive) dismiss()
                            onPositive?.invoke()
                        }
                    }
                }
            row.addView(
                pill,
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) },
            )
            pill
        }
        card.addView(
            row,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) },
        )
        return Buttons(cancel, positive)
    }

    private fun textButton(
        label: String,
        color: Int,
        onClick: () -> Unit,
    ): TextView =
        TextView(context).apply {
            text = label
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(color)
            setPadding(dp(6), dp(10), dp(6), dp(10))
            setOnClickListener { onClick() }
        }

    /**
     * 单选行：文案居中，选中时在文案后面跟一个 ✓，整行可点。
     *
     * 不再用左侧的 ◉/○ 圆点：圆点把文案挤到右边，弹窗里一行行看着是「没对齐」。现在文字
     * 和 ✓ 是同一段居中文本，未选中就只有文字；读屏念「标签，已选中」或「标签」。
     */
    fun choiceRow(
        label: CharSequence,
        selected: Boolean,
        onSelect: () -> Unit,
    ): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = if (selected) "$label，已选中" else label
            setOnClickListener { onSelect() }
            addView(
                TextView(context).apply {
                    // 文字与对钩同一段文本，整段居中，✓ 自然跟在文字后面。
                    text = if (selected) "$label  ✓" else label
                    textSize = 16f
                    gravity = Gravity.CENTER
                    setTextColor(palette.ink)
                    if (selected) typeface = Typeface.DEFAULT_BOLD
                },
                LinearLayout.LayoutParams(0, -2, 1f),
            )
        }

    companion object {
        /** 建立并展示设置弹窗；[build] 在显示前配置标题、内容与按钮。 */
        fun show(
            context: Context,
            build: GlassDialog.() -> Unit,
        ) {
            val dark = when (AppPrefs.defaultInstance().advanced.uiMode.getValue()) {
                AppPrefs.Advanced.UiMode.DARK -> true
                AppPrefs.Advanced.UiMode.LIGHT -> false
                else -> SettingsPalette.isNightMode(context)
            }
            GlassDialog(context, dark).apply(build).show()
        }

        /** 信息提示。 */
        fun info(
            context: Context,
            title: String,
            message: String,
        ) = show(context) {
            title(title)
            message(message)
            buttons(positiveLabel = "好")
        }

        /** 操作确认。 */
        fun confirm(
            context: Context,
            title: String,
            message: String,
            positive: String,
            onConfirm: () -> Unit,
        ) = show(context) {
            title(title)
            message(message)
            buttons(cancelLabel = "取消", positiveLabel = positive, onPositive = onConfirm)
        }
    }
}
