// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.TextView
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsKitActivity

/** An offline trainer: key presses never change the user's input scheme or enter a host editor. */
class FlypyPracticeActivity : SettingsKitActivity() {
    private var index = 0
    private var input = ""
    private var reveal = false
    private var question: TextView? = null
    private var answer: TextView? = null
    private val exercise get() = FlypyLayout.exercises[index]

    override fun onCreate(state: Bundle?) {
        index = (state?.getInt("exercise") ?: 0).coerceIn(FlypyLayout.exercises.indices)
        input = state?.getString("input").orEmpty()
        reveal = state?.getBoolean("reveal") ?: false
        super.onCreate(state)
    }
    override fun pageTitle() = "小鹤两键练习"

    override fun buildPage(builder: SettingsBuilder) {
        val card = builder.group()
        question = text("", 24f).also { card.addView(it, LinearLayout.LayoutParams(-1, dp(92))) }
        answer = text("", 18f).also { card.addView(it, LinearLayout.LayoutParams(-1, dp(70))) }
        builder.space(12)
        FlypyLayout.rows.forEach { keys ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL }
            keys.forEach { key ->
                row.addView(text(key.uppercase(), 20f).apply {
                    contentDescription = "$key，${FlypyLayout.hintFor(key)}"
                    isClickable = true; isFocusable = true
                    setBackgroundColor(palette.group)
                    setOnClickListener { type(key) }
                }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { setMargins(dp(1), dp(3), dp(1), dp(3)) })
            }
            builder.body.addView(row)
        }
        val controls = builder.group()
        builder.row(controls, "退格") { input = input.dropLast(1); refresh() }
        builder.row(controls, "查看编码") { reveal = !reveal; refresh() }
        builder.row(controls, "下一组") { index = (index + 1) % FlypyLayout.exercises.size; input = ""; reveal = false; refresh() }
        builder.body.addView(FlypyKeyboardMap(this, palette) { "below" }, LinearLayout.LayoutParams(-1, dp(180)))
        refresh()
    }

    private fun text(value: String, size: Float) = TextView(this).apply {
        text = value; textSize = size; gravity = Gravity.CENTER
        setTextColor(palette.ink); typeface = Typeface.DEFAULT
    }
    private fun type(key: Char) {
        if (input.length < exercise.code.length) input += key.lowercaseChar()
        refresh()
    }
    private fun refresh() {
        question?.text = "${index + 1} / ${FlypyLayout.exercises.size}  ${exercise.word}\n${exercise.pinyin}"
        val progress = input.chunked(2).joinToString(" ").ifEmpty { "每个音节两键" }
        answer?.text = when {
            input == exercise.code -> "$progress  ✓ 正确"
            reveal -> "$progress\n编码：${exercise.code.chunked(2).joinToString(" ")}"
            input.length == exercise.code.length -> "$progress\n再试一次，可退格修改"
            else -> progress
        }
        answer?.contentDescription = answer?.text
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val key = event.unicodeChar.toChar().lowercaseChar()
        if (key in 'a'..'z') { type(key); return true }
        if (keyCode == KeyEvent.KEYCODE_DEL) { input = input.dropLast(1); refresh(); return true }
        return super.onKeyUp(keyCode, event)
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("exercise", index); outState.putString("input", input); outState.putBoolean("reveal", reveal)
        super.onSaveInstanceState(outState)
    }
}
