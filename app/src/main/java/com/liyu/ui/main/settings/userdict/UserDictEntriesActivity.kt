/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main.settings.userdict

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.userdict.UserDictManager
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsDialogs
import com.liyu.ui.settingskit.SettingsKitDrawables
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.ui.settingskit.SettingsTopBar
import com.liyu.util.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「自动学习」里一本 userdb 的词条页：搜索 + 逐条删除。
 *
 * 数据只有一条来源：[UserDictManager.readUserDictEntries]——把 userdb 导成文本再解析
 * （`词条<TAB>编码<TAB>权重`）。引擎为会话加载方案时会把 userdb 一直打开着，导出拿不到
 * LevelDB 锁，所以读取和删除都借一次 [com.liyu.daemon.RimeDaemon.restartRimeAndAwaitReady]
 * 的 `startup()` 之后、第一次建会话之前的窗口：那时 levers 模块已加载、库还没被打开。
 * 代价是每次读取/删除都会重启一次引擎，方案与中英状态由那个函数自己还原。
 *
 * 删除 = [UserDictManager.rewriteUserDict]：整本导出 → 去掉目标那条 → 删 `<词典名>.userdb`
 * → 导回。按钮先确认，成功后就地移除该行；失败把原因原样 toast，并重新读一次库，列表不会
 * 停在「看起来删掉了」的假状态。
 *
 * 导出与导入都是阻塞 JNI，全部交给 [UserDictManager] 的内部 `Dispatchers.IO`；本页发出的
 * 读/写请求包在 `NonCancellable` 里，页面被销毁时不会把「引擎已停、库已删、还没导回」
 * 的半截流程掐断，返回值也只在不销毁时才写回界面。
 */
class UserDictEntriesActivity : Activity() {
    private val tasks = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var palette: Palette
    private var dictName = ""

    private var loading = true
    private var busy = false
    private var destroyed = false
    private var loadError: String? = null
    private var operationText = ""
    private var searchText = ""
    private var entries = emptyList<UserDictManager.UserDictEntry>()
    private var visible = emptyList<UserDictManager.UserDictEntry>()

    private var statusView: TextView? = null
    private var emptyView: TextView? = null
    private var listView: RecyclerView? = null
    private var adapter: EntriesAdapter? = null
    private var filterJob: Job? = null

    private fun dp(value: Int): Int = SettingsPalette.dp(this, value)

    override fun onCreate(state: Bundle?) {
        val dark = resolveDark()
        setTheme(
            if (dark) {
                android.R.style.Theme_Material_NoActionBar
            } else {
                android.R.style.Theme_Material_Light_NoActionBar
            },
        )
        super.onCreate(state)
        dictName = intent.getStringExtra(EXTRA_DICT_NAME)?.trim().orEmpty()
        if (dictName.isEmpty()) {
            finish()
            return
        }
        searchText = state?.getString(STATE_SEARCH).orEmpty()
        palette = Palette.of(dark)
        applyWindowColors()
        setContentView(buildPage())
        load()
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putString(STATE_SEARCH, searchText)
        super.onSaveInstanceState(out)
    }

    override fun onDestroy() {
        destroyed = true
        filterJob?.cancel()
        tasks.cancel()
        super.onDestroy()
    }

    private fun resolveDark(): Boolean =
        when (AppPrefs.defaultInstance().advanced.uiMode.getValue()) {
            AppPrefs.Advanced.UiMode.DARK -> true
            AppPrefs.Advanced.UiMode.LIGHT -> false
            else -> SettingsPalette.isNightMode(this)
        }

    @Suppress("DEPRECATION")
    private fun applyWindowColors() {
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        window.decorView.systemUiVisibility =
            if (!palette.dark && Build.VERSION.SDK_INT >= 26) {
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            } else {
                0
            }
    }

    // ------------------------------------------------------------------ 页面骨架

