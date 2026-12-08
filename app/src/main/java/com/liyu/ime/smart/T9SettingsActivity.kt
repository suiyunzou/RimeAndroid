// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.os.Bundle
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import com.liyu.daemon.RimeDaemon
import com.liyu.data.prefs.AppPrefs
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.ui.settingskit.SettingsTopBar
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** A focused editor: selection above, the same current keyboard geometry below. */
class T9SettingsActivity : Activity() {
    private val prefs by lazy { T9LayoutPrefs(this) }
    private val uiScope = MainScope()
    private lateinit var palette: Palette
    private lateinit var preview: T9LayoutPreview
    private lateinit var scroll: ScrollView
    private lateinit var undoButton: TextView
    private var selected = "height"
    private var config = T9LayoutConfig()
    private var movedSymbol: Int? = null
    /** 布局撤销栈：只存本页内的改动，最多 [T9LayoutHistory.DEFAULT_LIMIT] 步；拖动高度这类连续手势一次算一步。 */
    private val history = T9LayoutHistory()
    private val sessionName = "T9SettingsActivity"

    override fun onCreate(state: Bundle?) {
        val dark = when (AppPrefs.defaultInstance().advanced.uiMode.getValue()) {
            AppPrefs.Advanced.UiMode.DARK -> true
            AppPrefs.Advanced.UiMode.LIGHT -> false
            else -> SettingsPalette.isNightMode(this)
        }
        setTheme(if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(state)
        palette = Palette.of(dark)
        config = prefs.config
        selected = state?.getString("selected") ?: "height"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(palette.background); fitsSystemWindows = true
        }
        undoButton = TextView(this).apply {
            text = "↶"; textSize = 24f; gravity = Gravity.CENTER; setTextColor(palette.ink)
            minimumWidth = dp(42); isClickable = true; isFocusable = true
            contentDescription = "撤销上一次布局更改"
            setOnClickListener { undo() }
        }
        root.addView(SettingsTopBar.create(this, "九宫格", palette, { finish() }, undoButton), LinearLayout.LayoutParams(-1, dp(58)))
        scroll = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; setPadding(dp(16), dp(6), dp(16), dp(12)) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        preview = T9LayoutPreview(this, palette).apply {
            config = this@T9SettingsActivity.config
            selected = this@T9SettingsActivity.selected
            onSelect = { select(it) }
            onHeight = { save(this@T9SettingsActivity.config.copy(rowHeight = it, square = false), rebuild = false, undoable = false) }
            onSwap = { first, second -> save(this@T9SettingsActivity.config.swap(first, second)); select("function:$second") }
            onPlace = { slot, action ->
                save(this@T9SettingsActivity.config.place(slot, action)); select("function:$slot")
            }
            onBottomHeight = { cell, height ->
                save(this@T9SettingsActivity.config.withBottomHeight(cell, height), rebuild = false, undoable = false)
            }
            onAdjustStart = { pushHistory() }
        }
        root.addView(preview, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(8) })
        setContentView(root)
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        @Suppress("DEPRECATION")
        if (!dark) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        renderOptions()
    }

    private fun dp(value: Int) = SettingsPalette.dp(this, value)

    /**
     * 保存布局。
     *
     * [undoable] = false 用于拖动这类连续手势：撤销点由 [pushHistory] 在手势开始时压一次，
     * 否则一次拖动会塞满撤销栈。
     */
    private fun save(value: T9LayoutConfig, rebuild: Boolean = true, undoable: Boolean = true) {
        if (value == config) {
            if (rebuild) renderOptions()
            return
        }
        if (undoable) pushHistory()
        config = value
        prefs.config = value
        preview.config = value
        if (rebuild) renderOptions()
    }

    /** 记一步撤销点。 */
    private fun pushHistory() {
        history.push(config)
        refreshUndo()
    }

    private fun undo() {
        val previous = history.pop()
        if (previous == null) {
            Toast.makeText(this, "没有可撤销的更改", Toast.LENGTH_SHORT).show()
            return
        }
        config = previous
        prefs.config = previous
        preview.config = previous
        refreshUndo()
        renderOptions()
    }

    private fun refreshUndo() {
        if (!::undoButton.isInitialized) return
        undoButton.isEnabled = history.canUndo
        undoButton.alpha = if (history.canUndo) 1f else .35f
    }

    private fun select(value: String) {
        selected = value
        preview.selected = value
        renderOptions()
        scroll.scrollTo(0, 0)
    }

    private fun renderOptions() {
        val builder = SettingsBuilder(this, palette.dark)
        scroll.removeAllViews()
        scroll.addView(builder.body)
        val tabs = listOf("高度", "侧栏", "功能键")
        builder.segments(tabs, when { selected == "side" -> 1; selected.startsWith("function:") -> 2; else -> 0 }) {
            select(listOf("height", "side", "function:0")[it])
        }
        builder.space(10)
        when {
            selected == "side" -> buildSide(builder)
            selected.startsWith("function:") -> buildFunctions(builder)
            else -> buildHeight(builder)
        }
        builder.space(10)
        val bottom = builder.group()
        builder.row(bottom, "使用九宫格", if (SmartInputPrefs(this).layout == "t9") "已选择" else "") { activate() }
        // 撤销只有顶部 ↶（见 refreshUndo）：这一页曾经还有一行「撤销上一次更改」，与图标重复，已删除。
        builder.row(bottom, "恢复九宫格默认设置") { save(T9LayoutConfig()); select("height") }
        refreshUndo()
    }

    private fun buildHeight(builder: SettingsBuilder) {
        val width = (preview.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) / resources.displayMetrics.density
        val current = config.keyHeight(width).toInt()
        val card = builder.group()
        val stepper = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf("−" to -1, "+" to 1).forEach { (label, amount) ->
            stepper.addView(TextView(this).apply {
                text = label; textSize = 24f; setTextColor(palette.ink); gravity = Gravity.CENTER
                contentDescription = if (amount < 0) "降低按键" else "加高按键"
                isClickable = true; isFocusable = true
                setOnClickListener { save(config.copy(rowHeight = (current + amount).coerceIn(44, 110), square = false)) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        builder.rowWithControl(card, "按键高度 $current dp", stepper)
        builder.space(12)
        builder.segments(listOf("紧凑", "标准", "加高", "方形"), when { config.square -> 3; current <= 52 -> 0; current >= 76 -> 2; else -> 1 }) {
            save(config.copy(rowHeight = listOf(52, 64, 80, current)[it], square = it == 3))
        }
    }

    private fun buildSide(builder: SettingsBuilder) {
        builder.section("宽度")
        builder.segments(listOf("窄", "跟按键", "等宽"), listOf("narrow", "follow", "equal").indexOf(config.sideWidth)) {
            save(config.copy(sideWidth = listOf("narrow", "follow", "equal")[it]))
        }
        builder.space(10)
        builder.segments(listOf("在左", "在右"), if (config.sideOnRight) 1 else 0) { save(config.copy(sideOnRight = it == 1)) }
        builder.section("侧栏符号 ${config.symbols.size}/8")
        val card = builder.group()
        config.symbols.forEachIndexed { index, symbol ->
            val symbolRow = builder.row(card, symbol, if (movedSymbol == index) "选择目标位置" else "调整") {
                val from = movedSymbol
                if (from != null) {
                    val values = config.symbols.toMutableList()
                    val value = values.removeAt(from); values.add(index.coerceAtMost(values.size), value)
                    movedSymbol = null; save(config.copy(symbols = values))
                } else AlertDialog.Builder(this).setTitle(symbol).setItems(arrayOf("移动到…", "替换符号", "移除")) { _, choice ->
                    when (choice) {
                        0 -> { movedSymbol = index; renderOptions() }
                        1 -> chooseSymbol(index)
                        2 -> if (config.symbols.size > 1) save(config.copy(symbols = config.symbols.toMutableList().apply { removeAt(index) }))
                            else Toast.makeText(this, "至少保留一个符号", Toast.LENGTH_SHORT).show()
                    }
                }.show()
            }
            symbolRow.setOnLongClickListener {
                ViewCompat.startDragAndDrop(symbolRow, ClipData.newPlainText("t9-symbol", index.toString()), View.DragShadowBuilder(symbolRow), index, 0)
            }
            symbolRow.setOnDragListener { view, event ->
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED -> event.localState is Int
                    DragEvent.ACTION_DRAG_ENTERED -> { view.alpha = .6f; true }
                    DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> { view.alpha = 1f; true }
                    DragEvent.ACTION_DROP -> {
                        view.alpha = 1f
                        val from = event.localState as? Int
                        if (from != null && from in config.symbols.indices && from != index) {
                            val values = config.symbols.toMutableList()
                            values.add(index, values.removeAt(from))
                            movedSymbol = null; save(config.copy(symbols = values))
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        if (config.symbols.size < 8) builder.row(card, "添加符号") { chooseSymbol(null) }
    }

    private fun chooseSymbol(index: Int?) {
        val options = T9LayoutConfig.SYMBOL_CHOICES + "自定义…"
        AlertDialog.Builder(this).setTitle("选择符号").setItems(options.toTypedArray()) { _, which ->
            if (which == options.lastIndex) {
                val edit = EditText(this).apply { hint = "1–4 个字符"; setSingleLine() }
                AlertDialog.Builder(this).setTitle("自定义符号").setView(edit).setNegativeButton("取消", null)
                    .setPositiveButton("保存") { _, _ -> storeSymbol(edit.text.toString().trim(), index) }.show()
            } else storeSymbol(options[which], index)
        }.show()
    }

    private fun storeSymbol(value: String, index: Int?) {
        if (value.isBlank() || value.codePointCount(0, value.length) > 4 || value in config.symbols && (index == null || config.symbols[index] != value)) {
            Toast.makeText(this, "请输入 1–4 个不重复的字符", Toast.LENGTH_SHORT).show(); return
        }
        save(config.copy(symbols = config.symbols.toMutableList().apply { if (index == null) add(value) else this[index] = value }))
    }

    private fun buildFunctions(builder: SettingsBuilder) {
        val from = selected.substringAfter(':').toIntOrNull()?.coerceIn(0, T9LayoutConfig.SLOT_COUNT - 1) ?: 0
        val current = config.functions[from]
        builder.section("槽位 ${from + 1} · ${T9LayoutConfig.title(current)}")
        val card = builder.group()
        config.functions.forEachIndexed { index, action ->
            builder.row(
                card,
                if (action.isEmpty()) "空位" else T9LayoutConfig.title(action),
                when {
                    index == from -> "当前按键"
                    action.isEmpty() -> "放到这里"
                    else -> "互换"
                },
            ) {
                if (index == from) return@row
                // 空位也能互换：当前功能会搬过去，当前槽位随即空出来。
                save(config.swap(from, index))
                select("function:$index")
            }
        }
        if (current.isNotEmpty()) {
            builder.row(card, "把「${T9LayoutConfig.title(current)}」收进键库", "移除") { save(config.clear(from)) }
        }

        // 键库：可用但没放上键面的功能。点一下放进当前槽位，长按可以直接拖到预览里的槽位；
        // 反过来把预览里的功能键拖到这一组上就是收起。
        builder.section("键库 ${config.library.size}/${T9LayoutConfig.LIBRARY_ACTIONS.size}")
        val library = builder.group().apply { setPadding(dp(6), dp(6), dp(6), dp(6)) }
        library.setOnDragListener { view, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> { view.alpha = .7f; true }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> { view.alpha = 1f; true }
                DragEvent.ACTION_DROP -> {
                    view.alpha = 1f
                    val payload = event.clipData?.getItemAt(0)?.text?.toString().orEmpty()
                    if (payload.startsWith(T9LayoutPreview.SLOT_PREFIX)) {
                        val slot = payload.removePrefix(T9LayoutPreview.SLOT_PREFIX).toIntOrNull()
                        if (slot != null) save(config.clear(slot))
                    }
                    true
                }
                else -> true
            }
        }
        if (config.library.isEmpty()) {
            builder.row(library, "全部功能都已在键面上", "拖到这里可以收起")
        } else {
            config.library.forEach { action ->
                val chip = builder.row(library, T9LayoutConfig.title(action), "放入槽位 ${from + 1}") {
                    save(config.place(from, action))
                    select("function:${config.slotOf(action) ?: from}")
                }
                chip.setOnLongClickListener {
                    ViewCompat.startDragAndDrop(
                        chip,
                        ClipData.newPlainText("t9-action", T9LayoutPreview.ACTION_PREFIX + action),
                        View.DragShadowBuilder(chip),
                        null,
                        0,
                    )
                }
            }
        }
    }

    private fun activate() {
        val session = RimeDaemon.createSession(sessionName)
        uiScope.launch {
            val success = runCatching { session.runOnReady {
                if (statusCached.schemaId == "wanxiang_flypy" && !selectSchema("wanxiang")) false
                else { setRuntimeOption("ascii_mode", false); true }
            } }.getOrDefault(false)
            if (success) {
                SmartInputPrefs(this@T9SettingsActivity).layout = "t9"
                renderOptions()
                // 布局偏好一变，输入法服务的存储监听就让在屏键盘当场换板面，不再需要重启。
                Toast.makeText(this@T9SettingsActivity, "已选择九宫格，返回键盘即为九宫格", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this@T9SettingsActivity, "输入方案尚未就绪，请稍后重试", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) { outState.putString("selected", selected); super.onSaveInstanceState(outState) }
    override fun onDestroy() { uiScope.cancel(); RimeDaemon.destroySession(sessionName); super.onDestroy() }
}
