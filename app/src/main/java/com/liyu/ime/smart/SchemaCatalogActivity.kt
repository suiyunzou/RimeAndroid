// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.widget.ScrollView
import android.widget.TextView
import com.liyu.core.data.DataManager
import com.liyu.daemon.RimeDaemon
import com.liyu.daemon.RimeSession
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsKitActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

/** 公开方案目录；与已有方案及个人学习数据隔离。 */
class SchemaCatalogActivity : SettingsKitActivity() {
    private val tasks = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val schemes by lazy { ManagedSchemaCatalog.load(assets) }
    private val store by lazy { ManagedSchemaStore(DataManager.userDataDir, File(filesDir, "schema-catalog")) }
    private val detail get() = schemes.firstOrNull { it.id == intent.getStringExtra("schema_id") }
    private var selected = ""
    private var busy = false
    private var committing = false
    private var message = ""
    private var progressLabel: TextView? = null
    private var activeJob: Job? = null

    override fun pageTitle() = detail?.name ?: "公开输入方案"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        refreshSelection()
    }

    override fun onResume() {
        super.onResume()
        if (!busy) refreshSelection()
    }

    override fun onDestroy() {
        // Downloads cancel; a publication/deployment already started finishes or rolls back atomically.
        tasks.cancel()
        super.onDestroy()
    }

    private fun refreshSelection() {
        tasks.launch {
            val name = "catalog-read-${UUID.randomUUID()}"
            val session = RimeDaemon.createSession(name)
            try {
                selected = session.runOnReady { selectedSchemaId() }
                if (!isDestroyed && !busy) rerender()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            } finally { RimeDaemon.destroySession(name) }
        }
    }

    override fun buildPage(builder: SettingsBuilder) {
        progressLabel = null
        builder.space(7)
        val item = detail
        if (item == null) {
            val list = builder.group()
            schemes.forEach { scheme ->
                val receipt = runCatching { store.read(scheme.id) }.getOrNull()
                val status = when {
                    selected == scheme.id -> "正在使用"
                    receipt?.ready == true -> "已安装"
                    receipt != null -> "待恢复"
                    else -> formatBytes(scheme.downloadBytes)
                }
                builder.row(list, scheme.name, status) {
                    startActivity(Intent(this, SchemaCatalogActivity::class.java).putExtra("schema_id", scheme.id))
                }
            }
            val local = builder.group()
            builder.row(local, "从文件导入词条", "保留原有导入流程") {
                startActivity(Intent(this, WordLibraryActivity::class.java))
            }
        } else {
            // 说明与输入示例收进 ⓘ：正文不再占屏，需要时点开看。
            val info = builder.group()
            builder.row(info, "来源", item.source) { openSource(item.sourceUrl) }
            builder.row(info, "版本", item.version)
            builder.row(info, "码表条目", "${item.entries} 条")
            builder.row(info, "下载大小", formatBytes(item.downloadBytes))
            builder.row(info, "许可", item.license) { showLicense(item) }
            builder.infoRow(info, "说明") { GlassDialog.info(this, item.name, item.description) }
            builder.infoRow(info, "输入示例") { GlassDialog.info(this, "输入示例", item.example) }
            val receipt = runCatching { store.read(item.id) }.getOrElse {
                message = it.message ?: "安装记录无法读取"
                null
            }
            val actions = builder.group()
            if (receipt == null) {
                builder.row(actions, "下载并安装") { install(item) }.isEnabled = !busy
            } else if (!receipt.ready) {
                builder.row(actions, "清理未完成的安装", summary = "上次安装未完成") { clearPending(receipt) }.isEnabled = !busy
            } else {
                builder.row(actions, if (selected == item.id) "正在使用" else "使用此方案", "全键盘") { use(item) }.isEnabled = !busy
                builder.row(actions, "移除方案", "保留学习记录") {
                    AlertDialog.Builder(this).setTitle("移除${item.name}")
                        .setMessage("仅移除本目录安装的方案与码表。个人词条和学习记录保留；正在使用时先切回其他可用方案。")
                        .setNegativeButton("取消", null).setPositiveButton("移除") { _, _ -> remove(receipt) }.show()
                }.isEnabled = !busy
            }
        }
        if (busy || message.isNotEmpty()) {
            progressLabel = builder.note(if (busy) message.ifEmpty { "正在准备…" } else message)
            if (busy && !committing) builder.row(builder.group(), "取消下载") { activeJob?.cancel() }
        }
    }

    private fun openSource(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { message = "无法打开来源页面"; rerender() }
    }

    private fun showLicense(scheme: CatalogScheme) {
        val text = assets.open(scheme.licenseAsset).bufferedReader().use { it.readText() } +
            if (scheme.kind == "yi") "" else "\n\n" + assets.open("schema_catalog_licenses/essay.txt").bufferedReader().use { it.readText() }
        val content = TextView(this).apply { this.text = text; textSize = 13f; setPadding(dp(20), dp(12), dp(20), dp(12)); setTextIsSelectable(true) }
        AlertDialog.Builder(this).setTitle(scheme.license).setView(ScrollView(this).apply { addView(content) }).setPositiveButton("关闭", null).show()
    }

    private fun operation(action: suspend (RimeSession) -> Unit) {
        if (busy) return
        if (!operations.tryLock()) { message = "另一项方案操作仍在进行，请稍后重试"; rerender(); return }
        busy = true
        committing = false
        message = "正在准备…"
        rerender()
        activeJob = tasks.launch {
            val name = "catalog-change-${UUID.randomUUID()}"
            var session: RimeSession? = null
            try { val created = RimeDaemon.createSession(name); session = created; action(created) }
            catch (cancelled: CancellationException) {
                if (!committing) message = "已取消下载，原有方案与个人数据未改动"
            }
            catch (error: Exception) { message = error.message ?: "操作未完成，个人数据已保留" }
            finally {
                if (session != null) RimeDaemon.destroySession(name)
                busy = false
                committing = false
                operations.unlock()
                if (!isDestroyed) rerender()
            }
        }
    }

    private data class EngineState(val enabled: List<String>, val selected: String, val ascii: Boolean)
    private suspend fun snapshot(session: RimeSession) = session.runOnReady { EngineState(enabledSchemata().map { it.id }, selectedSchemaId(), getRuntimeOption("ascii_mode")) }
    private suspend fun restoreEngine(session: RimeSession, state: EngineState) = session.runOnReady {
        check(setEnabledSchemata(state.enabled.toTypedArray())) { "无法恢复原方案列表" }
        deploy()
        if (state.selected.isNotBlank()) check(selectSchema(state.selected)) { "无法恢复原输入方案" }
        setRuntimeOption("ascii_mode", state.ascii)
    }

    private fun beginCommit() { committing = true; message = "正在部署，请稍候…"; if (!isDestroyed) rerender() }

    private fun install(scheme: CatalogScheme) = operation { session ->
        var lastProgress = 0L
        val data = ManagedSchemaCatalog.download(scheme) { done, total ->
            val now = SystemClock.elapsedRealtime()
            if (now - lastProgress > 150 || done == total) {
                lastProgress = now
                runOnUiThread {
                    if (!isDestroyed && busy && !committing) {
                        message = "正在下载 ${formatBytes(done)} / ${formatBytes(total)}"
                        progressLabel?.text = message
                    }
                }
            }
        }
        coroutineContext.ensureActive()
        if (scheme.kind != "yi") {
            val customVocabulary = File(DataManager.userDataDir, "essay.txt")
            val vocabulary = if (customVocabulary.exists()) customVocabulary else File(DataManager.sharedDataDir, "essay.txt")
            require(vocabulary.isFile && vocabulary.length() > 0) { "通用词频资源缺失或为空，未安装方案；请先修复基础资源" }
        }
        beginCommit()
        withContext(NonCancellable) {
            val before = snapshot(session)
            var receipt: ManagedSchemaStore.Receipt? = null
            var engineTouched = false
            try {
                val license = assets.open(scheme.licenseAsset).use { it.readBytes() }
                receipt = withContext(Dispatchers.IO) { store.install(scheme, data, license) }
                session.runOnReady {
                    engineTouched = true
                    check(setEnabledSchemata((before.enabled + scheme.id).distinct().toTypedArray())) { "无法启用下载方案" }
                    deploy()
                    check(selectSchema(scheme.id) && selectedSchemaId() == scheme.id) { "方案部署失败" }
                    clearComposition()
                    if (before.selected.isNotBlank()) check(selectSchema(before.selected)) { "无法返回原输入方案" }
                    setRuntimeOption("ascii_mode", before.ascii)
                }
                withContext(Dispatchers.IO) { store.complete(requireNotNull(receipt)) }
                selected = before.selected
                message = "已安装；点击“使用此方案”开始输入"
            } catch (error: Exception) {
                val recovery = mutableListOf<String>()
                receipt?.let { owned -> runCatching { withContext(Dispatchers.IO) { store.rollbackInstall(owned) } }.onFailure { recovery += it.message.orEmpty() } }
                if (engineTouched) runCatching { restoreEngine(session, before) }.onFailure { recovery += it.message.orEmpty() }
                if (recovery.isNotEmpty()) throw IOExceptionWithRecovery(error, recovery)
                throw IllegalStateException("安装失败，已恢复原方案：${error.message}", error)
            }
        }
    }

    private fun use(scheme: CatalogScheme) = operation { session ->
        beginCommit()
        withContext(NonCancellable) {
            val before = snapshot(session)
            val prefs = SmartInputPrefs(this@SchemaCatalogActivity)
            val oldLayout = prefs.layout
            try {
                val receipt = requireNotNull(store.read(scheme.id)) { "方案尚未安装" }
                withContext(Dispatchers.IO) { store.verifySources(receipt) }
                session.runOnReady {
                    if (scheme.id !in before.enabled) {
                        check(setEnabledSchemata((before.enabled + scheme.id).distinct().toTypedArray()))
                        deploy()
                    }
                    prefs.layout = "qwerty"
                    check(selectSchema(scheme.id) && selectedSchemaId() == scheme.id) { "方案无法使用" }
                    clearComposition()
                    setRuntimeOption("ascii_mode", false)
                }
                selected = scheme.id
                message = "已使用${scheme.name}，键盘已切为全键盘"
            } catch (error: Exception) {
                prefs.layout = oldLayout
                restoreEngine(session, before)
                throw error
            }
        }
    }

    private fun remove(receipt: ManagedSchemaStore.Receipt) = operation { session ->
        beginCommit()
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) { store.verifySources(receipt) }
            val before = snapshot(session)
            val prefs = SmartInputPrefs(this@SchemaCatalogActivity)
            val oldLayout = prefs.layout
            var removal: ManagedSchemaStore.Removal? = null
            try {
                val fallback = session.runOnReady {
                    val available = availableSchemata().map { it.id }.filter { it != receipt.id }
                    (before.enabled.firstOrNull { it != receipt.id && it in available }
                        ?: available.firstOrNull { it == FlypyLayout.FULL_PINYIN_SCHEMA_ID }
                        ?: available.firstOrNull()) ?: error("没有可用的回退方案，未移除")
                }
                val next = before.enabled.filterNot { it == receipt.id }.ifEmpty { listOf(fallback) }
                val target = if (before.selected == receipt.id) fallback else before.selected
                session.runOnReady {
                    check(setEnabledSchemata(next.toTypedArray())) { "无法更新方案列表" }
                    deploy()
                    check(selectSchema(target) && selectedSchemaId() == target) { "无法安全切回其他方案，未移除" }
                    if (before.selected == receipt.id) { prefs.layout = "qwerty"; setRuntimeOption("ascii_mode", false) }
                }
                removal = withContext(Dispatchers.IO) { store.removeFiles(receipt) }
                session.runOnReady {
                    deploy()
                    check(selectSchema(target) && selectedSchemaId() == target) { "无法保留回退方案，正在恢复" }
                    setRuntimeOption("ascii_mode", if (before.selected == receipt.id) false else before.ascii)
                }
                withContext(Dispatchers.IO) { store.finishRemoval(requireNotNull(removal)) }
                selected = session.runOnReady { selectedSchemaId() }
                message = "已移除方案与下载码表；个人词条和学习记录保留"
            } catch (error: Exception) {
                val recovery = mutableListOf<String>()
                removal?.let { removed -> runCatching { withContext(Dispatchers.IO) { store.restore(removed) } }.onFailure { recovery += it.message.orEmpty() } }
                runCatching { restoreEngine(session, before) }.onFailure { recovery += it.message.orEmpty() }
                prefs.layout = oldLayout
                if (recovery.isNotEmpty()) throw IOExceptionWithRecovery(error, recovery)
                throw IllegalStateException("移除未完成，已恢复原方案：${error.message}", error)
            }
        }
    }

    private fun clearPending(receipt: ManagedSchemaStore.Receipt) = operation { session ->
        beginCommit()
        withContext(NonCancellable) {
            val state = snapshot(session)
            require(receipt.id !in state.enabled && state.selected != receipt.id) { "未完成方案仍已启用，请先在方案管理中停用后重试" }
            withContext(Dispatchers.IO) { store.rollbackInstall(receipt) }
            message = "已清理未完成安装，可重新下载"
        }
    }

    private class IOExceptionWithRecovery(cause: Exception, details: List<String>) : IllegalStateException("操作未完成；恢复时发现变化，已保留相关文件：${details.joinToString("；")}", cause)
    companion object { private val operations = Mutex() }
}