    private fun buildPage(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(palette.background)
        }
        root.addView(
            SettingsTopBar.create(this, "查看词条", palette, { finish() }),
            LinearLayout.LayoutParams(-1, dp(58)),
        )

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        body.addView(searchBar(), LinearLayout.LayoutParams(-1, -2))
        body.addView(
            TextView(this).apply {
                text = dictName
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.muted)
                setPadding(dp(4), dp(7), dp(4), dp(5))
            },
            LinearLayout.LayoutParams(-1, -2),
        )

        val status = TextView(this).apply {
            textSize = 13.5f
            setTextColor(palette.muted)
            setPadding(dp(4), dp(2), dp(4), dp(6))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.addView(status, LinearLayout.LayoutParams(-1, -2))
        statusView = status

        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@UserDictEntriesActivity)
            itemAnimator = null
            clipToPadding = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            background = SettingsKitDrawables.rounded(this@UserDictEntriesActivity, palette.group, SettingsPalette.RADIUS_GROUP)
            clipToOutline = true
            contentDescription = "词条列表"
            visibility = View.GONE
        }
        val entriesAdapter = EntriesAdapter(palette) { entry -> confirmDelete(entry) }
        list.adapter = entriesAdapter
        body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        listView = list
        adapter = entriesAdapter

        val empty = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(palette.muted)
            setPadding(dp(18), dp(24), dp(18), dp(24))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener { if (loadError != null && !busy) load() }
        }
        body.addView(empty, LinearLayout.LayoutParams(-1, 0, 1f))
        emptyView = empty

        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    /** 搜索框：按词条或编码过滤，输入停下来再算，几千条也不会卡住输入。 */
    private fun searchBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46)
            setPadding(dp(14), dp(2), dp(6), dp(2))
            background = SettingsKitDrawables.rounded(this@UserDictEntriesActivity, palette.group, SettingsPalette.RADIUS_PILL)
        }
        var clearControl: TextView? = null
        val field = EditText(this).apply {
            setSingleLine(true)
            textSize = 15f
            setTextColor(palette.ink)
            setHintTextColor(palette.muted)
            hint = "搜索词条或编码"
            contentDescription = "搜索词条或编码"
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            filters = arrayOf(InputFilter.LengthFilter(64))
            setPadding(0, dp(8), 0, dp(8))
            setText(searchText)
            setSelection(text.length)
            doAfterTextChanged { editable ->
                val next = editable?.toString().orEmpty()
                clearControl?.visibility = if (next.isEmpty()) View.GONE else View.VISIBLE
                if (next == searchText) return@doAfterTextChanged
                searchText = next
                queueFilter()
            }
            setOnEditorActionListener { view, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    view.clearFocus()
                    (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                        ?.hideSoftInputFromWindow(view.windowToken, 0)
                    true
                } else {
                    false
                }
            }
        }
        bar.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
        val clear = TextView(this).apply {
            text = "✕"
            textSize = 15f
            setTextColor(palette.muted)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            contentDescription = "清空搜索"
            isClickable = true
            isFocusable = true
            visibility = if (searchText.isEmpty()) View.GONE else View.VISIBLE
            setOnClickListener { field.setText("") }
        }
        clearControl = clear
        bar.addView(clear, LinearLayout.LayoutParams(-2, -2))
        return bar
    }

    // ------------------------------------------------------------------ 读取

    private fun load() {
        if (busy) return
        loading = true
        loadError = null
        entries = emptyList()
        visible = emptyList()
        adapter?.submit(emptyList())
        refresh()
        tasks.launch {
            // 读取内部会重启一次引擎（模块重新加载、库还没被会话打开）；这段过程不能被页面
            // 销毁打断，否则引擎可能停在还没 startup() 的中间状态。
            val result = withContext(NonCancellable) { UserDictManager.readUserDictEntries(dictName) }
            loading = false
            if (destroyed) return@launch
            result
                .onSuccess { entries = it }
                .onFailure { loadError = it.message ?: "读不到这本词库的词条" }
            visible = filterEntries(entries, searchText)
            adapter?.submit(visible)
            refresh()
        }
    }

    // ------------------------------------------------------------------ 过滤与状态

    private fun queueFilter() {
        filterJob?.cancel()
        filterJob = tasks.launch {
            delay(FILTER_DELAY_MS)
            val query = searchText
            val snapshot = entries
            val matched = withContext(Dispatchers.Default) { filterEntries(snapshot, query) }
            if (query != searchText) return@launch
            visible = matched
            adapter?.submit(matched)
            refresh()
        }
    }

    /** 状态行与空态：加载中 / 读取失败 / 空库 / 搜索无匹配 各有自己的文案，都不假装成功。 */
    private fun refresh() {
        val status = statusView ?: return
        val list = listView ?: return
        val empty = emptyView ?: return
        val error = loadError
        status.text = when {
            busy -> operationText.ifEmpty { "正在处理…" }
            error != null -> error
            loading -> "正在读取词条（输入引擎会重启一次）…"
            searchText.isNotBlank() -> "共 ${entries.size} 条 · 匹配 ${visible.size} 条"
            else -> "共 ${entries.size} 条"
        }
        status.setTextColor(if (error != null) dangerColor(palette) else palette.muted)
        empty.text = when {
            loading -> "正在读取词条（输入引擎会重启一次）…"
            error != null -> "$error\n点这里重试"
            entries.isEmpty() -> "这本词库还没有学习记录"
            searchText.isNotBlank() -> "没有匹配「${searchText.trim()}」的词条"
            else -> "暂无词条"
        }
        empty.isClickable = error != null && !busy
        val showList = error == null && !loading && visible.isNotEmpty()
        list.visibility = if (showList) View.VISIBLE else View.GONE
        empty.visibility = if (showList) View.GONE else View.VISIBLE
    }

    // ------------------------------------------------------------------ 删除

    private fun confirmDelete(entry: UserDictManager.UserDictEntry) {
        if (busy || loading) return
        SettingsDialogs.confirm(
            this,
            "删除这条词条？",
            "「${entry.text}」编码 ${entry.code}\n\n只删这一条，这本词库的其他词条不动。",
            "删除",
        ) { delete(entry) }
    }

    private fun delete(entry: UserDictManager.UserDictEntry) {
        if (busy || loading) return
        busy = true
        operationText = "正在删除「${entry.text}」…"
        refresh()
        tasks.launch {
            val result = withContext(NonCancellable) {
                UserDictManager.rewriteUserDict(dictName) { text, code, _ ->
                    !(text == entry.text && code == entry.code)
                }
            }
            busy = false
            operationText = ""
            if (destroyed) return@launch
            result
                .onSuccess { remaining ->
                    entries = entries.filterNot { it.text == entry.text && it.code == entry.code }
                    visible = filterEntries(entries, searchText)
                    adapter?.submit(visible)
                    refresh()
                    toast("已删除「${entry.text}」，还剩 $remaining 条")
                }
                .onFailure { error ->
                    refresh()
                    toast(error.message ?: "删除失败，词条未改动")
                    // 写回可能已经生效（引擎重启失败），重新读一次才是列表的真状态。
                    load()
                }
        }
    }

    companion object {
        private const val EXTRA_DICT_NAME = "userdict.entries.dict_name"
        private const val STATE_SEARCH = "userdict.entries.search"

        /** 搜索防抖：打字停下这么久才过滤，长列表也不会每次按键都全表扫一遍。 */
        private const val FILTER_DELAY_MS = 120L

        /** 从「自动学习」页打开某本 userdb 的词条页。 */
        fun start(
            context: Context,
            dictName: String,
        ) {
            context.startActivity(
                Intent(context, UserDictEntriesActivity::class.java)
                    .putExtra(EXTRA_DICT_NAME, dictName),
            )
        }

        private fun filterEntries(
            source: List<UserDictManager.UserDictEntry>,
            query: String,
        ): List<UserDictManager.UserDictEntry> {
            val needle = query.trim()
            if (needle.isEmpty()) return source
            return source.filter { it.text.contains(needle, ignoreCase = true) || it.code.contains(needle, ignoreCase = true) }
        }
    }
}

