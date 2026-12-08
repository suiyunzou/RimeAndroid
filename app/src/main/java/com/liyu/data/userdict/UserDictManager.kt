/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.data.userdict

import com.liyu.core.data.DataManager
import com.liyu.daemon.RimeDaemon
import com.liyu.util.appContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import com.osfans.trime.data.userdict.UserDictManager as NativeUserDictManager

object UserDictManager {
    /**
     * 导出文本里的一条学习记录。
     *
     * 导出格式由 librime 决定（`table_db.cc` 的 `rime_table_entry_formatter`）：每行
     * `词条<TAB>编码<TAB>权重`，编码是拼音音节、多音节用空格分隔，权重是引擎记的提交次数。
     * 文件头是 `#` 说明行与 `#@` 元数据行（db_name / user_id / tick 等），不是词条。
     * [weight] 保留原始文本（第 3 列可能为空），多余列在解析时忽略。
     */
    data class UserDictEntry(
        val text: String,
        val code: String,
        val weight: String,
    )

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

    /**
     * 读出一本 userdb 的全部词条。
     *
     * 数据来自官方导出（[exportUserDict] 的 JNI），但导出要打开 LevelDB：引擎一旦为某个
     * 会话加载了方案，`Memory` 就会把 userdb 打开（`user_dictionary.cc` 的
     * `UserDictionary::Load`），`LevelDb::OpenReadOnly` 拿不到锁，导出返回 -1。
     *
     * 所以读词条借一次 [RimeDaemon.restartRimeAndAwaitReady] 的 `afterStartup` 窗口：那时
     * `startup()` 已经把模块（含 levers）重新加载好，而**还没有任何会话**去打开这本库，
     * 导出既不会碰锁也不会取不到 `userdb` 组件。注意不能改到 `beforeStartup`（`finalize()`
     * 之后）去导出：`RimeFinalize` 会 `Registry::Clear()`，levers 的导出会在取 `userdb`
     * 组件时空指针崩溃。清空、写回都走同一个窗口。
     *
     * 库目录本来就不存在时直接返回空列表（这本库还没有学习记录，不是错误）。
     */
    suspend fun readUserDictEntries(dictName: String): Result<List<UserDictEntry>> = withContext(Dispatchers.IO) {
        val exportFile = File(appContext.cacheDir, "userdict-view-${UUID.randomUUID()}.tsv")
        try {
            if (!userDbDir(dictName).isDirectory) {
                return@withContext Result.success(emptyList())
            }
            var count = -1
            try {
                RimeDaemon.restartRimeAndAwaitReady(
                    afterStartup = { count = exportQuietly(dictName, exportFile) },
                )
            } catch (error: Exception) {
                return@withContext Result.failure(
                    Exception("输入引擎重启失败，读不到词条：${error.message ?: "未知错误"}", error),
                )
            }
            if (count < 0) {
                return@withContext Result.failure(Exception("官方导出没能读出这本词库的内容，请稍后再试"))
            }
            val entries = try {
                readExport(exportFile)
            } catch (error: Exception) {
                return@withContext Result.failure(Exception("导出文件读不出来：${error.message ?: "未知错误"}", error))
            }
            Result.success(entries)
        } finally {
            exportFile.delete()
        }
    }

