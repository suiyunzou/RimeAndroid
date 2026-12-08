// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsKitActivity
import com.liyu.util.InputMethodUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class PinyinTouchCalibrationActivity : SettingsKitActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var token: String? = null
    private lateinit var settings: LinearLayout
    private lateinit var calibration: LinearLayout
    private lateinit var editor: EditText
    private lateinit var prompt: TextView
    private lateinit var applyRow: View
    private var pendingPrompt: PinyinTouchCalibration.State? = null

    override fun pageTitle() = "触点校准"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        scope.launch {
            PinyinTouchCalibration.state.collect { sample ->
                if (token == null) return@collect
                if (sample.token != token) {
                    finishCalibration()
                } else {
                    showProgress(sample)
                }
            }
        }
    }

    override fun buildPage(builder: SettingsBuilder) {
        val enabled = PinyinTouchCalibration.isEnabled(this)
        val hasProfiles = PinyinTouchCalibration.hasProfiles(this)
        settings = builder.group()
        builder.toggle(
            settings,
            "高斯邻键评分",
            enabled,
            summary = "只用于 26 键万象全拼",
        ) { checked ->
            if (!PinyinTouchCalibration.setEnabled(this, checked)) {
                showMessage("设置保存失败，请重试")
            }
            rerender()
        }
        if (enabled) {
            builder.row(
                settings,
                "开始校准",
                summary = "按平时姿势点击提示字母",
            ) {
                startCalibration()
            }
        }
        builder.row(
            settings,
            "重置校准",
            summary = if (hasProfiles) "已保存本机校准" else "暂无校准数据",
            onClick = if (hasProfiles) ::confirmReset else null,
        )

        calibration = builder.group().apply { visibility = View.GONE }
        prompt = object : TextView(this) {
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val drawn = pendingPrompt ?: return
                val session = drawn.token ?: return
                // Confirm outside drawing so the next press can only use a rendered prompt.
                post {
                    if (this !== prompt || !isAttachedToWindow || !isShown || isFinishing ||
                        session != token || pendingPrompt !== drawn || PinyinTouchCalibration.state.value !== drawn
                    ) return@post
                    pendingPrompt = null
                    PinyinTouchCalibration.markPromptDisplayed(session, drawn.completed)
                }
            }
        }.apply {
            textSize = 24f
            setTextColor(palette.ink)
            setPadding(dp(16), dp(8), dp(16), dp(2))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        calibration.addView(prompt)
        editor = EditText(this).apply {
            hint = "点击显示键盘"
            textSize = 15f
            setTextColor(palette.ink)
            setHintTextColor(palette.muted)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filters = arrayOf(InputFilter { _, _, _, _, _, _ -> "" })
            isLongClickable = false
            isSaveEnabled = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
        }
        calibration.addView(
            editor,
            LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), 0, dp(14), 0) },
        )
        applyRow = builder.row(calibration, "应用校准") { applyCalibration() }
        builder.row(calibration, "取消校准") { finishCalibration() }
        val instructions = TextView(this).apply {
            text = "请使用笠语的中文 26 键万象全拼。"
            textSize = 13f
            setTextColor(palette.muted)
            setPadding(dp(16), 0, dp(16), dp(12))
        }
        calibration.addView(instructions)
    }

    private fun startCalibration() {
        if (!InputMethodUtils.checkIsTrimeSelected()) {
            showMessage("请选择笠语输入法，再开始校准")
            if (InputMethodUtils.checkIsTrimeEnabled()) {
                InputMethodUtils.showImePicker()
            } else {
                InputMethodUtils.showImeEnablerActivity(this)
            }
            return
        }
        val session = PinyinTouchCalibration.begin()
        token = session
        editor.privateImeOptions = PinyinTouchCalibration.privateImeOptions(session)
        settings.visibility = View.GONE
        calibration.visibility = View.VISIBLE
        showProgress(PinyinTouchCalibration.state.value)
        editor.requestFocus()
        editor.post {
            if (token == session && editor.hasFocus()) {
                ime().showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun showProgress(state: PinyinTouchCalibration.State) {
        val letter = state.target?.uppercaseChar()
        pendingPrompt = state.takeIf { !it.ready && letter != null && it.token == token }
        prompt.text = when {
            state.ready -> "校准完成"
            letter != null -> "请按 $letter · ${state.completed}/${state.total}"
            else -> "正在准备校准"
        }
        applyRow.visibility = if (state.ready) View.VISIBLE else View.GONE
        if (state.ready && editor.visibility == View.VISIBLE) {
            hideKeyboard()
            editor.clearFocus()
            editor.visibility = View.GONE
        } else if (!state.ready) {
            editor.visibility = View.VISIBLE
        }
    }

    private fun applyCalibration() {
        val session = token ?: return
        if (!PinyinTouchCalibration.apply(this, session)) {
            showMessage("校准保存失败，请重试")
            return
        }
        finishCalibration()
        rerender()
        showMessage("已应用本机校准")
    }

    private fun finishCalibration() {
        val session = token ?: return
        token = null
        pendingPrompt = null
        PinyinTouchCalibration.cancel(session)
        hideKeyboard()
        editor.clearFocus()
        editor.privateImeOptions = null
        calibration.visibility = View.GONE
        settings.visibility = View.VISIBLE
    }

    private fun confirmReset() {
        GlassDialog.confirm(
            this,
            "重置触点校准",
            "清除本机所有键盘布局的落点校准，恢复默认评分。",
            "重置",
        ) {
            if (PinyinTouchCalibration.reset(this)) {
                rerender()
            } else {
                showMessage("重置失败，请重试")
            }
        }
    }

    private fun ime() = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager

    private fun hideKeyboard() {
        editor.windowToken?.let { ime().hideSoftInputFromWindow(it, 0) }
    }

    private fun showMessage(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    override fun onPause() {
        finishCalibration()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
