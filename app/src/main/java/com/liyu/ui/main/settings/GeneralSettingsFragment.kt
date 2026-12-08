/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main.settings

import com.liyu.data.prefs.AppPrefs
import com.liyu.ui.settingskit.DelegateSettingsPageFragment

class GeneralSettingsFragment : DelegateSettingsPageFragment(AppPrefs.defaultInstance().general) {
    override fun sections() =
        listOf(
            Section(
                "输入",
                listOf(
                    AppPrefs.General.INLINE_PREEDIT_MODE,
                    AppPrefs.General.INLINE_SUGGESTIONS,
                ),
            ),
            Section(
                "提示",
                listOf(
                    AppPrefs.General.ASCII_SWITCH_TIPS,
                ),
            ),
        )
}
