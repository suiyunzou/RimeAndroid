// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.system.Os
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.liyu.core.data.DataManager
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsKitActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 已下载公开词包的词条页：搜索、逐条删除，查看体验与「我的词条」一致。
 *
 * 数据只碰 `smart_packs/<id>.tsv` 与 `smart_packs.json`：[PackEntryFile] 按原始行改写词包，
 * [PackStore.recordLocalEdit] 回写新的 bytes/sha256 但保留 version/title/installedAt，
 * 于是「检查更新」仍只按 version 判断，不会把本地删过词条的包当成坏包重下。
 *
 * 顶栏沿用设置页统一组件：基类 [SettingsKitActivity] 用 `SettingsTopBar.create(this,
 * pageTitle(), palette, { finish() })` 生成，标题是入口传进来的词包名，为空时显示「查看词条」。
 *
 * 大文件：解析是全量的（词包最大 8 MB），但列表只铺分页视图 —— 一页 100 行，
 * 最多 1000 行，再多就让用户用搜索收窄，避免把几万行 View 塞进一个 ScrollView。
 * 所有文件读写都在 `Dispatchers.IO`，主线程只更新视图。
 */
class PackEntriesActivity : SettingsKitActivity() {
    private val tasks = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val packs by lazy {
        PackStore(DataManager.userDataDir) { from, to -> Os.rename(from.absolutePath, to.absolutePath) }
    }

    private var packId = ""
    private var packTitle = ""
    private var document: PackEntryFile.Document? = null
    private var record: PackStore.InstalledPack? = null

    private var loading = true
    private var busy = false
    private var failure = ""
    private var statusLine = ""
    private var statusIsFailure = false

    private var query = ""
    private var visible = emptyList<PackEntryFile.Entry>()
    private var page = PAGE_SIZE
    private var filterJob: Job? = null

    private var listCard: LinearLayout? = null

    override fun onCreate(state: Bundle?) {
        // 基类 onCreate 里就会用 pageTitle() 建顶栏，标题必须在 super 之前取出来。
        packId = intent?.getStringExtra(EXTRA_PACK_ID).orEmpty()
        packTitle = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
        query = state?.getString(KEY_QUERY).orEmpty()
        super.onCreate(state)
        loadDocument()
    }

    override fun onDestroy() {
        tasks.cancel()
        super.onDestroy()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString(KEY_QUERY, query)
    }

    override fun pageTitle(): String = packTitle.ifBlank { "查看词条" }

    override fun buildPage(builder: SettingsBuilder) {
        builder.space(7)
        val searchCard = builder.group()
        searchCard.addView(
            buildSearchInput(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)),
        )

