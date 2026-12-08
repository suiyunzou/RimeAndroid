// SPDX-FileCopyrightText: 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.liyu.ui.main.settings

import android.app.Dialog
import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.lifecycle.LifecycleCoroutineScope
import com.liyu.ime.R
import com.liyu.data.theme.ColorManager
import com.liyu.data.theme.ColorSchemeChoices
import com.liyu.data.theme.ThemeManager
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsPalette
import kotlinx.coroutines.launch

object ColorPickerDialog {
    /** 磨砂玻璃风格的配色选择；经 service.showDialog 挂到输入法窗口 token 上展示。 */
    fun build(
        scope: LifecycleCoroutineScope,
        context: Context,
        afterConfirm: (suspend () -> Unit)? = null,
    ): Dialog {
        // 同名配色只留一条，勾选按偏好里的 id 找（理由见 ColorSchemeChoices）。
        val schemes = ThemeManager.activeTheme.presetColorSchemes
        val presetSchemes = ColorSchemeChoices.of(schemes)
        val currentIndex = ColorSchemeChoices.indexOf(
            presetSchemes,
            schemes,
            ThemeManager.prefs.normalModeColor.getValue(),
        )
        val dialog = GlassDialog(context, SettingsPalette.isNightMode(context))
        dialog.title(context.getString(R.string.normal_mode_color))
        if (presetSchemes.isEmpty()) {
            dialog.message(context.getString(R.string.no_color_to_select))
        } else {
            dialog.content {
                presetSchemes.forEachIndexed { index, entry ->
                    addView(
                        dialog.choiceRow(entry.second, index == currentIndex) {
                            scope.launch {
                                afterConfirm?.invoke()
                                if (index != currentIndex) {
                                    ColorManager.setColorScheme(entry.first)
                                }
                                dialog.dismiss()
                            }
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                }
            }
        }
        dialog.buttons(cancelLabel = context.getString(android.R.string.cancel))
        return dialog
    }
}
