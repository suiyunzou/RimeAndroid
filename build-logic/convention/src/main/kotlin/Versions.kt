// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

object Versions {
    const val DEFAULT_CMAKE = "4.1.2"
    const val DEFAULT_NDK = "30.0.16248370"

    // 只声明 app/prebuilt 里真有原生库的 ABI。列出无库的 ABI 会产出
    // 缺 librime_jni.so 的坏包（splits.abi 会照常切包）。
    val supportedAbis = setOf("arm64-v8a", "x86_64")
}
