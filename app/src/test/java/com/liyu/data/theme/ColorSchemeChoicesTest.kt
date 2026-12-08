/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.data.theme

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * The scheme rows a picker shows.
 *
 * The shipped theme names two schemes 「ios风格·浅色」 (`default`, the entry
 * with the day/night links, and `reference_light`, its light variant), so the
 * picker used to list that name twice. These cases pin the dedupe and the
 * checkmark, which must still land on a row when the preferred id was merged
 * away.
 */
class ColorSchemeChoicesTest :
    FunSpec({
        fun schemeOf(name: String): ColorScheme = mapOf("name" to name)

        // Same shape as the shipped theme: a linked entry and its light variant
        // share one display name, the dark variant has its own.
        val shipped: PresetColorSchemes =
            linkedMapOf(
                "default" to
                    schemeOf("ios风格·浅色") +
                    mapOf("light_scheme" to "reference_light", "dark_scheme" to "reference_dark"),
                "reference_light" to schemeOf("ios风格·浅色"),
                "reference_dark" to schemeOf("ios风格·深色"),
            )

        test("a name declared by two schemes is listed once, keeping the first") {
            ColorSchemeChoices.of(shipped) shouldContainExactly
                listOf(
                    "default" to "ios风格·浅色",
                    "reference_dark" to "ios风格·深色",
                )
        }

        test("unnamed schemes fall back to their unique id and are never merged") {
            val schemes: PresetColorSchemes = linkedMapOf("first" to emptyMap(), "second" to emptyMap())
            ColorSchemeChoices.of(schemes) shouldContainExactly listOf("first" to "first", "second" to "second")
        }

        test("a blank name is treated as absent instead of merging every blank scheme") {
            val schemes: PresetColorSchemes = linkedMapOf("a" to schemeOf(""), "b" to schemeOf(" "))
            ColorSchemeChoices.of(schemes) shouldContainExactly listOf("a" to "a", "b" to "b")
        }

        test("the checkmark follows the selected id when that row is listed") {
            val choices = ColorSchemeChoices.of(shipped)
            ColorSchemeChoices.indexOf(choices, shipped, "reference_dark") shouldBe 1
            ColorSchemeChoices.indexOf(choices, shipped, "default") shouldBe 0
        }

        test("a merged same-named variant checks the row that represents it") {
            val choices = ColorSchemeChoices.of(shipped)
            // `reference_light` is listed under `default`'s name, so the tick has to
            // land on `default` instead of disappearing.
            ColorSchemeChoices.indexOf(choices, shipped, "reference_light") shouldBe 0
        }

        test("an id the theme no longer declares falls back to the first row") {
            val choices = ColorSchemeChoices.of(shipped)
            ColorSchemeChoices.indexOf(choices, shipped, "gone") shouldBe 0
        }
    })
