// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context

class FlypyPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("flypy", Context.MODE_PRIVATE)
    var showFinals: Boolean
        get() = prefs.getBoolean("show_finals", true)
        set(value) { prefs.edit().putBoolean("show_finals", value).apply() }
    var hintStyle: String
        get() = prefs.getString("hint_style", "below")?.takeIf { it in STYLES } ?: "below"
        set(value) { prefs.edit().putString("hint_style", value.takeIf { it in STYLES } ?: "below").apply() }
    var fullPinyin: Boolean
        get() = prefs.getBoolean("full_pinyin", true)
        set(value) { prefs.edit().putBoolean("full_pinyin", value).apply() }

    companion object { val STYLES = listOf("below", "main", "corners") }
}
