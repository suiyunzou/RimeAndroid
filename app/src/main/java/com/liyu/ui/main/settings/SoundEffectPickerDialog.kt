// SPDX-FileCopyrightText: 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.liyu.ui.main.settings

import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import android.widget.LinearLayout
import com.liyu.data.soundeffect.SoundEffectManager
import com.liyu.ime.smart.FeedbackTuningPrefs
import com.liyu.ime.smart.FeedbackTuningProfile
import com.liyu.ui.settingskit.GlassDialog

/** 自定义按键音效选择：磨砂玻璃弹窗（不使用系统 AlertDialog 样式）。 */
object SoundEffectPickerDialog {
    fun show(
        context: Context,
    ) {
        val all = SoundEffectManager.getAllSoundEffects().map { it.name }
        // 勾选态以 feedback_tuning 的普通按键音色为准：只有它当前正是某个音效包才勾选。
        val current =
            runCatching {
                val tone = FeedbackTuningPrefs(context).profile(false).tone
                FeedbackTuningProfile.packToneName(tone).takeIf { FeedbackTuningProfile.isPackTone(tone) }
            }.getOrNull().orEmpty()
        val currentIndex = all.indexOfFirst { it == current }
        GlassDialog.show(context) {
            title("自定义按键音效")
            if (all.isEmpty()) {
                message("暂无可选音效，可先导入音效包。")
            } else {
                content {
                    all.forEachIndexed { index, name ->
                        addView(
                            choiceRow(name, index == currentIndex) {
                                dismiss()
                                if (index != currentIndex) {
                                    SoundEffectManager.switchEffect(all[index])
                                }
                            },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                        )
                    }
                }
            }
            buttons(
                cancelLabel = "取消",
                neutralLabel = "导入音效包…",
                onNeutral = {
                    // 先收起列表，导入完成后重新打开本页即见新音效。
                    context.startActivity(
                        Intent(context, ImportSoundPackActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                },
            )
        }
    }
}
