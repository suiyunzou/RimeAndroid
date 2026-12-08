/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.settingskit

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.liyu.ime.R

/**
 * Small dialogs used by the migrated settings rows.
 *
 * The reference puts lightweight single-choice tasks in a menu / inline row, form-like tasks in a
 * modal, and list pages in pushed pages. These helpers cover the "row opens a modal" cases that
 * the old `androidx.preference` dialogs used to provide.
 *
 * 全部走 [GlassDialog] 磨砂玻璃样式；系统 `AlertDialog` 样式不再使用。
 */
object SettingsDialogs {
    fun choose(
        context: Context,
        title: String,
        labels: List<CharSequence>,
        selected: Int,
        onPick: (Int) -> Unit,
    ) {
        if (labels.isEmpty()) return
        GlassDialog.show(context) {
            title(title)
            content {
                labels.forEachIndexed { index, label ->
                    addView(
                        choiceRow(label, index == selected) {
                            dismiss()
                            onPick(index)
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                }
            }
            buttons(cancelLabel = "取消")
        }
    }

    fun text(
        context: Context,
        title: String,
        initial: String,
        hint: String,
        multiline: Boolean = false,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        message: String? = null,
        validate: ((String) -> String?)? = null,
        onSave: (String) -> Unit,
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        var edit: EditText? = null
        GlassDialog.show(context) {
            title(title)
            content {
                message?.let {
                    addView(
                        TextView(context).apply {
                            text = it
                            textSize = 13f
                            setTextColor(palette.muted)
                            setPadding(0, 0, 0, dp(6))
                        },
                        LinearLayout.LayoutParams(-1, -2),
                    )
                }
                edit =
                    EditText(context).apply {
                        setText(initial)
                        this.hint = hint
                        this.inputType = inputType
                        if (multiline) {
                            isSingleLine = false
                            minLines = 3
                            maxLines = 8
                            gravity = Gravity.TOP or Gravity.START
                        } else {
                            setSingleLine(true)
                            imeOptions = EditorInfo.IME_ACTION_DONE
                        }
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        background = null
                        setTextColor(palette.ink)
                        setHintTextColor(palette.muted)
                    }
                addView(edit, LinearLayout.LayoutParams(-1, -2))
            }
            buttons(
                cancelLabel = "取消",
                positiveLabel = "好",
                validatePositive = {
                    val error = validate?.invoke(edit?.text?.toString().orEmpty())
                    edit?.error = error
                    error == null
                },
                onPositive = { onSave(edit?.text?.toString().orEmpty()) },
            )
        }
        edit?.requestFocus()
    }

    fun number(
        context: Context,
        title: String,
        initial: Int,
        min: Int,
        max: Int,
        unit: String = "",
        onSave: (Int) -> Unit,
    ) {
        text(
            context = context,
            title = if (unit.isBlank()) title else "$title（$min–$max $unit）",
            initial = initial.toString(),
            hint = initial.toString(),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED,
            validate = { raw ->
                val parsed = raw.trim().toIntOrNull()
                when {
                    parsed == null -> "请输入整数"
                    parsed !in min..max -> "请输入 $min 至 $max 之间的数值"
                    else -> null
                }
            },
        ) { raw ->
            val parsed = raw.trim().toIntOrNull() ?: return@text
            if (parsed in min..max) onSave(parsed)
        }
    }

    /** 磨砂玻璃风格的信息提示。 */
    fun info(
        context: Context,
        title: String,
        message: String,
    ) {
        GlassDialog.info(context, title, message)
    }

    /** 磨砂玻璃风格的确认框。 */
    fun confirm(
        context: Context,
        title: String,
        message: String,
        positive: String,
        onConfirm: () -> Unit,
    ) {
        GlassDialog.confirm(context, title, message, positive, onConfirm)
    }

    fun slider(
        context: Context,
        title: String,
        value: Int,
        min: Int,
        max: Int,
        step: Int = 1,
        unit: String = "",
        defaultValue: Int = value,
        defaultLabel: String? = null,
        useMinAsDefault: Boolean = false,
        onSave: (Int) -> Unit,
    ) {
        val safeStep = step.coerceAtLeast(1)
        val span = (max - min).coerceAtLeast(0)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        fun textFor(v: Int) =
            if (defaultLabel != null && v == (if (useMinAsDefault) min else defaultValue)) {
                defaultLabel
            } else {
                "$v $unit".trim()
            }
        fun progressFor(v: Int) = ((v - min) / safeStep).coerceIn(0, span / safeStep)
        fun valueFor(p: Int) = (p * safeStep) + min
        var seekBar: SeekBar? = null
        GlassDialog.show(context) {
            title(title)
            content {
                val valueText = TextView(context).apply {
                    id = R.id.glass_slider_value
                    text = textFor(value)
                    textSize = 20f
                    setTextColor(palette.ink)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(0, dp(8), 0, dp(12))
                }
                addView(
                    valueText,
                    LinearLayout.LayoutParams(-1, -2),
                )
                seekBar =
                    SeekBar(context).apply {
                        this.max = span / safeStep
                        progress = progressFor(value)
                        SliderStyle.apply(this, palette)
                        setOnSeekBarChangeListener(
                            object : SeekBar.OnSeekBarChangeListener {
                                override fun onProgressChanged(
                                    bar: SeekBar?,
                                    progress: Int,
                                    fromUser: Boolean,
                                ) {
                                    valueText.text = textFor(valueFor(progress))
                                }

                                override fun onStartTrackingTouch(bar: SeekBar?) {}

                                override fun onStopTrackingTouch(bar: SeekBar?) {}
                            },
                        )
                    }
                addView(seekBar, LinearLayout.LayoutParams(-1, dp(SliderStyle.TOUCH_TARGET_DP)))
            }
            buttons(
                cancelLabel = "取消",
                neutralLabel = "默认",
                positiveLabel = "好",
                onNeutral = { onSave(defaultValue) },
                onPositive = { onSave(valueFor(seekBar?.progress ?: progressFor(value))) },
            )
        }
    }
}
