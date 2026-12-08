/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.ui.main.clipboard

import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import com.liyu.data.prefs.AppPrefs
import com.liyu.ui.main.settings.ClipboardSettingsFragment
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.ui.settingskit.SettingsTopBar

/** The history gear opens the existing preference delegates in a standalone page. */
class ClipboardPreferencesActivity : FragmentActivity() {
    private var contentId = View.NO_ID

    override fun onCreate(state: Bundle?) {
        val dark = when (AppPrefs.defaultInstance().advanced.uiMode.getValue()) {
            AppPrefs.Advanced.UiMode.DARK -> true
            AppPrefs.Advanced.UiMode.LIGHT -> false
            else -> SettingsPalette.isNightMode(this)
        }
        setTheme(if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(state)
        val palette = Palette.of(dark)
        contentId = state?.getInt(CONTENT_ID, View.NO_ID)?.takeIf { it != View.NO_ID } ?: View.generateViewId()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(palette.background)
        }
        root.addView(
            SettingsTopBar.create(this, "剪贴板设置", palette, { finish() }),
            LinearLayout.LayoutParams(-1, SettingsPalette.dp(this, 58)),
        )
        root.addView(FragmentContainerView(this).apply { id = contentId }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        window.statusBarColor = if (!dark && Build.VERSION.SDK_INT < 23) 0xFF30343A.toInt() else palette.background
        window.navigationBarColor = if (!dark && Build.VERSION.SDK_INT < 26) 0xFF30343A.toInt() else palette.background
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (!dark) {
            (if (Build.VERSION.SDK_INT >= 23) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0) or
                (if (Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        } else 0
        if (supportFragmentManager.findFragmentById(contentId) == null) {
            supportFragmentManager.beginTransaction().replace(contentId, ClipboardSettingsFragment()).commit()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(CONTENT_ID, contentId)
        super.onSaveInstanceState(outState)
    }

    companion object {
        private const val CONTENT_ID = "clipboard.preferences.content_id"
    }
}
