/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main

import android.content.Intent
import com.liyu.ime.BuildConfig
import com.liyu.ime.smart.OfflinePrivacyActivity
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsPageFragment

/**
 * Less frequent options stay reachable without creating a second copy of preference values.
 *
 * 词库、输入方案等入口与首页 8 张卡片、各二级页之间只保留一处，避免同一功能出现两次。
 */
class MoreSettingsFragment : SettingsPageFragment() {
    override fun buildPage(builder: SettingsBuilder) {
        builder.section("键盘进阶")
        builder.group().let { card ->
            builder.row(card, "键盘进阶选项", summary = "横屏布局、按键预览与快捷操作") {
                navigate(NavigationRoute.VirtualKeyboard)
            }
        }
        builder.space(16)
        builder.section("输入与数据")
        builder.group().let { card ->
            builder.row(card, "数据目录与备份") { navigate(NavigationRoute.Profile) }
            builder.row(card, "部署与高级选项") { navigate(NavigationRoute.Advanced) }
        }
        builder.space(16)
        builder.section("应用")
        builder.group().let { card ->
            builder.row(card, "语言与常规", summary = "行内预编辑、行内候选与 ASCII 提示") {
                navigate(NavigationRoute.General)
            }
            builder.row(card, "隐私") {
                startActivity(Intent(requireContext(), OfflinePrivacyActivity::class.java))
            }
        }
        builder.space(16)
        // 「关于」入口只在首页保留一份，这里只放许可与仅调试可见的诊断，避免重复。
        builder.section("许可与诊断")
        builder.group().let { card ->
            builder.row(card, "开源许可") { navigate(NavigationRoute.License) }
            // 采集型开关、实验项与日志只面向调试构建，release 不展示入口。
            if (BuildConfig.DEBUG) {
                builder.row(card, "诊断", summary = "打字黑匣子、流畅度与日志") {
                    navigate(NavigationRoute.Developer)
                }
            }
        }
    }
}
