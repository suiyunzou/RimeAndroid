/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main.settings

import android.widget.LinearLayout
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.prefs.PreferenceDelegate
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsKitActivity

/**
 * 外接键盘快捷键：八个 HOOK_* 开关折叠成键盘进阶选项里的一行，点进来才展开。
 *
 * 折叠只改版面，能力一个不少——每个开关仍然写回同一个 preference，键盘侧照旧实时读取。
 */
class KeyboardShortcutsActivity : SettingsKitActivity() {
    private val keyboard by lazy { AppPrefs.defaultInstance().keyboard }

    override fun pageTitle(): String = "外接键盘快捷键"

    override fun buildPage(builder: SettingsBuilder) {
        builder.space(7)
        builder.group().let { card ->
            hook(card, "Ctrl+A 全选", keyboard.hookCtrlA)
            hook(card, "Ctrl+C / V / X 复制粘贴剪切", keyboard.hookCtrlCV)
            hook(card, "Ctrl+← / → 按词移动", keyboard.hookCtrlLR)
            hook(card, "Ctrl+Z / Y 撤销重做", keyboard.hookCtrlZY)
            hook(card, "Shift+空格 空格", keyboard.hookShiftSpace)
            hook(card, "Shift+数字 数字键", keyboard.hookShiftNum)
            hook(card, "Shift+符号 符号键", keyboard.hookShiftSymbol)
            hook(card, "Shift+方向键 方向键", keyboard.hookShiftArrow)
        }
    }

    private fun hook(
        card: LinearLayout,
        title: String,
        delegate: PreferenceDelegate<Boolean>,
    ) {
        builder.toggle(card, title, delegate.getValue()) { checked -> delegate.setValue(checked) }
    }
}
