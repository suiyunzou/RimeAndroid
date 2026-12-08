// SPDX-FileCopyrightText: 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.liyu.util

fun String.removeRegexSet(regexSet: Set<Regex>): String {
    return regexSet.fold(this) { text, regex -> text.replace(regex, "") }
}

fun String.matchesAny(regexSet: Set<Regex>): Boolean = regexSet.any { it.matches(this) }
