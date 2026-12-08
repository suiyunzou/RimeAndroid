/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

/** JNI entry points for the bundled librime_jni binary. The class and method names are its ABI. */
internal object RimeConfig {
    init {
        Rime.ensureLoaded()
    }

    @JvmStatic
    external fun openRimeConfig(configId: String): Long

    @JvmStatic
    external fun openRimeUserConfig(configId: String): Long

    @JvmStatic
    external fun openRimeSchema(schemaId: String): Long

    @JvmStatic
    external fun getRimeConfigInt(peer: Long, key: String): Int?

    @JvmStatic
    external fun getRimeConfigString(peer: Long, key: String): String?

    @JvmStatic
    external fun getRimeConfigListItemPath(peer: Long, key: String): Array<String>

    @JvmStatic
    external fun setRimeConfigBool(peer: Long, key: String, value: Boolean)

    @JvmStatic
    external fun closeRimeConfig(peer: Long)
}