        builder.space(12)
        listCard = builder.group()
        builder.space(8)
        builder.note("删除只改这份词包的本地文件，点「删除」立即生效，无需重启输入法。")
        renderList()
    }

    /** 搜索框：一张卡里一个无下划线的输入框，输入即筛（带 120 ms 防抖）。 */
    private fun buildSearchInput(): EditText =
        EditText(this).apply {
            setSingleLine(true)
            textSize = 17f
            hint = "搜索词条或编码"
            setTextColor(palette.ink)
            setHintTextColor(palette.muted)
            setPadding(dp(16), 0, dp(16), 0)
            background = null
            isVerticalScrollBarEnabled = false
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            contentDescription = "搜索词条或编码"
            setText(query)
            setSelection(text.length)
            addTextChangedListener(
                object : TextWatcher {
                    override fun beforeTextChanged(
                        value: CharSequence?,
                        start: Int,
                        count: Int,
                        after: Int,
                    ) = Unit

                    override fun onTextChanged(
                        value: CharSequence?,
                        start: Int,
                        before: Int,
                        count: Int,
                    ) = Unit

                    override fun afterTextChanged(value: Editable?) {
                        onQueryChanged(value?.toString().orEmpty())
                    }
                },
            )
        }

    private fun onQueryChanged(value: String) {
        if (query == value) return
        query = value
        scheduleFilter(resetPage = true, immediate = false)
    }

    // ------------------------------------------------------------------ 读取

    private fun loadDocument() {
        val problem = when {
            packId.isBlank() -> "缺少词包标识，无法打开词条"
            !PackManifest.isValidId(packId) -> "词包标识无效，无法打开词条"
            else -> ""
        }
        if (problem.isNotEmpty()) {
            loading = false
            failure = problem
            renderList()
            return
        }
        loading = true
        failure = ""
        renderList()
        tasks.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    val document = PackEntryFile.load(packs.targetFile(packId))
                    document to packs.installed(packId)
                }
                this@PackEntriesActivity.document = loaded.first
                record = loaded.second
                loading = false
                scheduleFilter(resetPage = true, immediate = true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                document = null
                loading = false
                failure = error.message ?: "读取词包失败"
                renderList()
            }
        }
    }

    /**
     * 按当前 [query] 重新筛一遍。解析结果留在内存里，筛选放到 IO 线程，主线程只贴视图；
     * 连续输入时前一次任务会被取消，避免旧结果盖掉新结果。
     */
    private fun scheduleFilter(
        resetPage: Boolean,
        immediate: Boolean,
    ) {
        val document = document
        if (document == null) {
            visible = emptyList()
            renderList()
            return
        }
        filterJob?.cancel()
        val query = query
        filterJob = tasks.launch {
            if (!immediate && query.isNotEmpty()) delay(FILTER_DEBOUNCE_MS)
            val matched = withContext(Dispatchers.IO) { document.filter(query) }
            visible = matched
            if (resetPage) page = PAGE_SIZE
            renderList()
        }
    }

    // ------------------------------------------------------------------ 渲染

    private fun renderList() {
        val card = listCard ?: return
        card.removeAllViews()
        val ui = builder

        if (failure.isNotEmpty()) {
            ui.row(card, "读取失败，点此重试", summary = failure, onClick = { loadDocument() })
            return
        }
        if (loading) {
            ui.row(card, "正在读取词条…")
            return
        }
        val document = document ?: return
        val total = document.entries.size
        val shown = minOf(visible.size, page, MAX_RENDERED)
        ui.row(
            card,
            if (query.isBlank()) "共 $total 条" else "${visible.size} / $total 条",
            value = record?.let { "v${it.version}" } ?: "",
            summary = when {
                total == 0 -> "这个词包没有词条"
                query.isBlank() -> "点右侧「删除」逐条移除，立即生效"
                else -> "搜索「${query.trim()}」的结果"
            },
        )
        if (statusLine.isNotEmpty()) card.addView(statusView())

        if (document.entries.isEmpty()) {
            ui.row(card, "暂无词条", summary = "这份词包是空文件，或者只有注释行")
            return
        }
        if (visible.isEmpty()) {
            ui.row(card, "没有匹配的词条", summary = "换个词试试，或清空上方搜索框")
            return
        }
        visible.take(shown).forEach { entry -> addEntryRow(ui, card, entry) }
        if (document.skipped > 0) {
            ui.row(
                card,
                "另有 ${document.skipped} 行格式无法识别",
                summary = "不是「词条<TAB>编码<TAB>权重」的行，引擎也不会读",
            )
        }
        when {
            visible.size <= shown -> Unit
            shown < MAX_RENDERED -> ui.row(
                card,
                "显示更多词条",
                value = "还剩 ${visible.size - shown} 条",
                onClick = {
                    page = minOf(page + PAGE_SIZE, MAX_RENDERED)
                    renderList()
                },
            )
            else -> ui.row(
                card,
                "还有 ${visible.size - shown} 条未显示",
                summary = "用上方搜索定位具体词条",
            )
        }
    }

    private fun addEntryRow(
        ui: SettingsBuilder,
        card: LinearLayout,
        entry: PackEntryFile.Entry,
    ) {
        val weight = entry.weight.ifEmpty { "未标注" }
        val row = ui.row(card, entry.text, summary = "${entry.code}   权重 $weight")
        row.contentDescription = "词条 ${entry.text} ${entry.code} 权重 $weight"
        row.setOnLongClickListener {
            confirmDelete(entry)
            true
        }
        row.addView(
            deleteView(entry),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
    }

    private fun deleteView(entry: PackEntryFile.Entry): TextView =
        TextView(this).apply {
            text = "删除"
            textSize = 15f
            setTextColor(DELETE_COLOR)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), 0, dp(6))
            isClickable = true
            isFocusable = true
            contentDescription = "删除词条 ${entry.text}"
            setOnClickListener { confirmDelete(entry) }
        }

    /** 删除结果行：成功能说明删了哪条，失败给原因，颜色区分。 */
    private fun statusView(): TextView =
        TextView(this).apply {
            text = statusLine
            textSize = 13f
            setTextColor(if (statusIsFailure) DELETE_COLOR else palette.muted)
            setPadding(dp(16), dp(4), dp(14), dp(4))
            contentDescription = statusLine
        }

    // ------------------------------------------------------------------ 删除

    private fun confirmDelete(entry: PackEntryFile.Entry) {
        if (busy) return
        GlassDialog.confirm(this, "删除词条", "${entry.text}    ${entry.code}", "删除") {
            deleteEntry(entry)
        }
    }

    private fun deleteEntry(entry: PackEntryFile.Entry) {
        val document = document ?: return
        if (busy) return
        busy = true
        statusLine = ""
        statusIsFailure = false
        renderList()
        tasks.launch {
            try {
                val edited = withContext(Dispatchers.IO) {
                    val next = document.without(listOf(entry))
                    val edit = PackEntryFile.replace(packs.targetFile(packId), next) { from, to ->
                        Os.rename(from.absolutePath, to.absolutePath)
                    }
                    next to edit
                }
                this@PackEntriesActivity.document = edited.first
                // bytes/sha256 跟着新内容走，version/installedAt/title 保留，JSON 字段集合不变。
                val recorded = withContext(Dispatchers.IO) {
                    runCatching { packs.recordLocalEdit(packId, edited.second.bytes, edited.second.sha256) }
                }
                record = recorded.getOrNull()?.packs?.get(packId) ?: record
                statusIsFailure = recorded.isFailure
                statusLine = if (recorded.isFailure) {
                    "已删除「${entry.text}」，但词包记录未更新：${recorded.exceptionOrNull()?.message ?: "写入失败"}"
                } else {
                    "已删除「${entry.text}」"
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                statusLine = error.message ?: "删除失败，词条未改动"
                statusIsFailure = true
            } finally {
                busy = false
                scheduleFilter(resetPage = false, immediate = true)
            }
        }
    }

    companion object {
        private const val EXTRA_PACK_ID = "pack_id"
        private const val EXTRA_TITLE = "pack_title"
        private const val KEY_QUERY = "query"

        /** 一页 100 行，与「我的词条」的分页步长一致。 */
        private const val PAGE_SIZE = 100

        /** 一次最多铺 1000 行；再多就靠搜索收窄，不把几万行视图塞进 ScrollView。 */
        private const val MAX_RENDERED = 1000

        private const val FILTER_DEBOUNCE_MS = 120L

        /** 系统红：浅色页和深色页上都能看清。 */
        private const val DELETE_COLOR = 0xFFFF3B30.toInt()

        /** 打开某个已安装词包的词条页。 */
        fun start(
            context: Context,
            packId: String,
            title: String,
        ) {
            val intent = Intent(context, PackEntriesActivity::class.java)
                .putExtra(EXTRA_PACK_ID, packId)
                .putExtra(EXTRA_TITLE, title)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
