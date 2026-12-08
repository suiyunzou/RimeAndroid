/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.data.theme

import android.content.res.Configuration
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.liyu.core.data.DataManager
import com.liyu.data.prefs.AppPrefs
import com.liyu.util.WeakHashSet
import com.liyu.util.appContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

object ThemeManager {
    fun interface OnThemeChangeListener {
        fun onThemeChange(theme: Theme)
    }

    fun getAllThemes(): List<ThemeItem> {
        val sharedThemes = ThemeFilesManager.listThemes(DataManager.sharedDataDir)
        val userThemes = ThemeFilesManager.listThemes(DataManager.userDataDir)
        return sharedThemes + userThemes
    }

    private lateinit var _activeTheme: Theme

    private var _activeFindings: List<ThemeDiagnostics.Finding>? = null

    /**
     * What static checks found in the active theme, or null when it was read
     * from its deployed artifact and never checked. Serves the diagnostics
     * screen: the findings belong to the load that produced the active theme.
     */
    val activeFindings: List<ThemeDiagnostics.Finding>?
        get() {
            ensureActiveTheme()
            return _activeFindings
        }

    private fun ensureActiveTheme() {
        if (!::_activeTheme.isInitialized) {
            _activeTheme = evaluateActiveTheme()
            LandscapeThemeSupport.update(_activeTheme)
        }
    }

    var activeTheme: Theme
        get() {
            ensureActiveTheme()
            return _activeTheme
        }
        private set(value) {
            if (::_activeTheme.isInitialized && _activeTheme == value) return
            _activeTheme = value
            // 横屏度量能不能用，取决于「当前主题有没有横屏族」：换主题后立刻刷新。
            LandscapeThemeSupport.update(value)
            fireChange()
        }

    private val onChangeListeners = WeakHashSet<OnThemeChangeListener>()

    fun addOnChangedListener(listener: OnThemeChangeListener) {
        onChangeListeners.add(listener)
    }

    fun removeOnChangedListener(listener: OnThemeChangeListener) {
        onChangeListeners.remove(listener)
    }

    private fun fireChange() {
        onChangeListeners.forEach { it.onThemeChange(_activeTheme) }
    }

    val prefs = AppPrefs.defaultInstance().registerProvider(::ThemePrefs)

    private data class ResolvedTheme(
        val configId: String,
        val theme: Theme,
        val findings: List<ThemeDiagnostics.Finding>?,
    )

    /**
     * Resolves [id] to a theme that really loads.
     *
     * A stale `selected_theme` (a theme id that no longer exists) is not an error: the
     * built-in theme is tried next, then whatever theme the data dirs still hold, and
     * only when none of them loads is the failure reported. [ThemeFallback] owns that
     * order so it can be tested without the Android runtime.
     */
    private fun getThemeById(id: String): ResolvedTheme {
        val failures = mutableListOf<ThemeLoader.ThemeLoadError>()
        val resolved =
            ThemeFallback.firstAvailable(
                requestedId = id,
                availableIds = ::availableThemeIds,
                load = { candidate ->
                    when (
                        val result =
                            runCatching { ThemeLoader.loadTheme(candidate) }
                                .onFailure { Timber.w(it, "Theme '%s' threw while loading", candidate) }
                                .getOrNull()
                    ) {
                        is ThemeLoader.ThemeLoadResult.Success ->
                            ResolvedTheme(candidate, result.theme, result.findings)

                        is ThemeLoader.ThemeLoadResult.Failure -> {
                            Timber.w(result.error)
                            failures += result.error
                            null
                        }

                        null -> null
                    }
                },
            )

        if (resolved == null) {
            Timber.w(failures.lastOrNull(), "No valid theme available (selected_theme='%s')", id)
            error("No valid theme available")
        }
        val (resolvedId, resolvedTheme) = resolved
        if (resolvedId != id) {
            Timber.w("Theme '%s' is unavailable, fallback to available theme '%s'", id, resolvedId)
        }
        return resolvedTheme
    }

    /** Theme ids present in the data dirs; unreadable dirs count as none instead of failing a load. */
    private fun availableThemeIds(): List<String> =
        runCatching { getAllThemes().map { it.configId }.distinct() }
            .onFailure { Timber.w(it, "Cannot list available themes") }
            .getOrDefault(emptyList())

    private fun evaluateActiveTheme(): Theme {
        val selectedThemeId = prefs.selectedTheme.getValue()
        val resolvedTheme = getThemeById(selectedThemeId)
        val newTheme = resolvedTheme.theme
        if (resolvedTheme.configId != selectedThemeId) {
            prefs.selectedTheme.setValue(resolvedTheme.configId)
        }
        applyTheme(resolvedTheme)
        return newTheme
    }

    private fun applyTheme(resolvedTheme: ResolvedTheme) {
        val theme = resolvedTheme.theme
        // The findings describe the file this load read; they are not tied to the
        // views, so they are refreshed even when the theme itself is unchanged.
        _activeFindings = resolvedTheme.findings
        // A structurally equal theme suppresses the change notification below, so the
        // UI tree keeps its views and their injected scope. Replace neither the
        // caches nor the scope in that case, or later scheme changes would update
        // the new global scope while existing views still read the old one.
        if (::_activeTheme.isInitialized && _activeTheme == theme) {
            Timber.i("Theme '%s' is structurally equal to the active theme; no rebuild", resolvedTheme.configId)
            return
        }
        ColorManager.attachTheme(theme)
        activeTheme = theme
    }

    fun init(configuration: Configuration) {
        ensureActiveTheme()
        ColorManager.init(configuration)
    }

    /**
     * Switches to theme [configId], falling back when it is unavailable.
     * Loading runs on [Dispatchers.IO]; state changes and listener callbacks run on the main thread.
     * @return the config id actually in effect; differs from [configId] when a fallback was used.
     */
    suspend fun selectTheme(configId: String): String {
        val resolvedTheme = withContext(Dispatchers.IO) { getThemeById(configId) }
        return withContext(Dispatchers.Main.immediate) {
            applyTheme(resolvedTheme)
            prefs.selectedTheme.setValue(resolvedTheme.configId)
            // 主题切换曾经「没有任何日志」，只能靠猜；这条记下请求值与真正生效的 id，
            // 回落（请求 A 得到 B）在日志里一眼可见。
            Timber.i(
                "selectTheme: requested=%s resolved=%s active=%s",
                configId,
                resolvedTheme.configId,
                activeTheme,
            )
            resolvedTheme.configId
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    fun syncToDeviceEncryptedStorage() {
        val ctx = appContext.createDeviceProtectedStorageContext()
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        sp.edit {
            prefs.preferenceDelegates.forEach {
                it.value.putValueTo(this@edit)
            }
        }
    }
}
