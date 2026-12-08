/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main.settings

import android.os.Bundle
import androidx.annotation.Keep
import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.activityViewModels
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.prefs.PreferenceDelegate
import com.liyu.ui.main.MainViewModel
import com.liyu.ui.settingskit.DelegateSettingsPageFragment
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsBuilder

/**
 * 「高级」 page: the delegate-owned interface settings plus the single home for scheme, deploy,
 * backup and dictionary updates.
 */
class AdvancedSettingsFragment : DelegateSettingsPageFragment(AppPrefs.defaultInstance().advanced) {
    private val viewModel: MainViewModel by activityViewModels()

    private val uiMode = AppPrefs.defaultInstance().advanced.uiMode

    @Keep
    private val onUiModeChange = PreferenceDelegate.OnChangeListener<AppPrefs.Advanced.UiMode> { _, v ->
        val mode = when (v) {
            AppPrefs.Advanced.UiMode.AUTO -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            AppPrefs.Advanced.UiMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            AppPrefs.Advanced.UiMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uiMode.registerOnChangeListener(onUiModeChange)
    }

    override fun onDestroy() {
        uiMode.unregisterOnChangeListener(onUiModeChange)
        super.onDestroy()
    }

    override fun sections() =
        listOf(
            Section(
                "界面",
                listOf(
                    AppPrefs.Advanced.UI_MODE,
                    AppPrefs.Advanced.IGNORE_SYSTEM_GESTURE_INSETS,
                ),
            ),
        )

    override fun buildExtra(builder: SettingsBuilder) {
        builder.space(12)
        builder.section("方案、部署与备份")
        val card = builder.group()
        builder.row(card, "部署", "重新部署配置并同步词库", summary = "只改本机数据，不上传") {
            viewModel.deploy()
        }
        // 输入方案、数据目录与备份、词库更新原来在这里各占一行，与「更多设置」顶层完全重复。
        // 合并成一行说明，真正入口只留「更多设置」那一处。
        builder.infoRow(card, "输入方案、数据与词库", "在「更多设置」中管理") {
            GlassDialog.show(requireContext()) {
                title("输入方案、数据与词库")
                message(
                    "输入方案：在「更多设置 → 输入方案」选择并启用。\n" +
                        "数据目录与备份：在「更多设置 → 数据目录与备份」导入、导出与恢复。\n" +
                        "词库更新：在首页「词库」卡片下载公开词包。",
                )
                buttons(positiveLabel = getString(android.R.string.ok))
            }
        }
    }
}
