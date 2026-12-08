/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import android.content.Context
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.theme.LandscapeThemeSupport
import com.liyu.util.isLandscape

object KeyboardPrefs {
    private val prefs = AppPrefs.defaultInstance()

    private const val WIDE_SCREEN_WIDTH_DP = 600

    /**
     * 是否按「横屏度量」排版。
     *
     * 设置项「横屏模式」的默认值是 NEVER，但主题若自带横屏键盘族（`landscape_keyboard`，
     * 参考主题的 `default_land`），横屏就该直接用主题的横屏度量——否则主题里那套
     * 32 dp 键帽 / 28 dp 内边距 / 20 sp 字号永远不会生效，横屏退回竖屏几何被压扁。
     * 用户在设置里显式选过另外三档时仍以用户为准。
     */
    fun Context.isLandscapeMode(): Boolean = when (prefs.keyboard.landscapeMode.getValue()) {
        AppPrefs.Keyboard.LandscapeMode.WIDE -> resources.configuration.isLandscape() || isWideScreen()
        AppPrefs.Keyboard.LandscapeMode.LANDSCAPE -> resources.configuration.isLandscape()
        AppPrefs.Keyboard.LandscapeMode.ALWAYS -> true
        // NEVER（默认）：主题有横屏族时按横屏走，没有横屏族的老行为不变。
        else -> resources.configuration.isLandscape() && LandscapeThemeSupport.hasLandscapeKeyboards
    }

    private fun Context.isWideScreen(): Boolean {
        val metrics = resources.displayMetrics
        return metrics.widthPixels / metrics.density > WIDE_SCREEN_WIDTH_DP
    }
}
