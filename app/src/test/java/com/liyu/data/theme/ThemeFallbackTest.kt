/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.data.theme

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * `selected_theme` 指向不存在主题时的回落顺序。
 *
 * `ThemeManager.getThemeById` 用 [ThemeFallback.firstAvailable] 决定「先读哪个 id」，这里把那段
 * 顺序单独钉住：旧版本设置页硬编码过 `wechat-clean.trime`，用户的偏好里可能还留着它，那时必须
 * 静默回落到唯一内置主题，而不是报错或开出空键盘。
 */
class ThemeFallbackTest :
    FunSpec({
        /** 模拟 ThemeLoader：只有 [available] 里的 id 读得出来。 */
        fun loader(vararg available: String): (String) -> String? {
            val ids = available.toSet()
            return { id -> id.takeIf { it in ids } }
        }

        test("选中的主题存在时直接用它，不去列数据目录") {
            var listed = false
            val resolved =
                ThemeFallback.firstAvailable(
                    requestedId = "user.theme",
                    availableIds = {
                        listed = true
                        emptyList()
                    },
                    load = loader("user.theme", ThemeFallback.BUILT_IN_THEME_ID),
                )
            resolved?.first shouldBe "user.theme"
            listed shouldBe false
        }

        test("选中残留的 wechat-clean.trime 时回落到唯一内置主题") {
            // 这个 id 在 assets 与数据目录里都不存在，只会出现在旧偏好里。
            var listed = false
            val resolved =
                ThemeFallback.firstAvailable(
                    requestedId = "wechat-clean.trime",
                    availableIds = {
                        listed = true
                        emptyList()
                    },
                    load = loader(ThemeFallback.BUILT_IN_THEME_ID),
                )
            resolved?.first shouldBe ThemeFallback.BUILT_IN_THEME_ID
            resolved?.second shouldBe ThemeFallback.BUILT_IN_THEME_ID
            // 内置主题可用时不必为列主题去读数据目录。
            listed shouldBe false
        }

        test("内置主题也读不出来时，落到数据目录里现存的第一个主题") {
            val resolved =
                ThemeFallback.firstAvailable(
                    requestedId = "wechat-clean.trime",
                    availableIds = { listOf("user.first", "user.second") },
                    load = loader("user.first", "user.second"),
                )
            resolved?.first shouldBe "user.first"
        }

        test("数据目录里的 id 与固定候选重复时不会重复尝试") {
            val tried = mutableListOf<String>()
            val resolved =
                ThemeFallback.firstAvailable(
                    requestedId = "wechat-clean.trime",
                    availableIds = { listOf("wechat-clean.trime", ThemeFallback.BUILT_IN_THEME_ID, "user.theme") },
                    load = { id ->
                        tried += id
                        id.takeIf { it == "user.theme" }
                    },
                )
            resolved?.first shouldBe "user.theme"
            tried shouldBe listOf("wechat-clean.trime", ThemeFallback.BUILT_IN_THEME_ID, "user.theme")
        }

        test("一个主题都读不出来时返回 null，由调用方决定报错") {
            val resolved =
                ThemeFallback.firstAvailable(
                    requestedId = "gone.trime",
                    availableIds = { listOf("broken.trime") },
                    load = { null },
                )
            resolved shouldBe null
        }
    })
