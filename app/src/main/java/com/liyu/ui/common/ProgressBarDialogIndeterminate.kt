/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.common

import android.app.Dialog
import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.annotation.StringRes
import com.liyu.ime.R
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 返回未显示的进度提示；收起提示不影响正在运行的操作。 */
@Suppress("FunctionName")
fun Context.ProgressBarDialogIndeterminate(
    @StringRes title: Int,
): Dialog {
    val dark = SettingsPalette.isNightMode(this)
    val dialog = GlassDialog(this, dark)
    dialog.title(getString(title))
    dialog.message(getString(R.string.dismiss_progress_hint))
    dialog.content {
        addView(
            ProgressBar(this@ProgressBarDialogIndeterminate).apply {
                isIndeterminate = true
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }
    return dialog
}

suspend fun withLoadingDialog(
    context: Context,
    @StringRes title: Int = R.string.loading,
    threshold: Long = 200L,
    action: suspend () -> Unit,
) {
    coroutineScope {
        var loadingDialog: Dialog? = null
        val loadingJob =
            launch {
                delay(threshold)
                withContext(Dispatchers.Main) {
                    loadingDialog = context.ProgressBarDialogIndeterminate(title).also { it.show() }
                }
            }
        try {
            action()
        } finally {
            withContext(NonCancellable) {
                loadingJob.cancelAndJoin()
                withContext(Dispatchers.Main) {
                    loadingDialog?.dismiss()
                }
            }
        }
    }
}
