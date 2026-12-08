/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Pins the footer-row predicate that decides whether the globe/voice row may be
 * dropped when the "show footer bar" setting is off. Only a row made solely of
 * those two actions qualifies; mixed rows must never be removed.
 */
class FooterRowTest :
    FunSpec({
        test("the reference globe/voice row is a dedicated footer") {
            isDedicatedFooterRow(
                listOf(KEYCODE_LANGUAGE_SWITCH, KEYCODE_VOICE_ASSIST),
            ) shouldBe true
        }

        test("repeated icons still count as the same dedicated row") {
            isDedicatedFooterRow(
                listOf(KEYCODE_LANGUAGE_SWITCH, KEYCODE_LANGUAGE_SWITCH, KEYCODE_VOICE_ASSIST),
            ) shouldBe true
        }

        test("a row with any extra action is a normal row") {
            isDedicatedFooterRow(
                listOf(KEYCODE_LANGUAGE_SWITCH, KEYCODE_VOICE_ASSIST, KEYCODE_SPACE),
            ) shouldBe false
        }

        test("a row with only one of the two actions is not a footer") {
            isDedicatedFooterRow(listOf(KEYCODE_LANGUAGE_SWITCH)) shouldBe false
            isDedicatedFooterRow(listOf(KEYCODE_VOICE_ASSIST)) shouldBe false
        }

        test("rows without either action, and empty rows, are not footers") {
            isDedicatedFooterRow(listOf(KEYCODE_SPACE, KEYCODE_DEL)) shouldBe false
            isDedicatedFooterRow(emptyList()) shouldBe false
        }
    })

// KeyEvent's public constants are compile-time ints, kept local so the test needs
// no Android runtime.
private const val KEYCODE_LANGUAGE_SWITCH = 204
private const val KEYCODE_VOICE_ASSIST = 231
private const val KEYCODE_SPACE = 62
private const val KEYCODE_DEL = 67
