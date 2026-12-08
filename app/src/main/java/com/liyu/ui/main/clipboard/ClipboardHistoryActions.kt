/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.ui.main.clipboard

import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.liyu.data.db.ClipboardHelper
import com.liyu.ui.settingskit.SettingsDialogs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shared by the history management menu and its preferences page. */
object ClipboardHistoryActions {
    fun confirmClear(activity: FragmentActivity) {
        if (activity.isFinishing || activity.isDestroyed) return
        SettingsDialogs.confirm(
            activity,
            "清空剪贴板历史？",
            "将删除全部文字历史，包括置顶记录和恢复前的内部快照。此操作无法撤销。系统剪贴板中已复制的内容会保留。",
            "清空全部",
        ) {
            activity.lifecycleScope.launch {
                val message = try {
                    withContext(Dispatchers.IO) { ClipboardHelper.deleteAll(skipPinned = false) }
                    "已清空剪贴板历史"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    "清空失败，请稍后重试"
                }
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
