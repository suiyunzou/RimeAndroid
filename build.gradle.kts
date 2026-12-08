// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.aboutlibraries) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.parcelize) apply false
    alias(libs.plugins.spotless)
}

spotless {
    kotlin {
        target(
            "*.kts",
            "app/*.kts",
            "app/src/**/*.kt",
            "codegen/*.kts",
            "codegen/src/**/*.kt",
            "build-logic/*.kts",
            "build-logic/convention/*.kts",
            "build-logic/convention/src/**/*.kt",
            "scripts/android/**/*.kt",
        )
        ktlint("1.8.0")
    }
}
