/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.core

import timber.log.Timber
import com.osfans.trime.core.RimeConfig as NativeRimeConfig

class RimeConfig private constructor(
    private var peer: Long,
) : AutoCloseable {

    fun getInt(key: String) = getRimeConfigInt(peer, key)

    fun getString(key: String) = getRimeConfigString(peer, key)

    fun <E : Any> getList(key: String, getAction: RimeConfig.(String) -> E?): List<E> {
        val paths = getRimeConfigListItemPath(peer, key)
        val values = ArrayList<E>(paths.size)
        for (path in paths) {
            val value = getAction(this, path)
            if (value == null) {
                Timber.w("Failed to get value '${getString(path)}' as expected on path '$path'")
                continue
            }
            values.add(value)
        }
        return values
    }

    fun setBool(key: String, value: Boolean) = setRimeConfigBool(peer, key, value)

    override fun close() {
        closeRimeConfig(peer)
    }

    companion object {
        fun openConfig(configId: String): RimeConfig = RimeConfig(openRimeConfig(configId))

        fun openUserConfig(configId: String): RimeConfig = RimeConfig(openRimeUserConfig(configId))

        fun openSchema(schemaId: String): RimeConfig = RimeConfig(openRimeSchema(schemaId))

        @JvmStatic
        private fun openRimeConfig(configId: String): Long = NativeRimeConfig.openRimeConfig(configId)

        @JvmStatic
        private fun openRimeUserConfig(configId: String): Long = NativeRimeConfig.openRimeUserConfig(configId)

        @JvmStatic
        private fun openRimeSchema(schemaId: String): Long = NativeRimeConfig.openRimeSchema(schemaId)

        @JvmStatic
        private fun getRimeConfigInt(peer: Long, key: String): Int? = NativeRimeConfig.getRimeConfigInt(peer, key)

        @JvmStatic
        private fun getRimeConfigString(peer: Long, key: String): String? = NativeRimeConfig.getRimeConfigString(peer, key)

        @JvmStatic
        private fun getRimeConfigListItemPath(peer: Long, key: String): Array<String> = NativeRimeConfig.getRimeConfigListItemPath(peer, key)

        @JvmStatic
        private fun setRimeConfigBool(peer: Long, key: String, value: Boolean) = NativeRimeConfig.setRimeConfigBool(peer, key, value)

        @JvmStatic
        private fun closeRimeConfig(peer: Long) = NativeRimeConfig.closeRimeConfig(peer)
    }
}
