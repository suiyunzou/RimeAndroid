/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main.settings.userdict

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupMenu
import androidx.lifecycle.lifecycleScope
import com.liyu.core.data.DataManager
import com.liyu.data.userdict.UserDictManager
import com.liyu.ime.R
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsDialogs
import com.liyu.ui.settingskit.SettingsPageFragment
import com.liyu.util.importErrorDialog
import com.liyu.util.item
import com.liyu.util.toast
import io.github.whiredplanck.storageaccess.StorageAccess
import io.github.whiredplanck.storageaccess.StorageDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 「自动学习」页：列出引擎实际在用的 userdb（`*.userdb` 目录）与各自的规模。
 *
 * 数据源只有一处：[UserDictManager] 的 JNI（`rime_levers_api` 的 user_dict_iterator /
 * export_user_dict）。它列出的是**当前方案配置的 user_dict 名**——万象方案里就是
 * `wanxiang`、`wanxiang_english` 这些，所以行标题看着像"万象自带词库"；其实那只是学习记录
 * 挂在哪个方案下，与安装包里的词典内容无关。
 *
 * 右侧值优先是"条数"（官方 export 的返回值），拿不到时退回磁盘占用。清空走
 * [UserDictManager.clearUserDict]：先 `finalize()` 让引擎关掉这本 userdb（释放 LevelDB 锁），
 * 再删 `<name>.userdb` 目录，最后重启引擎并恢复方案与语言状态；备份、导入、导出在库未被
 * 引擎打开时可用，被打开时 JNI 会直接拒绝（`LevelDb::Open` / `OpenReadOnly` 对已打开的库
 * 返回 false），界面按返回值如实提示。
 */
class UserDictionaryFragment : SettingsPageFragment() {
    private val storageAccess = StorageAccess(this)

    private var busy = false
    private var loading = true
    private var loadError: String? = null
    private var dictionaries = emptyList<String>()

