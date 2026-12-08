/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main

import android.content.Intent
import android.net.Uri
import com.liyu.ime.BuildConfig
import com.liyu.ime.R
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsPageFragment
import com.liyu.util.Const

/**
 * 「关于」页面：对外版本名与开源许可入口。
 *
 * 版本行本身可点开项目的 GitHub 仓库，页面上不再直接显示地址；构建者、构建时间、提交哈希、
 * librime/OpenCC 版本串与第三方社群入口同样不在这里，排障时从 debug 构建的「诊断」页取。
 */
class AboutFragment : SettingsPageFragment() {
    override fun buildPage(builder: SettingsBuilder) {
        val ctx = requireContext()

        builder.space(12)
        builder.section("版本")
        builder.group().let { card ->
            builder.row(
                card,
                ctx.getString(R.string.current_version),
                Const.VERSION_NAME,
                summary = "点击在浏览器打开项目主页",
            ) {
                openUrl(BuildConfig.BUILD_GIT_REPO)
            }
        }

        builder.space(12)
        builder.section("项目与许可")
        builder.group().let { card ->
            builder.row(
                card,
                ctx.getString(R.string.open_source_licenses),
                summary = ctx.getString(R.string.licenses_of_third_party_libraries),
            ) {
                navigate(NavigationRoute.License)
            }
        }
        builder.space(8)
    }

    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }
}
