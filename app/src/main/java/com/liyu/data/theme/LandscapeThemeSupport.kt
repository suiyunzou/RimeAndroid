/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.data.theme

/**
 * 当前主题是否带横屏键盘族（`preset_keyboards.*.landscape_keyboard` 非空）。
 *
 * 横屏是否走主题的横屏度量，过去只看设置里「横屏模式」那一项，而它的默认值是 NEVER——
 * 于是参考主题明明写了 `default_land`（34 键、32 dp 键帽、28 dp 内边距），横屏却仍然走
 * iOS 参考分支，主题值一个都不生效。[KeyboardPrefs.isLandscapeMode] 因此需要这一份
 * 「主题到底有没有横屏族」的事实；主题每次装载时由 [ThemeManager] 写一次。
 */
object LandscapeThemeSupport {
    /** 主题里存在至少一个带横屏变体的预设页。 */
    @Volatile
    var hasLandscapeKeyboards: Boolean = false
        private set

    /** 主题声明的横屏变体 id（诊断与测试用）。 */
    @Volatile
    var landscapeKeyboardIds: Set<String> = emptySet()
        private set

    fun update(theme: Theme) {
        val ids = theme.presetKeyboards
            .filterValues { it.landscapeKeyboard.isNotEmpty() }
            .keys
        landscapeKeyboardIds = ids
        hasLandscapeKeyboards = ids.isNotEmpty()
    }
}
