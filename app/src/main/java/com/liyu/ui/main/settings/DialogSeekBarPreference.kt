/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main.settings

import android.content.Context
import android.content.res.TypedArray
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.preference.DialogPreference
import com.liyu.ime.R
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.ui.settingskit.SliderStyle

/**
 * Custom preference which represents a seek bar which shows the current value in the summary. The
 * value can be changed by clicking on the preference, which brings up a dialog which a seek bar.
 * This implementation also allows for a min / max step value, while being backwards compatible.
 *
 * @see R.styleable.DialogSeekBarPreferenceAttrs for which xml attributes this preference accepts
 *  besides the default Preference attributes.
 *
 * @property default The default value of this preference.
 * @property min The minimum value of the seek bar. Must not be greater or equal than [max].
 * @property max The maximum value of the seek bar. Must not be lesser or equal than [min].
 * @property step The step in which the seek bar increases per move. If the provided value is less
 *  than 1, 1 will be used as step. Note that the xml attribute's name for this property is
 *  [R.styleable.DialogSeekBarPreferenceAttrs_seekBarIncrement].
 * @property unit The unit to show after the value. Set to an empty string to disable this feature.
 */
class DialogSeekBarPreference : DialogPreference {
    private var value = 0
    var default: Int
    var systemDefaultText: String? = null
    var min: Int
    var max: Int
    var step: Int
    var unit: String
    var useMinAsDefault: Boolean

    @Suppress("unused")
    constructor(context: Context) : this(context, null)
    constructor(context: Context, attrs: AttributeSet?) :
        this(context, attrs, androidx.preference.R.attr.preferenceStyle)
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr) {
        context.theme.obtainStyledAttributes(attrs, R.styleable.DialogSeekBarPreferenceAttrs, 0, 0).run {
            try {
                min = getInt(R.styleable.DialogSeekBarPreferenceAttrs_min, 0)
                max = getInt(R.styleable.DialogSeekBarPreferenceAttrs_max, 100)
                step = getInt(R.styleable.DialogSeekBarPreferenceAttrs_seekBarIncrement, 1)
                default =
                    getInt(R.styleable.DialogSeekBarPreferenceAttrs_android_defaultValue, 0)
                systemDefaultText =
                    getString(R.styleable.DialogSeekBarPreferenceAttrs_systemDefaultValueText)
                unit = getString(R.styleable.DialogSeekBarPreferenceAttrs_unit) ?: ""
                useMinAsDefault = getBoolean(R.styleable.DialogSeekBarPreferenceAttrs_useMinAsDefault, false)
                if (getBoolean(R.styleable.DialogSeekBarPreferenceAttrs_useSimpleSummaryProvider, false)) {
                    summaryProvider = SimpleSummaryProvider
                }
            } finally {
                recycle()
            }
        }
    }

    override fun persistInt(value: Int): Boolean = super.persistInt(value).also {
        if (it) this@DialogSeekBarPreference.value = value
    }

    override fun setDefaultValue(defaultValue: Any?) {
        super.setDefaultValue(defaultValue)
        default = defaultValue as? Int ?: 0
    }

    override fun onGetDefaultValue(a: TypedArray, index: Int): Any = a.getInteger(index, default)

    override fun onSetInitialValue(defaultValue: Any?) {
        value = getPersistedInt(defaultValue as? Int ?: default)
    }

    override fun onClick() {
        showSeekBarDialog()
    }

    /**
     * Generates the text for the given [value] and adds the defined [unit] at the end.
     * If [systemDefaultText] is not null this method tries to match the given [value] with
     * [default] and returns [systemDefaultText] upon matching.
     */
    private fun getTextForValue(value: Int): String = if (systemDefaultText != null && value == (if (useMinAsDefault) min else default)) {
        systemDefaultText!!
    } else {
        "$value $unit"
    }

    /**
     * Shows the seek bar dialog in the frosted glass style.
     */
    private fun showSeekBarDialog() {
        val dark = SettingsPalette.isNightMode(context)
        val palette = SettingsPalette.paletteOf(dark)
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        var seekBar: SeekBar? = null
        val dialog = GlassDialog(context, dark)
        dialog.apply {
            title(this@DialogSeekBarPreference.title ?: "")
            content {
                dialogMessage?.let { message ->
                    addView(
                        TextView(context).apply {
                            text = message
                            textSize = 13f
                            setTextColor(palette.muted)
                            setPadding(0, 0, 0, dp(6))
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                }
                addView(
                    TextView(context).apply {
                        id = R.id.glass_slider_value
                        text = getTextForValue(value)
                        textSize = 20f
                        typeface = Typeface.DEFAULT_BOLD
                        gravity = Gravity.CENTER
                        setTextColor(palette.ink)
                        setPadding(0, dp(8), 0, dp(12))
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
                seekBar =
                    SeekBar(context).apply {
                        max = getProgressForValue(this@DialogSeekBarPreference.max)
                        progress = getProgressForValue(value)
                        SliderStyle.apply(this, palette)
                        setOnSeekBarChangeListener(
                            object : SeekBar.OnSeekBarChangeListener {
                                override fun onProgressChanged(
                                    bar: SeekBar?,
                                    progress: Int,
                                    fromUser: Boolean,
                                ) {
                                    dialog.findViewById<TextView>(R.id.glass_slider_value)?.text = getTextForValue(getValueForProgress(progress))
                                }
                                override fun onStartTrackingTouch(bar: SeekBar?) {}
                                override fun onStopTrackingTouch(bar: SeekBar?) {}
                            },
                        )
                    }
                addView(seekBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(SliderStyle.TOUCH_TARGET_DP)).apply { topMargin = dp(4) })
            }
            buttons(
                cancelLabel = context.getString(android.R.string.cancel),
                neutralLabel = context.getString(R.string.default_),
                positiveLabel = context.getString(android.R.string.ok),
                onNeutral = {
                    persistInt(default)
                    notifyChanged()
                },
                onPositive = {
                    val actualValue = getValueForProgress(seekBar?.progress ?: getProgressForValue(value))
                    if (callChangeListener(actualValue)) {
                        persistInt(actualValue)
                        notifyChanged()
                    }
                },
            )
        }.show()
    }

    /**
     * Converts the actual value to a progress value which the Android SeekBar implementation can
     * handle. (Android's SeekBar step is fixed at 1 and min at 0)
     *
     * @param value The actual value.
     * @return the internal value which is used to allow different min and step values.
     */
    private fun getProgressForValue(value: Int) = (value - min) / step

    /**
     * Converts the Android SeekBar value to the actual value.
     *
     * @param progress The progress value of the SeekBar.
     * @return the actual value which is ready to use.
     */
    private fun getValueForProgress(progress: Int) = (progress * step) + min

    object SimpleSummaryProvider : SummaryProvider<DialogSeekBarPreference> {
        override fun provideSummary(preference: DialogSeekBarPreference): CharSequence = preference.getTextForValue(preference.value)
    }
}
