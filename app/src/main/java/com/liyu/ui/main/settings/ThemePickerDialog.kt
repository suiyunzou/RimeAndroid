// SPDX-FileCopyrightText: 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.liyu.ui.main.settings

import android.app.Dialog
import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.lifecycle.LifecycleCoroutineScope
import com.liyu.ime.R
import com.liyu.core.data.UserDataManager
import com.liyu.data.theme.ThemeManager
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object ThemePickerDialog {
    /** 磨砂玻璃风格的主题选择；经 service.showDialog 挂到输入法窗口 token 上展示。 */
    suspend fun build(
        scope: LifecycleCoroutineScope,
        context: Context,
        afterConfirm: (suspend () -> Unit)? = null,
    ): Dialog {
        val allThemes =
            withContext(Dispatchers.IO) {
                ThemeManager.getAllThemes()
            }
        val selectedTheme by ThemeManager.prefs.selectedTheme
        val selectedIndex = allThemes.indexOfFirst { it.configId == selectedTheme }
        val dialog = GlassDialog(context, SettingsPalette.isNightMode(context))
        dialog.title(context.getString(R.string.selected_theme))
        if (allThemes.isEmpty()) {
            dialog.message(context.getString(R.string.no_theme_to_select))
        } else {
            dialog.content {
                allThemes.forEachIndexed { index, theme ->
                    addView(
                        dialog.choiceRow(theme.name, index == selectedIndex) {
                            scope.launch {
                                afterConfirm?.invoke()
                                val newItem = allThemes[index]
                                UserDataManager.sync()
                                val resolvedThemeId = ThemeManager.selectTheme(newItem.configId)
                                dialog.dismiss()
                                if (resolvedThemeId != newItem.configId) {
                                    // Chosen theme unavailable: report the one actually in effect.
                                    val fallbackName =
                                        allThemes.firstOrNull { it.configId == resolvedThemeId }?.name
                                            ?: resolvedThemeId
                                    context.toast(
                                        context.getString(
                                            R.string.theme_unavailable_fallback,
                                            newItem.name,
                                            fallbackName,
                                        ),
                                        Toast.LENGTH_LONG,
                                    )
                                }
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