    /**
     * 词典名 → 右侧短值。
     *
     * 优先用官方 export 的返回值得条数；但 `LevelDb::OpenReadOnly()` 对**已经打开**的库直接
     * 返回 false（`level_db.cc`），而正在用的 userdb 一定被引擎打开着，所以真实设备上这里
     * 多数时候拿不到条数。拿不到就退回磁盘占用，仍是一个可核对的事实，不用 0 假装。
     */
    private var stats = mapOf<String, String>()

    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?,
    ) {
        super.onViewCreated(view, savedInstanceState)
        load()
    }

    override fun buildPage(builder: SettingsBuilder) {
        builder.space(4)
        builder.section("引擎学习记录")
        val card = builder.group()
        when {
            loadError != null -> {
                builder.row(card, "读取失败", summary = loadError) { load() }
            }

            loading -> {
                builder.row(card, "正在读取…")
            }

            dictionaries.isEmpty() -> {
                builder.row(card, "还没有学习记录", summary = "打字后自动积累")
            }

            else -> {
                dictionaries.forEach { name ->
                    lateinit var row: LinearLayout
                    row = builder.row(card, displayName(name), value = stats[name] ?: "—") {
                        menu(row, name)
                    }
                }
            }
        }

        builder.space(12)
        builder.section("快照")
        val snapshot = builder.group()
        builder.row(snapshot, "从快照恢复") { restoreSnapshot() }
        builder.space(8)
        builder.note("点一行查看词条、备份、导入、导出、清空")
    }

    /** user_dict 名 → 用户看得懂的短标题；未知名字原样显示，不猜。 */
    private fun displayName(name: String): String =
        when (name) {
            "wanxiang" -> "拼音（万象）"
            "wanxiang_english" -> "英文（万象）"
            "wanxiang_personal" -> "自造词"
            "wanxiang_flypy" -> "小鹤双拼"
            "wanxiang_mixedcode" -> "混合输入"
            else -> name
        }

    private fun load() {
        if (busy) return
        busy = true
        loading = true
        loadError = null
        dictionaries = emptyList()
        rerender()
        viewLifecycleOwner.lifecycleScope.launch {
            val listed = withContext(Dispatchers.IO) {
                runCatching { UserDictManager.getUserDictList().toList() }
            }
            listed
                .onSuccess { dictionaries = it }
                .onFailure { loadError = it.message ?: "无法读取自动学习" }
            stats =
                if (dictionaries.isEmpty()) {
                    emptyMap()
                } else {
                    withContext(Dispatchers.IO) { dictionaries.associateWith(::describe) }
                }
            loading = false
            busy = false
            if (isAdded) rerender()
        }
    }

    /** 能数出条数就报条数，数不出来（库被引擎打开着）就报磁盘占用。 */
    private fun describe(name: String): String {
        val bytes = diskUsage(name)
        // 小库才值得为「条数」导一次临时文件；大库复制一份纯属浪费，直接报占用。
        if (bytes in 1 until COUNT_EXPORT_LIMIT_BYTES) countOf(name)?.let { return "$it 条" }
        return if (bytes > 0L) "占用 ${sizeText(bytes)}" else "—"
    }

    /** 用官方导出接口量一次条目数：导出到缓存、取返回值、立刻删文件。 */
    private fun countOf(name: String): Int? =
        runCatching {
            val cached = File(requireContext().cacheDir, "userdict-count-${UUID.randomUUID()}.tsv")
            try {
                UserDictManager.exportUserDict(name, cached.absolutePath).takeIf { it >= 0 }
            } finally {
                cached.delete()
            }
        }.getOrNull()

    /** `<name>.userdb/` 的磁盘占用；只为给出一个能用眼睛验证的事实，不解释内容。 */
    private fun diskUsage(name: String): Long =
        runCatching {
            val dir = File(DataManager.userDataDir, "$name.userdb")
            if (!dir.isDirectory) {
                0L
            } else {
                dir.walkTopDown().take(MAX_COUNTED_FILES).filter { it.isFile }.sumOf { it.length() }
            }
        }.getOrDefault(0L)

    private fun sizeText(bytes: Long): String =
        when {
            bytes >= 1L shl 20 -> "%.1f MB".format(bytes / 1048576.0)
            bytes >= 1L shl 10 -> "%.0f KB".format(bytes / 1024.0)
            else -> "$bytes B"
        }

    private fun menu(
        anchor: View,
        dictName: String,
    ) {
        if (busy) return
        val ctx = requireContext()
        PopupMenu(ctx, anchor).apply {
            menu.item("查看词条") {
                UserDictEntriesActivity.start(ctx, dictName)
            }
            menu.item(R.string.backup) {
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { UserDictManager.backupUserDict(dictName) }
                    if (ok) ctx.toast(ctx.getString(R.string.backed_up_x_to_sync_dir, dictName)) else ctx.toast("备份失败")
                }
            }
            menu.item(R.string.import_) {
                lifecycleScope.launch {
                    val picked = storageAccess.pickFile(mimeTypes = arrayOf("text/plain")) ?: return@launch
                    importFrom(dictName, picked)
                }
            }
            menu.item(R.string.export) {
                lifecycleScope.launch {
                    val doc = storageAccess.createFile(filename = "$dictName.txt", mimeType = "text/plain") ?: return@launch
                    // writeFile 把 lambda 的返回值透传出来：导出失败会在 lambda 里抛异常，
                    // 因此这里同时兜住「写文件失败」和「JNI 导出失败」两种错误。
                    runCatching {
                        StorageAccess.writeFile(doc.uri) { outs ->
                            outs.buffered().use { UserDictManager.exportUserDict(it, dictName, doc.name).getOrThrow() }
                        }
                    }.onSuccess { count ->
                        ctx.toast(ctx.getString(R.string.exported_n_entries, count))
                    }.onFailure { error ->
                        ctx.toast(error.message ?: "导出失败")
                    }
                }
            }
            menu.item("清空") {
                SettingsDialogs.confirm(
                    ctx,
                    "清空自动学习记录？",
                    "$dictName 的学习记录会被删除，引擎会重启一次，其他词典不受影响。",
                    "清空",
                ) { clear(dictName) }
            }
            show()
        }
    }

    /** 清空一本 userdb：JNI 侧先让引擎关闭库再删目录，失败时把原因原样告诉用户。 */
    private fun clear(dictName: String) {
        if (busy) return
        val ctx = requireContext()
        lifecycleScope.launch {
            busy = true
            rerender()
            val result = UserDictManager.clearUserDict(dictName)
            busy = false
            result
                .onSuccess { removed ->
                    ctx.toast(if (removed) "已清空 $dictName" else "$dictName 本来就没有记录")
                }
                .onFailure { error ->
                    ctx.toast(error.message ?: "清空失败，自动学习未改动")
                }
            load()
        }
    }

    /** 导入一个纯文本用户词典：按行合并进这本 userdb，返回真正新增的条数。 */
    private fun importFrom(
        dictName: String,
        doc: StorageDocument,
    ) {
        val ctx = requireContext()
        lifecycleScope.launch {
            try {
                val imported = StorageAccess.readFile(doc.uri) { ins ->
                    UserDictManager.importUserDict(ins, dictName, doc.name).getOrThrow()
                }
                ctx.toast(ctx.getString(R.string.import_n_entries, imported))
                load()
            } catch (e: Exception) {
                ctx.importErrorDialog(e)
            }
        }
    }

    /** 用另一台设备/上一次的快照覆盖合并回引擎；快照名决定写回哪一本 userdb。 */
    private fun restoreSnapshot() {
        val ctx = requireContext()
        lifecycleScope.launch {
            val picked = storageAccess.pickFile(mimeTypes = arrayOf("text/plain")) ?: return@launch
            try {
                val restored = StorageAccess.readFile(picked.uri) { ins ->
                    UserDictManager.restoreUserDict(ins, picked.name).isSuccess
                }
                if (restored) ctx.toast(ctx.getString(R.string.restored_from_x, picked.name)) else ctx.toast("恢复失败")
                load()
            } catch (e: Exception) {
                ctx.importErrorDialog(e)
            }
        }
    }

    private companion object {
        /** 统计磁盘占用时最多看这么多文件：userdb 就是几个 `.ldb`/`LOG`，正常远小于此。 */
        const val MAX_COUNTED_FILES = 600

        /** 小于这个体积才为「条数」导出一次临时文件，避免大库被整本复制。 */
        const val COUNT_EXPORT_LIMIT_BYTES = 4L * 1024 * 1024
    }
}
