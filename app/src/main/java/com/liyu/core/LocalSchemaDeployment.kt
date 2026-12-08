// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.core

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.liyu.core.data.DataManager
import com.liyu.core.data.UserDataManager
import com.liyu.ime.TrimeApplication
import java.io.File

data class LocalSchemaDeployment(
    val schemaId: String,
    val userRoot: String,
    val expectedSpellerAlgebra: List<String>,
    val expectedCustomYaml: ByteArray?,
    val restoringOwnedWrite: Boolean,
)

internal object LocalSchemaFiles {
    private val schemaIdPattern = Regex("[A-Za-z0-9_-]+")

    fun requireAppStorage(restoring: Boolean = false) =
        requireLocalSchemaStorage(UserDataManager.useExternalSync(), restoring)

    fun userRoot(): File {
        val appFiles = TrimeApplication.getInstance().externalFilesDir
        val root = File(appFiles.canonicalFile, "rime")
        check(DataManager.userDataDir.canonicalFile == root && isType(root, OsConstants::S_ISDIR)) {
            "应用内方案目录已变更"
        }
        return root
    }

    fun custom(schemaId: String, root: File): File {
        require(schemaIdPattern.matches(schemaId)) { "当前输入方案名称无效" }
        requireSameRoot(root)
        return File(root, "$schemaId.custom.yaml")
    }

    fun compiled(schemaId: String, root: File): File {
        require(schemaIdPattern.matches(schemaId)) { "当前输入方案名称无效" }
        requireSameRoot(root)
        val staging = File(root, "build")
        check(isType(staging, OsConstants::S_ISDIR)) { "已部署方案目录不可用" }
        return File(staging, "$schemaId.schema.yaml")
    }

    fun requireSameRoot(root: File) {
        check(userRoot() == root) { "应用内方案目录已变更" }
    }

    fun regularOrAbsent(file: File): Boolean = isType(file, OsConstants::S_ISREG)

    private fun isType(file: File, matches: (Int) -> Boolean): Boolean =
        try {
            check(matches(Os.lstat(file.absolutePath).st_mode)) { "方案路径包含链接或类型不符" }
            true
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) false else throw error
        }
}
