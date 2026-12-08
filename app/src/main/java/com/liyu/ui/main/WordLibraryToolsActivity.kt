// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ui.main

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentContainerView
import com.liyu.data.prefs.AppPrefs
import com.liyu.ui.main.settings.userdict.UserDictionaryFragment
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.ui.settingskit.SettingsTopBar

/** Reuses the existing editors without replacing the word library's back stack. */
class WordLibraryToolsActivity : AppCompatActivity() {
    enum class Section(val title: String) {
        LEARNED("自动学习"),
        RULES("本地规则"),
    }

    private var contentId = View.NO_ID

    override fun onCreate(state: Bundle?) {
        delegate.localNightMode = when (AppPrefs.defaultInstance().advanced.uiMode.getValue()) {
            AppPrefs.Advanced.UiMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            AppPrefs.Advanced.UiMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        super.onCreate(state)
        val section = Section.entries.firstOrNull { it.name == intent.getStringExtra(SECTION) } ?: run {
            finish()
            return
        }
        val palette = Palette.of(this)
        contentId = state?.getInt(CONTENT_ID) ?: View.generateViewId()
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(palette.background)
            addView(SettingsTopBar.create(this@WordLibraryToolsActivity, section.title, palette, { finish() }),
                LinearLayout.LayoutParams(-1, SettingsPalette.dp(this@WordLibraryToolsActivity, 58)))
            addView(FragmentContainerView(this@WordLibraryToolsActivity).apply { id = contentId }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !palette.dark
            isAppearanceLightNavigationBars = !palette.dark
        }
        if (supportFragmentManager.findFragmentById(contentId) == null) {
            val fragment = when (section) {
                Section.LEARNED -> UserDictionaryFragment()
                Section.RULES -> LocalRulesFragment()
            }
            supportFragmentManager.beginTransaction().replace(contentId, fragment).commit()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(CONTENT_ID, contentId)
        super.onSaveInstanceState(outState)
    }

    companion object {
        private const val CONTENT_ID = "word_library.tools.content_id"
        private const val SECTION = "word_library.tools.section"

        fun open(context: Context, section: Section) {
            context.startActivity(Intent(context, WordLibraryToolsActivity::class.java).putExtra(SECTION, section.name))
        }
    }
}