/** 危险操作（删除）的文字色：深色页用浅红，浅色页用深红，两套主题都对得上对比度。 */
private fun dangerColor(palette: Palette): Int =
    if (palette.dark) 0xFFFF8A80.toInt() else 0xFFB12828.toInt()

/**
 * 词条行：左边「词条 / 编码」，右边「权重 + 删除」。
 *
 * 走 RecyclerView 回收，一本几万条的学习记录也只绑定屏幕上那几行。
 */
private class EntriesAdapter(
    private val palette: Palette,
    private val onDelete: (UserDictManager.UserDictEntry) -> Unit,
) : RecyclerView.Adapter<EntriesAdapter.Holder>() {
    private var items: List<UserDictManager.UserDictEntry> = emptyList()

    fun submit(next: List<UserDictManager.UserDictEntry>) {
        if (items == next) return
        items = next
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): Holder = Holder(parent.context, palette, onDelete)

    override fun onBindViewHolder(
        holder: Holder,
        position: Int,
    ) {
        holder.bind(items[position], position == items.lastIndex)
    }

    class Holder(
        context: Context,
        private val palette: Palette,
        private val onDelete: (UserDictManager.UserDictEntry) -> Unit,
    ) : RecyclerView.ViewHolder(LinearLayout(context)) {
        private val root = itemView as LinearLayout
        private val row = LinearLayout(context)
        private val column = LinearLayout(context)
        private val word =
            TextView(context).apply {
                textSize = 17f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        private val code =
            TextView(context).apply {
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, SettingsPalette.dp(context, 2), 0, 0)
            }
        private val weight =
            TextView(context).apply {
                textSize = 13f
                maxLines = 1
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                setPadding(SettingsPalette.dp(context, 10), 0, SettingsPalette.dp(context, 10), 0)
            }
        private val remove =
            TextView(context).apply {
                text = "删除"
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(SettingsPalette.dp(context, 12), SettingsPalette.dp(context, 6), SettingsPalette.dp(context, 12), SettingsPalette.dp(context, 6))
                contentDescription = "删除这条词条"
                isClickable = true
                isFocusable = true
            }
        private val divider = View(context)

        init {
            val pad = SettingsPalette.dp(context, 16)
            root.orientation = LinearLayout.VERTICAL
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(pad, SettingsPalette.dp(context, 10), SettingsPalette.dp(context, 10), SettingsPalette.dp(context, 10))
            row.minimumHeight = SettingsPalette.dp(context, 56)
            row.background = SettingsKitDrawables.pressable(
                context,
                android.graphics.Color.TRANSPARENT,
                0,
                0x14000000 or (palette.ink and 0x00FFFFFF),
            )
            column.orientation = LinearLayout.VERTICAL
            column.addView(word, LinearLayout.LayoutParams(-1, -2))
            column.addView(code, LinearLayout.LayoutParams(-1, -2))
            row.addView(column, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(weight, LinearLayout.LayoutParams(-2, -2))
            row.addView(remove, LinearLayout.LayoutParams(-2, -2))
            root.addView(row, LinearLayout.LayoutParams(-1, -2))
            root.addView(divider, LinearLayout.LayoutParams(-1, 1))

            remove.setTextColor(dangerColor(palette))
            remove.background = SettingsKitDrawables.pressable(
                context,
                if (palette.dark) 0x2AE5484D else 0x1FE5484D,
                SettingsPalette.RADIUS_PILL,
                0x33E5484D,
            )
        }

        fun bind(
            entry: UserDictManager.UserDictEntry,
            last: Boolean,
        ) {
            word.text = entry.text
            word.setTextColor(palette.ink)
            code.text = entry.code
            code.setTextColor(palette.muted)
            weight.text = if (entry.weight.isBlank()) "权重 —" else "权重 ${entry.weight}"
            weight.setTextColor(palette.muted)
            divider.setBackgroundColor(palette.divider)
            divider.visibility = if (last) View.GONE else View.VISIBLE
            row.contentDescription = "词条 ${entry.text}，编码 ${entry.code}，${weight.text}"
            remove.setOnClickListener { onDelete(entry) }
        }
    }
}
