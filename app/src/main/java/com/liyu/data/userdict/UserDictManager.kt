/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.data.userdict

import com.liyu.core.data.DataManager
import com.liyu.daemon.RimeDaemon
import com.liyu.util.appContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.osfans.trime.data.userdict.UserDictManager as NativeUserDictManager

object UserDictManager {
    fun restoreUserDict(stream: InputStream, snapshotFile: String): Result<Unit> {
        val tempFile = File(appContext.cacheDir, snapshotFile)
        try {
            tempFile.outputStream().use {
                stream.copyTo(it)
            }
            val success = restoreUserDict(tempFile.absolutePath)
            return if (success) {
                Result.success(Unit)
            } else {
                Result.failure(Exception("Failed to restore"))
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    fun importUserDict(stream: InputStream, dictName: String, textFile: String): Result<Int> {
        val tempFile = File(appContext.cacheDir, textFile)
        try {
            tempFile.outputStream().use {
                stream.copyTo(it)
            }
            val count = importUserDict(dictName, tempFile.absolutePath)
            return if (count >= 0) {
                Result.success(count)
            } else {
                Result.failure(
                    Exception("Failed to import from '$textFile' to '$dictName'"),
                )
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    fun exportUserDict(dest: OutputStream, dictName: String, textFile: String): Result<Int> {
        val tempFile = File(appContext.cacheDir, textFile)
        try {
            val count = exportUserDict(dictName, tempFile.absolutePath)
            if (count >= 0 && tempFile.exists()) {
                tempFile.inputStream().use {
                    it.copyTo(dest)
                }
                return Result.success(count)
            } else {
                return Result.failure(
                    Exception("Failed to export '$dictName' to '$textFile'"),
                )
            }
        } catch (e: Exception) {
            return Result.failure(e)
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    @JvmStatic
    fun getUserDictList(): Array<String> = NativeUserDictManager.getUserDictList()

    @JvmStatic
    fun backupUserDict(dictName: String): Boolean = NativeUserDictManager.backupUserDict(dictName)

    @JvmStatic
    fun restoreUserDict(snapshotFile: String): Boolean = NativeUserDictManager.restoreUserDict(snapshotFile)

    @JvmStatic
    fun exportUserDict(dictName: String, textFile: String): Int = NativeUserDictManager.exportUserDict(dictName, textFile)

    @JvmStatic
    fun importUserDict(dictName: String, textFile: String): Int = NativeUserDictManager.importUserDict(dictName, textFile)

    /**
     * 清空一本「自动学习」词典。
     *
     * `rime_levers_api` 只有 list / backup / restore / export / import，没有删除；而且引擎
     * 一旦打开某本 userdb 就持有它的 LevelDB 锁，直接删目录会让引擎在已解链的文件上继续
     * 写。所以这里按顺序做三步：`finalize()` 让所有 session 销毁、userdb 关闭 → 删目录 →
     * `startup()` 并恢复方案与语言状态（复用 [RimeDaemon.restartRimeAndAwaitReady] 既有的
     * 恢复流程）。
     *
     * 返回 `true` 表示确实删掉了记录，`false` 表示本来就没有记录（同样算成功）；失败时带
     * 一句可直接展示的原因。
     */
    suspend fun clearUserDict(dictName: String): Result<Boolean> = withContext(Dispatchers.IO) {
        var status = STATUS_FAILED
        try {
            RimeDaemon.restartRimeAndAwaitReady {
                status = NativeUserDictManager.removeUserDict(dictName, DataManager.userDataDir.path)
            }
        } catch (error: Exception) {
            return@withContext Result.failure(
                Exception("输入引擎重启失败，自动学习未改动：${error.message ?: "未知错误"}", error),
            )
        }
        when (status) {
            STATUS_REMOVED -> Result.success(true)
            STATUS_ABSENT -> Result.success(false)
            STATUS_INVALID_NAME -> Result.failure(Exception("词典名无效，自动学习未改动"))
            STATUS_INVALID_DIRECTORY -> Result.failure(Exception("数据目录不可用，自动学习未改动"))
            else -> Result.failure(Exception("词典仍被占用，先切到别的输入框或键盘再试"))
        }
    }

    private const val STATUS_REMOVED = 0
    private const val STATUS_ABSENT = 1
    private const val STATUS_INVALID_NAME = 2
    private const val STATUS_INVALID_DIRECTORY = 3
    private const val STATUS_FAILED = 4
}
