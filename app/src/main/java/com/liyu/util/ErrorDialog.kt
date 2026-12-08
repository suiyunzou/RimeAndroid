/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.util

import android.content.Context
import com.liyu.ime.R
import com.liyu.ui.settingskit.GlassDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun Context.importErrorDialog(message: String) {
    withContext(Dispatchers.Main.immediate) {
        GlassDialog.show(this@importErrorDialog) {
            title(getString(R.string.import_error))
            message(message)
            buttons(positiveLabel = getString(android.R.string.ok))
        }
    }
}

suspend fun Context.importErrorDialog(t: Throwable) {
    importErrorDialog(t.localizedMessage ?: t.stackTraceToString())
}
