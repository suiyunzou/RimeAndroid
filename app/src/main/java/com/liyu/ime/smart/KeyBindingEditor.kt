package com.liyu.ime.smart

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsPalette

/**
 * 上拨/下拨的「自定义」短语输入弹窗。
 *
 * 设置页预览键（[SmartSettingsActivity] 的「拨动输入」组）用它录短语，落盘的仍是
 * [SmartInputPrefs.setBinding] 的 `text:<内容>`，与符号网格、功能列表同一套存储，
 * 所以键盘运行期读到的绑定不会因为入口不同而有第二种格式。
 */
object KeyBindingEditor {
    fun editPhrase(
        activity: Activity,
        prefs: SmartInputPrefs,
        key: String,
        up: Boolean,
        dark: Boolean,
        onSaved: () -> Unit,
    ) {
        val palette = Palette.of(dark)
        val ink = palette.ink
        val muted = palette.muted
        val selected = palette.selected
        fun dp(value: Int) = SettingsPalette.dp(activity, value)
        fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
        fun text(value: String, size: Float = 18f, color: Int = ink) = TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER_VERTICAL
        }
        val dialog = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(true)
        }
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(12))
            background = rounded(if (dark) 0xff38383b.toInt() else 0xfff2f2f6.toInt(), 28)
        }
        panel.addView(
            text("${KeyBindingLabels.keyName(key)} ${if (up) "↑" else "↓"}", 20f).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, dp(42)),
        )
        val input = EditText(activity).apply {
            setSingleLine(false)
            maxLines = 3
            filters = arrayOf(android.text.InputFilter.LengthFilter(251))
            hint = "自定义"
            setHintTextColor(muted)
            setTextColor(ink)
            textSize = 20f
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = rounded(selected, 24)
            setText(prefs.binding(key, up)?.takeIf { it.startsWith("text:") }?.removePrefix("text:") ?: "")
            contentDescription = "手势自定义短语"
        }
        panel.addView(input, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(10); bottomMargin = dp(12) })
        val footer = LinearLayout(activity)
        footer.addView(
            text("取消", 19f).apply {
                gravity = Gravity.CENTER
                background = rounded(selected, 25)
                setOnClickListener { dialog.dismiss() }
            },
            LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(4) },
        )
        val done = text("完成", 19f).apply {
            gravity = Gravity.CENTER
            background = rounded(selected, 25)
            setOnClickListener {
                val value = input.text.toString()
                if (value.isNotEmpty()) {
                    prefs.setBinding(key, up, "text:$value")
                    dialog.dismiss()
                    onSaved()
                }
            }
        }
        fun updateDone() {
            done.isEnabled = input.text.isNotEmpty()
            done.setTextColor(if (done.isEnabled) ink else muted)
            done.alpha = if (done.isEnabled) 1f else 0.55f
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { updateDone() }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        updateDone()
        footer.addView(done, LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(4) })
        panel.addView(footer)
        dialog.setContentView(panel)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
        dialog.window?.setLayout((activity.resources.displayMetrics.widthPixels - dp(64)).coerceAtLeast(dp(260)), -2)
        input.requestFocus()
        input.post {
            if (dialog.isShowing) {
                (activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }
}
