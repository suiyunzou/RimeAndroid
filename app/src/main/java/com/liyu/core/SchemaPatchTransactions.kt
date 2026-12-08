// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.core

import android.system.Os
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Shared by the in-process installers of schema custom files. Lock order: schema, then Rime. */
internal object SchemaPatchTransactions {
    private val writeLock = Mutex()

    suspend fun <T> withSchema(schemaId: String, body: suspend () -> T): T {
        require(schemaId.matches(Regex("[A-Za-z0-9_-]+"))) { "当前输入方案名称无效" }
        return writeLock.withLock { body() }
    }

    fun read(file: File): ByteArray? =
        if (LocalSchemaFiles.regularOrAbsent(file)) file.readBytes() else null

    // An external editor may hold an open FD. This is a final conflict check, not a filesystem CAS.
    fun replace(
        file: File,
        expected: ByteArray?,
        next: ByteArray?,
        checkScope: () -> Unit = {},
    ) {
        fun verify() {
            checkScope()
            val observed = read(file)
            check(if (expected == null) observed == null else observed?.contentEquals(expected) == true) {
                "自定义文件已变更，已保留当前内容"
            }
        }

        verify()
        if (next == null) {
            check(expected == null || file.delete()) { "无法移除本次生成的自定义文件" }
            return
        }
        val temporary = File.createTempFile("schema-patch-", ".tmp", file.parentFile)
        try {
            temporary.outputStream().use {
                it.write(next)
                it.fd.sync()
            }
            verify()
            Os.rename(temporary.absolutePath, file.absolutePath)
        } finally {
            temporary.delete()
        }
    }
}
