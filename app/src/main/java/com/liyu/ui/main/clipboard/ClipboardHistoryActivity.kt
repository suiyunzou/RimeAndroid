/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.ui.main.clipboard

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.view.ContextThemeWrapper
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.liyu.ime.R
import com.liyu.data.db.ClipboardHelper
import com.liyu.data.db.DatabaseBean
import com.liyu.data.prefs.AppPrefs
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.ChevronDrawable
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsKitDrawables
import com.liyu.ui.settingskit.SettingsDialogs
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.ui.settingskit.SettingsTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/** A history-first clipboard destination with search and filters that reappear on a reverse scroll. */
class ClipboardHistoryActivity : FragmentActivity() {
    private lateinit var palette: Palette
    private lateinit var root: LinearLayout
    private lateinit var search: EditText
    private lateinit var regexButton: TextView
    private lateinit var caseButton: TextView
    private lateinit var filterRow: LinearLayout
    private lateinit var paused: TextView
    private lateinit var status: TextView
    private lateinit var empty: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var selectionBar: LinearLayout
    private lateinit var selectionLabel: TextView
    private lateinit var selectionDelete: TextView
    private lateinit var adapter: ClipboardHistoryAdapter
    private var options = ClipboardHistoryQuery.Options()
    private var records = emptyList<DatabaseBean>()
    private var visibleMatches = emptyList<ClipboardHistoryQuery.Match>()
    private var selectedIds = linkedSetOf<Int>()
    private var selecting = false
    private var searchJob: Job? = null

    override fun onCreate(state: Bundle?) {
        val dark = when (AppPrefs.defaultInstance().advanced.uiMode.getValue()) {
            AppPrefs.Advanced.UiMode.DARK -> true
            AppPrefs.Advanced.UiMode.LIGHT -> false
            else -> SettingsPalette.isNightMode(this)
        }
        setTheme(if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(state)
        palette = Palette.of(dark)
        if (state != null) {
            options = ClipboardHistoryQuery.Options(
                text = state.getString("query").orEmpty(),
                regex = state.getBoolean("regex"), caseSensitive = state.getBoolean("case"),
                pinnedOnly = state.getBoolean("pinned"),
                period = ClipboardHistoryQuery.Period.entries.getOrElse(state.getInt("period")) { ClipboardHistoryQuery.Period.ALL },
            )
            selecting = state.getBoolean("selecting")
            selectedIds.addAll(state.getIntArray("selected")?.toList().orEmpty())
        }
        buildPage()
        lifecycleScope.launch {
            ClipboardHelper.observeHistory().collect {
                records = it
                searchRecords()
            }
        }
        onBackPressedDispatcher.addCallback(this) {
            if (selecting) endSelection() else finish()
        }
    }

    private fun dp(value: Int) = SettingsPalette.dp(this, value)

    private fun buildPage() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            fitsSystemWindows = true
            isFocusableInTouchMode = true
        }
        val right = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        right.addView(icon(R.drawable.ic_baseline_settings_24, "剪贴板设置") { openSettings() }, LinearLayout.LayoutParams(dp(42), dp(42)))
        right.addView(icon(R.drawable.ic_baseline_more_horiz_24, "管理历史记录") { managementMenu(it) }, LinearLayout.LayoutParams(dp(42), dp(42)))
        root.addView(SettingsTopBar.create(this, "剪贴板", palette, { onBackPressedDispatcher.onBackPressed() }, right), LinearLayout.LayoutParams(-1, dp(58)))

