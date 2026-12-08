// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.liyu.ime.dialog

import android.app.Dialog
import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.lifecycle.LifecycleCoroutineScope
import com.liyu.ime.R
import com.liyu.core.RimeApi
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.util.AppUtils
import kotlinx.coroutines.launch
import splitties.systemservices.inputMethodManager

object EnabledSchemaPickerDialog {
    /**
     * 磨砂玻璃风格的「选择当前方案」弹窗；返回未显示的 [GlassDialog]，
     * 由 [com.liyu.ime.core.TrimeInputMethodService.showDialog] 挂到输入法窗口 token 上展示。
     */
    suspend fun build(
        rime: RimeApi,
        scope: LifecycleCoroutineScope,
        context: Context,
    ): Dialog {
        val selecteds = rime.selectedSchemata()
        val selectedNames = selecteds.map { it.name }
        val selectedIds = selecteds.map { it.id }
        val selectedSchemaId = rime.selectedSchemaId()
        val selectedIndex = selecteds.indexOfFirst { it.id == selectedSchemaId }
        val dialog = GlassDialog(context, SettingsPalette.isNightMode(context))
        dialog.title(context.getString(R.string.select_current_schema))
        if (rime.isEmpty()) {
            dialog.message(context.getString(R.string.no_schema_to_select))
        } else {
            dialog.content {
                selectedNames.forEachIndexed { index, name ->
                    addView(
                        dialog.choiceRow(name, index == selectedIndex) {
                            scope.launch {
                                rime.selectSchema(selectedIds[index])
                                dialog.dismiss()
                            }
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                }
            }
        }
        dialog.buttons(
            // 旧版为 negative「启用更多方案」+ neutral「其他输入法」；玻璃样式按 取消→中性 顺序渲染。
            cancelLabel = context.getString(R.string.enable_schemata),
            neutralLabel = context.getString(R.string.other_ime),
            onCancel = { AppUtils.launchMainToSchemaList(context) },
            onNeutral = { inputMethodManager.showInputMethodPicker() },
        )
        return dialog
    }
}
