// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsKitDrawables
import com.liyu.ui.settingskit.SettingsPalette

/**
 * 词条编辑弹窗，对齐参考截图：顶部「取消 / 完成」，主体两行「词条 / 拼音」，
 * 编辑已有词条时下方多一条红色「删除词条」。
 *
 * [initial] 为空时是「添加我的词条」；不为空时预填词条与拼音，保存后由调用方按原 key 替换。
 * [duplicateCheck] 用于把「已存在同名词条」这类跨词条校验显示在弹窗里，而不是保存失败后弹提示。
 */
internal fun showLocalDictionaryEntryDialog(
    context: Context,
    initial: LocalDictionaryParser.Entry? = null,
    duplicateCheck: ((LocalDictionaryParser.Entry) -> String?)? = null,
    onSave: (LocalDictionaryParser.Entry) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    fun dp(value: Int) = SettingsPalette.dp(context, value)
    val readings = LocalDictionaryReadings.load(context.assets)
    val deleteColor = if (SettingsPalette.isNightMode(context)) 0xFFFF453A.toInt() else 0xFFD70015.toInt()
    var saved: LocalDictionaryParser.Entry? = null

    GlassDialog.show(context) {
        // 与参考截图一致：标题直接是正在编辑的词条，新建时写明「添加我的词条」。
        title(initial?.text?.takeIf { it.isNotBlank() } ?: "添加我的词条")

        fun field(value: String, example: String): EditText =
            EditText(context).apply {
                setText(value)
                hint = example
                setSingleLine(true)
                textSize = 17f
                setTextColor(palette.ink)
                setHintTextColor(palette.muted)
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                background = null
                inputType =
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setPadding(dp(8), dp(6), 0, dp(6))
            }

        fun fieldRow(label: String, input: EditText): LinearLayout =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                addView(
                    TextView(context).apply {
                        text = label
                        textSize = 17f
                        setTextColor(palette.ink)
                    },
                )
                addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
            }

        val word = field(initial?.text.orEmpty(), "星河工作室")
        // 提示直接给出两种被接受的写法：全拼和简拼。
        val code = field(initial?.code.orEmpty(), "xing he gong zuo shi / xhgzs")
        val error =
            TextView(context).apply {
                textSize = 13f
                setTextColor(deleteColor)
                setPadding(dp(2), dp(8), dp(2), 0)
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }

        content {
            addView(fieldRow("词条", word), LinearLayout.LayoutParams(-1, -2))
            addView(
                View(context).apply { setBackgroundColor(palette.divider) },
                LinearLayout.LayoutParams(-1, dp(1)),
            )
            addView(fieldRow("拼音", code), LinearLayout.LayoutParams(-1, -2))
            addView(error, LinearLayout.LayoutParams(-1, -2))
            if (onDelete != null) {
                addView(
                    TextView(context).apply {
                        text = "删除词条"
                        textSize = 17f
                        setTextColor(deleteColor)
                        gravity = Gravity.CENTER
                        isClickable = true
                        isFocusable = true
                        contentDescription = "删除词条"
                        background =
                            SettingsKitDrawables.rounded(context, palette.track, 12)
                        setOnClickListener {
                            dismiss()
                            onDelete()
                        }
                    },
                    LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(14) },
                )
            }
        }

        buttons(
            cancelLabel = "取消",
            positiveLabel = "完成",
            validatePositive = {
                val text = word.text.toString()
                val pinyin = code.text.toString()
                val weight = (initial?.weight ?: DEFAULT_WEIGHT).toString()
                val problem = LocalDictionaryParser.describeProblem(text, pinyin, weight, readings)
                val entry =
                    if (problem == null) {
                        LocalDictionaryParser.parseEntry(text, pinyin, weight)
                    } else {
                        null
                    }
                val reason = problem ?: entry?.let { duplicateCheck?.invoke(it) }
                if (entry == null || reason != null) {
                    error.text = reason ?: "请填写词条和拼音：拼音可以写全拼 li jian，也可以写简拼 lj"
                    error.visibility = View.VISIBLE
                    saved = null
                } else {
                    error.visibility = View.GONE
                    saved = entry
                }
                saved != null
            },
            onPositive = { saved?.let(onSave) },
        )
    }
}

/** 手动词条的默认权重，与旧的添加行为一致。 */
private const val DEFAULT_WEIGHT = 1000