        val sticky = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(8))
            setBackgroundColor(palette.background)
        }
        val searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(50)
            setPadding(dp(10), dp(2), dp(3), dp(2))
            background = SettingsKitDrawables.rounded(this@ClipboardHistoryActivity, palette.group, 24)
        }
        searchBar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_baseline_search_24)
            setColorFilter(palette.muted)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(21), dp(21)).apply { rightMargin = dp(7) })
        search = EditText(this).apply {
            setSingleLine(true)
            textSize = 15f
            setTextColor(palette.ink)
            setHintTextColor(palette.muted)
            hint = "搜索文本或正则…"
            contentDescription = "搜索剪贴板历史"
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            filters = arrayOf(InputFilter.LengthFilter(512))
            setPadding(0, dp(8), 0, dp(8))
            setText(options.text)
            doAfterTextChanged {
                options = options.copy(text = it?.toString().orEmpty())
                searchRecords()
            }
            setOnEditorActionListener { view, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    view.clearFocus()
                    root.requestFocus()
                    (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                        ?.hideSoftInputFromWindow(view.windowToken, 0)
                    true
                } else {
                    false
                }
            }
        }
        searchBar.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        regexButton = searchToggle(".*", "正则表达式") {
            options = options.copy(regex = !options.regex)
            refreshSearchButtons()
            searchRecords()
        }
        caseButton = searchToggle("Aa", "区分大小写") {
            options = options.copy(caseSensitive = !options.caseSensitive)
            refreshSearchButtons()
            searchRecords()
        }
        searchBar.addView(regexButton, LinearLayout.LayoutParams(-2, -2))
        searchBar.addView(caseButton, LinearLayout.LayoutParams(-2, -2))
        sticky.addView(searchBar, LinearLayout.LayoutParams(-1, -2))
        filterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sticky.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(filterRow)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        paused = TextView(this).apply {
            text = "已暂停记录新的剪贴板内容  ·  去设置"
            textSize = 13f
            setTextColor(palette.muted)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = SettingsKitDrawables.rounded(this@ClipboardHistoryActivity, palette.track, 14)
            isClickable = true; isFocusable = true
            setOnClickListener { openSettings() }
        }
        sticky.addView(paused, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        status = TextView(this).apply {
            text = "正在载入记录…"
            textSize = 12f; setTextColor(palette.muted)
            setPadding(dp(3), dp(7), dp(3), 0)
        }
        sticky.addView(status, LinearLayout.LayoutParams(-1, -2))
        val appBar = AppBarLayout(ContextThemeWrapper(this, R.style.Theme_TrimeAppTheme)).apply {
            setBackgroundColor(palette.background)
            stateListAnimator = null
            addView(sticky, AppBarLayout.LayoutParams(-1, -2).apply {
                scrollFlags = AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL or
                    AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS or
                    AppBarLayout.LayoutParams.SCROLL_FLAG_SNAP
            })
        }

        adapter = ClipboardHistoryAdapter(palette, ::activateRecord, ::recordMenu, ::togglePin, ::deleteRecord)
        recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ClipboardHistoryActivity)
            adapter = this@ClipboardHistoryActivity.adapter
            itemAnimator = null
            clipToPadding = false
            setPadding(0, 0, 0, dp(20))
            contentDescription = "剪贴板历史记录列表"
        }
        empty = TextView(this).apply {
            textSize = 16f
            setTextColor(palette.muted)
            gravity = Gravity.CENTER
            setPadding(dp(30), dp(30), dp(30), dp(30))
            visibility = View.GONE
        }
        root.addView(CoordinatorLayout(this).apply {
            addView(appBar, CoordinatorLayout.LayoutParams(-1, -2))
            addView(FrameLayout(this@ClipboardHistoryActivity).apply {
                addView(recycler, FrameLayout.LayoutParams(-1, -1))
                addView(empty, FrameLayout.LayoutParams(-1, -1))
            }, CoordinatorLayout.LayoutParams(-1, -1).apply {
                behavior = AppBarLayout.ScrollingViewBehavior()
            })
        }, LinearLayout.LayoutParams(-1, 0, 1f))

        selectionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(6))
            setBackgroundColor(palette.group)
        }
        selectionLabel = TextView(this).apply { textSize = 14f; setTextColor(palette.ink) }
        selectionBar.addView(selectionLabel, LinearLayout.LayoutParams(0, -2, 1f))
        selectionBar.addView(pill("全选", "全选当前结果") { selectAllVisible() }, LinearLayout.LayoutParams(-2, -2))
        selectionDelete = pill("删除", "删除所选记录") { deleteSelected() }.apply { setTextColor(if (palette.dark) 0xFFFF9999.toInt() else 0xFFB32929.toInt()) }
        selectionBar.addView(selectionDelete, LinearLayout.LayoutParams(-2, -2))
        selectionBar.addView(pill("完成", "退出批量选择") { endSelection() }, LinearLayout.LayoutParams(-2, -2))
        root.addView(selectionBar, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        window.statusBarColor = if (!palette.dark && Build.VERSION.SDK_INT < 23) 0xFF30343A.toInt() else palette.background
        window.navigationBarColor = if (!palette.dark && Build.VERSION.SDK_INT < 26) 0xFF30343A.toInt() else palette.background
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (!palette.dark) {
            (if (Build.VERSION.SDK_INT >= 23) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0) or
                (if (Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        } else 0
        refreshSearchButtons()
        refreshFilters()
        refreshSelection()
        root.requestFocus()
    }

    private fun icon(resource: Int, description: String, action: (View) -> Unit): ImageView = ImageView(this).apply {
        setImageResource(resource)
        setColorFilter(palette.ink)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = ClipboardHistoryStyle.surface(this@ClipboardHistoryActivity, palette)
        contentDescription = description
        isClickable = true; isFocusable = true
        setOnClickListener(action)
    }

    private fun pill(label: String, description: String = label, action: () -> Unit): TextView = TextView(this).apply {
        text = label; textSize = 14f
        setTextColor(palette.muted)
        gravity = Gravity.CENTER
        minimumHeight = dp(44); minimumWidth = dp(42)
        setPadding(dp(11), dp(5), dp(11), dp(5))
        contentDescription = description
        isClickable = true; isFocusable = true
        background = ClipboardHistoryStyle.surface(this@ClipboardHistoryActivity, palette)
        setOnClickListener { action() }
    }

    private fun searchToggle(label: String, description: String, action: () -> Unit): TextView =
        pill(label, description, action).apply {
            setSingleLine(true)
            minimumWidth = dp(44)
            setPadding(dp(4), dp(5), dp(4), dp(5))
        }

    private fun tintPill(view: TextView, selected: Boolean) {
        view.isSelected = selected
        view.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        view.setTextColor(if (selected) ClipboardHistoryStyle.accent(palette) else palette.muted)
        view.background = ClipboardHistoryStyle.surface(this, palette, selected)
    }

    private fun refreshSearchButtons() {
        tintPill(regexButton, options.regex)
        regexButton.contentDescription = if (options.regex) "正则表达式，已开启" else "正则表达式，已关闭"
        tintPill(caseButton, options.caseSensitive)
        caseButton.contentDescription = if (options.caseSensitive) "区分大小写，已开启" else "区分大小写，已关闭"
    }

    private fun refreshFilters() {
        filterRow.removeAllViews()
        val pinned = pill("已固定", "仅显示固定记录") {
            options = options.copy(pinnedOnly = !options.pinnedOnly)
            refreshFilters(); searchRecords()
        }
        tintPill(pinned, options.pinnedOnly)
        filterRow.addView(pinned, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(5) })
        val timeLabel = when (options.period) {
            ClipboardHistoryQuery.Period.ALL -> "时间"
            ClipboardHistoryQuery.Period.TODAY -> "今天"
            ClipboardHistoryQuery.Period.WEEK -> "近7天"
        }
        val time = pill(timeLabel, "按时间筛选：$timeLabel", ::timeMenu).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                null, null, ChevronDrawable(palette.muted, dp(10), dp(6), 1.4f * resources.displayMetrics.density, down = true), null,
            )
            compoundDrawablePadding = dp(6)
        }
        tintPill(time, options.period != ClipboardHistoryQuery.Period.ALL)
        filterRow.addView(time, LinearLayout.LayoutParams(-2, -2))
    }

    private fun timeMenu() {
        SettingsDialogs.choose(this, "按时间筛选", listOf("不限时间", "今天", "近 7 天"), options.period.ordinal) { index ->
            options = options.copy(period = ClipboardHistoryQuery.Period.entries[index])
            refreshFilters()
            searchRecords()
        }
    }

    private fun searchRecords() {
        if (!::adapter.isInitialized) return
        searchJob?.cancel()
        val requestedOptions = options
        val requestedRecords = records
        searchJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                ClipboardHistoryQuery.filter(requestedRecords, requestedOptions, keepGoing = { job.isActive })
            }
            visibleMatches = result.matches
            selectedIds.retainAll(result.matches.map { it.bean.id }.toSet())
            val feed = ArrayList<ClipboardFeedItem>()
            val days = ClipboardHistoryQuery.calendarDays()
            var group: String? = null
            result.matches.forEach { match ->
                val label = ClipboardHistoryQuery.group(match.bean, days)
                if (label != group) { feed.add(ClipboardFeedItem.Header(label)); group = label }
                feed.add(ClipboardFeedItem.Record(match))
            }
            adapter.submitList(feed)
            status.text = result.error ?: "${result.matches.size} 条记录"
            status.setTextColor(if (result.error != null) {
                if (palette.dark) 0xFFFFA0A0.toInt() else 0xFFB12828.toInt()
            } else palette.muted)
            empty.visibility = if (result.matches.isEmpty()) View.VISIBLE else View.GONE
            empty.text = when {
                result.error != null -> "请修改搜索表达式"
                requestedOptions.text.isNotEmpty() || requestedOptions.pinnedOnly || requestedOptions.period != ClipboardHistoryQuery.Period.ALL -> "没有匹配的记录"
                else -> "暂无历史记录\n复制文本后会显示在这里"
            }
            refreshSelection()
        }
    }

    private fun openSettings() { startActivity(Intent(this, ClipboardPreferencesActivity::class.java)) }

    private fun activateRecord(bean: DatabaseBean) {
        if (selecting) {
            if (!selectedIds.add(bean.id)) selectedIds.remove(bean.id)
            refreshSelection()
        } else {
            copy(bean)
        }
    }

    private fun copy(bean: DatabaseBean) {
        lifecycleScope.launch {
            val copied = ClipboardHelper.copyToClipboard(bean)
            if (copied) root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            Toast.makeText(this@ClipboardHistoryActivity, if (copied) "已复制" else "无法复制这条记录", Toast.LENGTH_SHORT).show()
        }
    }

    private fun togglePin(bean: DatabaseBean) {
        lifecycleScope.launch {
            if (bean.pinned) ClipboardHelper.unpin(bean.id) else ClipboardHelper.pin(bean.id)
        }
    }

    private fun recordMenu(anchor: View, bean: DatabaseBean) {
        PopupMenu(this, anchor).apply {
            menu.add("复制文本").setOnMenuItemClickListener { copy(bean); true }
            menu.add(if (bean.pinned) "取消固定" else "固定").setOnMenuItemClickListener { togglePin(bean); true }
            menu.add("批量选择").setOnMenuItemClickListener {
                selecting = true; selectedIds.add(bean.id); refreshSelection(); true
            }
            menu.add("删除").setOnMenuItemClickListener { deleteRecord(bean); true }
            show()
        }
    }

    private fun managementMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(if (selecting) "取消批量选择" else "批量选择").setOnMenuItemClickListener {
                if (selecting) endSelection() else { selecting = true; refreshSelection() }; true
            }
            if (selecting) {
                menu.add("全选当前结果").setOnMenuItemClickListener { selectAllVisible(); true }
                menu.add("删除所选记录").setOnMenuItemClickListener { deleteSelected(); true }
            }
            menu.add("清除搜索条件").setOnMenuItemClickListener {
                options = ClipboardHistoryQuery.Options()
                search.setText("")
                refreshSearchButtons(); refreshFilters(); searchRecords(); true
            }
            menu.add("清空历史").setOnMenuItemClickListener {
                ClipboardHistoryActions.confirmClear(this@ClipboardHistoryActivity); true
            }
            show()
        }
    }

    private fun selectAllVisible() {
        val ids = visibleMatches.map { it.bean.id }
        if (selectedIds.containsAll(ids)) selectedIds.clear() else selectedIds.addAll(ids)
        selecting = true
        refreshSelection()
    }

    private fun endSelection() {
        selecting = false; selectedIds.clear(); refreshSelection()
    }

    private fun refreshSelection() {
        selectionBar.visibility = if (selecting) View.VISIBLE else View.GONE
        selectionLabel.text = "已选 ${selectedIds.size} 条"
        selectionDelete.isEnabled = selectedIds.isNotEmpty()
        selectionDelete.alpha = if (selectedIds.isNotEmpty()) 1f else 0.4f
        adapter.selection(selecting, selectedIds)
    }

    private fun deleteRecord(bean: DatabaseBean) {
        GlassDialog.confirm(this, "删除这条记录？",
            (if (bean.pinned) "这条记录已固定。\n" else "") + "只删除历史中的这条文字记录，已复制到系统剪贴板的内容不受影响。",
            "删除") { lifecycleScope.launch { ClipboardHelper.delete(bean.id) } }
    }

    private fun deleteSelected() {
        val ids = selectedIds.toList()
        if (ids.isEmpty()) return
        val pinned = records.count { it.id in selectedIds && it.pinned }
        val note = if (pinned > 0) "，包含 $pinned 条固定记录" else ""
        GlassDialog.confirm(this, "删除 ${ids.size} 条记录？",
            "将删除所选历史$note。已复制到系统剪贴板的内容不受影响。", "删除") {
            lifecycleScope.launch {
                ClipboardHelper.deleteMany(ids)
                endSelection()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::paused.isInitialized) paused.visibility = if (AppPrefs.defaultInstance().clipboard.clipboardListening.getValue()) View.GONE else View.VISIBLE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // onResume can run before Android grants foreground clipboard access.
        if (hasFocus) ClipboardHelper.refreshCurrentClip()
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putString("query", options.text)
        out.putBoolean("regex", options.regex); out.putBoolean("case", options.caseSensitive)
        out.putBoolean("pinned", options.pinnedOnly)
        out.putInt("period", options.period.ordinal)
        out.putBoolean("selecting", selecting); out.putIntArray("selected", selectedIds.toIntArray())
        super.onSaveInstanceState(out)
    }
}