    /**
     * 按 [keep] 过滤这本 userdb 的词条，并把剩下的整本写回（逐条删除就靠它）。
     *
     * 顺序：[RimeDaemon.restartRimeAndAwaitReady] 的 `afterStartup` 窗口里一次做完——
     * 导出整本到缓存 → 过滤出要留下的行 → 删 `<词典名>.userdb` 目录 → 用过滤后的文件
     * `import` 建回一本。`startup()` 之后的这一瞬间模块已加载（levers 可用）、还没有会话
     * 打开这本库（LevelDB 锁不挡路），是既能调导出/导入又能安全换库的唯一时刻；窗口结束后
     * 恢复方案与语言状态的那段逻辑复用同一个函数，不另写一套。
     *
     * 失败与回滚语义：
     * - 导出失败（读不到）：**一个字节都没改**，直接返回失败原因；
     * - 删目录失败（名字无效 / 目录不可用 / 仍被占用）：同样没改数据，返回失败原因；
     * - 写回失败或写回条数对不上：把**删除前导出的整本内容**重新 `import` 回去。`keep` 只做删除，
     *   且 `UserDbImporter::Put` 按 `commits` 取最大值合并，所以「已写入的行 ∪ 原始导出 = 原始
     *   集合」，提交次数也回到导出时的值；恢复成功就说「已把原来的词条导回」，恢复不了则保留缓存
     *   里的原始导出并在原因里给出它的绝对路径，不假装成功；
     * - 数据已经写回、但引擎没有重启成功：返回失败并明确说明「词条已写回（剩 N 条）」，
     *   不让用户以为改动没发生。
     *
     * 保真边界：导出文本每行只有「词条 / 编码 / 提交次数」三列，`UserDbValue` 里的 `dee` 与
     * `tick` 不在文本里。所以无论成功还是回滚，重建后的库的 `dee` 由导入规则按 `commits` 重算、
     * 库级 `/tick` 由新建库重新生成——这是「导出 → 过滤 → 导入」这条官方接口路线本身的特性，
     * 不是本函数额外丢的东西；用户看得见的词条与提交次数不受影响。
     *
     * 成功值是写回后剩下的条数。
     */
    suspend fun rewriteUserDict(
        dictName: String,
        keep: (text: String, code: String, weight: String) -> Boolean,
    ): Result<Int> = withContext(Dispatchers.IO) {
        // original 是删除前的整本内容：回滚与「明确报告失败」都靠它，成功才删。
        val original = File(appContext.cacheDir, "userdict-rewrite-${UUID.randomUUID()}.tsv")
        val filtered = File(appContext.cacheDir, "userdict-rewrite-${UUID.randomUUID()}.tsv")
        if (!userDbDir(dictName).isDirectory) {
            return@withContext Result.success(0)
        }
        var outcome: RewriteOutcome? = null
        var restartError: Exception? = null
        try {
            RimeDaemon.restartRimeAndAwaitReady(
                afterStartup = {
                    outcome = try {
                        rewriteInStartupWindow(dictName, keep, original, filtered)
                    } catch (error: Exception) {
                        // 走到这里说明数据可能已经改过一半：留着原始导出，并把路径报出去。
                        RewriteOutcome(
                            keepOriginal = true,
                            error = Exception(
                                "处理词条时出错：${error.message ?: "未知错误"}；改动前的完整导出留在 ${original.absolutePath}",
                                error,
                            ),
                        )
                    }
                },
            )
        } catch (error: Exception) {
            restartError = error
        }
        val done = outcome
        val failure = done?.error
        val restart = restartError
        val result: Result<Int> = when {
            // 数据层的结论优先：库到底改没改，比引擎有没有回来更重要。
            failure != null && restart != null -> Result.failure(
                Exception("${failure.message}；另外输入引擎没能重启：${restart.message ?: "未知错误"}", failure),
            )

            failure != null -> Result.failure(failure)

            restart != null && done == null -> Result.failure(
                Exception("输入引擎重启失败，自动学习未改动：${restart.message ?: "未知错误"}", restart),
            )

            restart != null && done != null -> Result.failure(
                Exception(
                    "词条已写回（剩 ${done.kept} 条），但输入引擎没能重启：${restart.message ?: "未知错误"}",
                    restart,
                ),
            )

            done == null -> Result.failure(Exception("输入引擎重启失败，自动学习未改动"))
            else -> Result.success(done?.kept ?: 0)
        }
        // 原始导出只在「它是用户数据唯一副本」时留着；其余情况用完即删。
        filtered.delete()
        if (done?.keepOriginal != true) {
            original.delete()
        }
        result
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
            // 具名参数：尾随 lambda 会绑到最后一个参数（afterStartup），而删目录必须在
            // finalize() 之后、startup() 之前的那一瞬间做。
            RimeDaemon.restartRimeAndAwaitReady(
                beforeStartup = { status = removeUserDbDirectory(dictName) },
            )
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

    /**
     * `afterStartup` 窗口里的一整套写回：导出整本 → 过滤 → 删目录 → 导回。
     *
     * 只有调用方在 [RimeDaemon.restartRimeAndAwaitReady] 的 `afterStartup` 里才能走到这里：
     * 那时模块已重新加载、还没有会话打开这本 userdb，导出拿得到锁、删目录也没有活跃句柄。
     */
    private fun rewriteInStartupWindow(
        dictName: String,
        keep: (text: String, code: String, weight: String) -> Boolean,
        original: File,
        filtered: File,
    ): RewriteOutcome {
        if (exportQuietly(dictName, original) < 0 || !original.isFile) {
            return RewriteOutcome(error = Exception("读不到这本词库的内容，自动学习未改动"))
        }
        val kept = try {
            writeFilteredExport(original, filtered, keep)
        } catch (error: Exception) {
            // 过滤结果还没写出来，库也还没动过。
            return RewriteOutcome(
                error = Exception("过滤词条时出错，自动学习未改动：${error.message ?: "未知错误"}", error),
            )
        }
        return when (removeUserDbDirectory(dictName)) {
            STATUS_REMOVED, STATUS_ABSENT -> importFiltered(dictName, kept, original, filtered)
            STATUS_INVALID_NAME -> RewriteOutcome(error = Exception("词典名无效，自动学习未改动"))
            STATUS_INVALID_DIRECTORY -> RewriteOutcome(error = Exception("数据目录不可用，自动学习未改动"))
            else -> RewriteOutcome(error = Exception("词典仍被占用，先切到别的输入框或键盘再试"))
        }
    }

    /**
     * 把过滤结果导入成新库；条数对不上就整本导回原始导出。
     *
     * 期望条数与实际导入条数必须一致：多一本被删掉目录后新建的库，导入多少条就该有多少条，
     * 少一条都说明这行没写进去，此时宁可回滚也不留下缺词的库。
     */
    private fun importFiltered(
        dictName: String,
        kept: Int,
        original: File,
        filtered: File,
    ): RewriteOutcome {
        val imported = runCatching {
            NativeUserDictManager.importUserDict(dictName, filtered.absolutePath)
        }.getOrDefault(-1)
        if (imported >= 0 && imported == kept) {
            return RewriteOutcome(kept = imported)
        }
        val restored = runCatching {
            NativeUserDictManager.importUserDict(dictName, original.absolutePath)
        }.getOrDefault(-1)
        val reason = if (restored >= 0) {
            "写回失败，已把原来的词条导回，自动学习没有丢词条"
        } else {
            "写回失败，原来的词条没能导回；改动前的完整导出留在 ${original.absolutePath}"
        }
        return RewriteOutcome(error = Exception(reason), keepOriginal = restored < 0)
    }

    /**
     * 把导出文本按 [keep] 过滤到 [filtered]，返回留下的条数。
     *
     * 说明行（`#`）与元数据行（`#@`）原样保留，让这份临时文件仍是一份可读、可再导入的
     * librime 导出；但要清楚 **导入端不会写回元数据**：`UserDbImporter::MetaPut` 直接返回
     * true 不落库（`user_db.cc`），重建后的库由 `LevelDb::Open()` 自己创建 db_name /
     * rime_version / db_type / user_id。空行与解析不出的行直接丢掉（`import` 本来也会跳过）。
     */
    private fun writeFilteredExport(
        source: File,
        filtered: File,
        keep: (text: String, code: String, weight: String) -> Boolean,
    ): Int {
        var kept = 0
        filtered.bufferedWriter().use { out ->
            source.forEachLine { line ->
                val entry = parseEntryLine(line)
                if (entry == null) {
                    if (line.startsWith("#")) {
                        out.write(line)
                        out.write("\n")
                    }
                    return@forEachLine
                }
                if (!keep(entry.text, entry.code, entry.weight)) {
                    return@forEachLine
                }
                kept++
                // 原样写回整行，编码里的空格与多余列都不会被重新拼错。
                out.write(line)
                out.write("\n")
            }
        }
        return kept
    }

    /** 读出导出文本里的全部词条，跳过说明行、元数据行、空行与不完整的行。 */
    private fun readExport(source: File): List<UserDictEntry> {
        val entries = ArrayList<UserDictEntry>()
        source.forEachLine { line ->
            parseEntryLine(line)?.let(entries::add)
        }
        return entries
    }

    /**
     * 解析导出文本的一行：`词条<TAB>编码<TAB>权重`。
     *
     * 容忍空行、`#` 开头的说明/元数据行、少于两列的行与多出来的列；`词条` 或 `编码` 为空的行
     * 当作不完整数据丢掉（`import` 也会丢掉它们）。
     */
    private fun parseEntryLine(line: String): UserDictEntry? {
        val row = line.trimEnd('\r')
        if (row.isEmpty() || row.startsWith("#")) {
            return null
        }
        val columns = row.split('\t')
        if (columns.size < 2) {
            return null
        }
        val text = columns[0]
        val code = columns[1].trim()
        if (text.isEmpty() || code.isEmpty()) {
            return null
        }
        return UserDictEntry(text = text, code = code, weight = columns.getOrNull(2)?.trim().orEmpty())
    }

    /** JNI 导出；导出失败（库被引擎打开着 / 目录不存在）返回负数，不该把异常抛给调用方。 */
    private fun exportQuietly(
        dictName: String,
        target: File,
    ): Int = runCatching {
        NativeUserDictManager.exportUserDict(dictName, target.absolutePath)
    }.getOrDefault(-1)

    /**
     * 这本 userdb 的目录，只用于「有没有这本库」这种只读判断。
     *
     * 删除仍然只走 JNI 的 [NativeUserDictManager.removeUserDict]（名字校验 + 路径归一都在原生侧），
     * 这里不复制它那套规则；之所以不用 `getUserDictList()` 判断，是因为引擎停着时 levers 接口
     * 取不到 `userdb` 组件（`RimeFinalize` 会清空组件注册表），那样问一句就会崩。
     */
    private fun userDbDir(dictName: String): File = File(DataManager.userDataDir, "$dictName.userdb")

    /**
     * 删掉 `<词典名>.userdb` 目录，返回 JNI 状态码。
     *
     * 清空与写回共用这一处：路径规则、名字校验、以及「引擎还占着库时不假装成功」的行为都只有
     * 一份。写回在 `startup()` 之后、还没有会话打开这本库的窗口里调用，那时没有活跃句柄；
     * 清空则在 `finalize()` 之后调用。
     */
    private fun removeUserDbDirectory(dictName: String): Int =
        NativeUserDictManager.removeUserDict(dictName, DataManager.userDataDir.path)

    /** 一次写回的结果：剩下的条数、失败原因、是否要保留原始导出。 */
    private data class RewriteOutcome(
        val kept: Int = 0,
        val error: Exception? = null,
        val keepOriginal: Boolean = false,
    )

    private const val STATUS_REMOVED = 0
    private const val STATUS_ABSENT = 1
    private const val STATUS_INVALID_NAME = 2
    private const val STATUS_INVALID_DIRECTORY = 3
    private const val STATUS_FAILED = 4
}
