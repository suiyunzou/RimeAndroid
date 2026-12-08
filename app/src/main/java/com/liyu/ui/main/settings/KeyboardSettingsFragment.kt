/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main.settings

import android.content.Intent
import com.liyu.ime.BuildConfig
import com.liyu.ime.R
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.smart.TailCompletionNative
import com.liyu.ui.settingskit.DelegateSettingsPageFragment
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsDialogs

class KeyboardSettingsFragment : DelegateSettingsPageFragment(AppPrefs.defaultInstance().keyboard) {
    override fun sections() =
        listOf(
            Section(
                "布局与显示",
                listOf(
                    AppPrefs.Keyboard.LANDSCAPE_MODE,
                    AppPrefs.Keyboard.USE_SOFT_CURSOR,
                    AppPrefs.Keyboard.HIDE_INPUT_BAR,
                    AppPrefs.Keyboard.HIDE_KEY_SYMBOL,
                    AppPrefs.Keyboard.HIDE_KEY_HINT,
                    AppPrefs.Keyboard.EXPAND_KEYPRESS_AREA,
                ),
            ),
        ) + if (BuildConfig.DEBUG && TailCompletionNative.available) {
            listOf(Section("测试功能", listOf(AppPrefs.Keyboard.TAIL_COMPLETION_TEST)))
        } else {
            emptyList()
        }

    override fun buildExtra(builder: SettingsBuilder) {
        // 按键发声／上屏朗读／按键气泡属于手机端真实反馈，统一收到「声音与触感」页。
        // 八个外接键盘快捷键折叠成一行，点开才展开，版面从 8 行降到 1 行。
        builder.space(12)
        builder.section("外接键盘")
        builder.group().let { card ->
            builder.row(card, "外接键盘快捷键", summary = "Ctrl / Shift 组合键共 8 项") {
                startActivity(Intent(requireContext(), KeyboardShortcutsActivity::class.java))
            }
        }
        // 一个纯数值的比例项，只在分体键盘下有可见效果；折叠成一行，需要时再调。
        builder.space(12)
        builder.section("高级")
        builder.group().let { card ->
            val split = AppPrefs.defaultInstance().keyboard.splitSpacePercent
            builder.infoRow(
                card,
                "空格分割比例",
                getString(R.string.split_space_percent_value, split.getValue()),
            ) {
                SettingsDialogs.slider(
                    context = requireContext(),
                    title = "空格分割比例",
                    value = split.getValue(),
                    min = 0,
                    max = 200,
                    step = 10,
                    unit = "%",
                    onSave = { value -> split.setValue(value) },
                )
            }
        }
    }

    override fun customClick(key: String): (() -> Unit)? =
        if (key == AppPrefs.Keyboard.CUSTOM_SOUND_EFFECT) {
            {
                SoundEffectPickerDialog.show(requireContext())
            }
        } else {
            null
        }
}
