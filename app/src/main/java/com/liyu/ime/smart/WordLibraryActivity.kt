// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.system.Os
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.liyu.core.data.DataManager
import com.liyu.data.prefs.AppPrefs
import com.liyu.ui.main.WordLibraryToolsActivity
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.ui.settingskit.SettingsTopBar
import com.liyu.worker.PackAutoUpdateWork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 词库页。三个模块，按"本机数据 → 联想规则 → 联网词包"排序：
 *
 * ```
 * ‹ 返回            词库
 * 词库
 * ┌──────────────────────────────┐
 * │ 我的词条              1747 个词 ›│
 * │ ＋ 添加词条                    │
 * │ ⤓ 从文件导入                  │
 * │ ✦ 用 AI 制作自己的词库        │
 * └──────────────────────────────┘
 *   仅存本机 · 上限 5 万条
 * ┌──────────────────────────────┐
 * │ 自动学习                      ›│
 * └──────────────────────────────┘
 * 联想规则
 * ┌──────────────────────────────┐
 * │ 本地规则                      ›│
 * └──────────────────────────────┘
 * 公开词包
 * ┌──────────────────────────────┐
 * │ ▣ 随包内置词库                │
 * │ 主词库随包，检查只更新词包      │
 * │ 上次检查 11月10日 16:35        │
 * │ 更新来源                 官方  │
 * │ 检查更新                      │
 * └──────────────────────────────┘
 * ```
 *
 * 页面里不再有段落式说明：一句结论留在状态卡里，其余全部压成行内 ≤15 字，
 * 安全提示（本机隔离、5 万条上限）只保留词库分组下那一行。
 *
 * 数据隔离不变：公开词包只经 [PackStore]/[PackInstaller]，我的词条只经
 * [LocalDictionaryStore] 写 `smart_imported.tsv`（[LocalDictionaryTransfer] 管上限与差异），
 * 本地规则与自动学习（引擎 userdb）沿用各自的存储。
 */
class WordLibraryActivity : Activity() {
    private val tasks = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val store by lazy {
        LocalDictionaryStore(DataManager.userDataDir) { from, to -> Os.rename(from.absolutePath, to.absolutePath) }
    }
    private val packs by lazy {
        PackStore(DataManager.userDataDir) { from, to -> Os.rename(from.absolutePath, to.absolutePath) }
    }

    private var inventory = LocalDictionaryTransfer.Stored(emptyList(), 0, 0, 0)
    private var entries = emptyList<LocalDictionaryParser.Entry>()
    private var packState = PackStore.State()
    private var preview: LocalDictionaryParser.Result? = null
    private var previewPlan: LocalDictionaryTransfer.Plan? = null
    private var previewMode = LocalDictionaryTransfer.Mode.APPEND
    private var previewBytes = 0
    private var filename = ""

    private var busy = false
    private var progressText = ""
    private var progressPercent = -1
    private var resultLine = ""
    private var resultIsFailure = false

    /** 上一次「检查更新」的失败原因；空串表示没有失败。与 [resultLine]（操作反馈）分开。 */
    private var checkProblem = ""
    private var dark = false
    private var pagePalette: Palette = Palette.of(false)
    private var showingEntries = false
    private var readingEntries = true
    /** 复用的窗口内容根视图：重建页面只换里面的骨架，不重新 setContentView。 */
    private var pageRoot: LinearLayout? = null
    private var pageScroll: ScrollView? = null
    private var libraryScrollY = 0

    // 我的词条子页：搜索、列表与状态都就地更新，避免每次操作重建整页丢掉滚动位置。
    private var searchText = ""
    /** 按词面聚合后的列表数据：一个词面一行，副标题显示它全部拼音码。 */
    private var rows = emptyList<LocalDictionaryTransfer.Row>()
    private var visibleRows = emptyList<LocalDictionaryTransfer.Row>()
    private var entriesAdapter: WordEntriesAdapter? = null
    private var entriesList: RecyclerView? = null
    private var entriesStatus: TextView? = null
    private var entriesEmpty: TextView? = null
    private var entriesUndo: TextView? = null
    private var filterJob: Job? = null
    private var undoSnapshot: List<LocalDictionaryParser.Entry>? = null

    /** 清空 / 截断这类会改变页面结构的操作，结束后整页重建。 */
    private var rebuildEntriesPage = false

    private fun dp(value: Int) = SettingsPalette.dp(this, value)

    /** dp for canvas geometry, where fractional distances are needed. */
    private fun dpF(value: Float): Float = value * resources.displayMetrics.density

    private fun resolveDark(): Boolean {
        val mode = AppPrefs.defaultInstance().advanced.uiMode.getValue()
        return when (mode) {
            AppPrefs.Advanced.UiMode.DARK -> true
            AppPrefs.Advanced.UiMode.LIGHT -> false
            else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
    }

    private val autoPrefs by lazy {
        com.liyu.util.appContext.getSharedPreferences(PackSources.PREFS_NAME, MODE_PRIVATE)
    }

    private fun autoUpdateEnabled() = autoPrefs.getBoolean(KEY_AUTO_UPDATE, false)
    private fun setAutoUpdate(enabled: Boolean) = autoPrefs.edit().putBoolean(KEY_AUTO_UPDATE, enabled).apply()

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        showingEntries = state?.getBoolean("showingEntries") ?: false
        searchText = state?.getString("search").orEmpty()
        libraryScrollY = state?.getInt("libraryScroll") ?: 0
        render(state?.getInt("pageScroll") ?: 0)
        refreshLocal()
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putBoolean("showingEntries", showingEntries)
        out.putString("search", searchText)
        out.putInt("libraryScroll", libraryScrollY)
        out.putInt("pageScroll", pageScroll?.scrollY ?: 0)
        super.onSaveInstanceState(out)
    }

    override fun onDestroy() {
        tasks.cancel()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (!busy && resolveDark() != dark) render()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (busy) return
        if (showingEntries) {
            filterJob?.cancel()
            showingEntries = false
            undoSnapshot = null
            render(libraryScrollY)
        } else {
            finish()
        }
    }

    private fun runTask(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        progressText = "正在处理…"
        progressPercent = -1
        refreshUi()
        tasks.launch {
            try {
                action()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                resultLine = error.message ?: "操作失败，已有词库未改动"
                resultIsFailure = true
            } finally {
                busy = false
                progressText = ""
                progressPercent = -1
                if (!isFinishing && !isDestroyed) {
                    if (showingEntries && rebuildEntriesPage) {
                        rebuildEntriesPage = false
                        render()
                    } else {
                        refreshUi()
                    }
                }
            }
        }
    }

    /** 子页只更新状态行与列表，其他页面整页重绘。 */
    private fun refreshUi() {
        if (showingEntries && entriesStatus != null) {
            updateEntriesStatus()
        } else {
            render()
        }
    }

    private fun refreshLocal() {
        tasks.launch {
            // 词条读取与「接入输入法」分开：接入失败时词条仍然可以查看、编辑与导出。
            try {
                inventory = withContext(Dispatchers.IO) { store.inventory() }
                entries = inventory.entries
                rows = LocalDictionaryTransfer.group(entries)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                resultLine = error.message ?: "无法读取本地词库"
                resultIsFailure = true
            }
            try {
                withContext(Dispatchers.IO) {
                    LocalDictionaryIntegration.ensureInstalled(assets)
                    packState = packs.read()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (resultLine.isEmpty()) {
                    resultLine = "本地词库接入未完成：${error.message ?: "未知错误"}；词条仍可查看、编辑与导出"
                    resultIsFailure = true
                }
            }
            readingEntries = false
            if (!isDestroyed) {
                when {
                    // 超限提示只在建页时生成，重新载入后发现超限就重建一次。
                    showingEntries && inventory.oversized -> render()
                    showingEntries -> applyFilter(immediate = true)
                    else -> refreshUi()
                }
            }
        }
    }

    // ------------------------------------------------------------------ 页面骨架

    @Suppress("DEPRECATION")
    private fun render(scrollY: Int = pageScroll?.scrollY ?: 0) {
        dark = resolveDark()
        val palette = SettingsPalette.paletteOf(dark)
        pagePalette = palette
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        window.decorView.systemUiVisibility =
            if (!dark && Build.VERSION.SDK_INT >= 26) {
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            } else {
                0
            }

        val root = pageRoot ?: LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        if (pageRoot == null) {
            pageRoot = root
            setContentView(root)
        } else {
            // 复用同一个窗口内容视图：每次 setContentView 都会整屏重挂、闪一下；
            // 这里只换里面的页面骨架，操作反馈不再闪屏。
            root.removeAllViews()
        }
        root.setBackgroundColor(palette.background)
        root.addView(
            SettingsTopBar.create(
                this,
                if (showingEntries) "我的词条" else "词库",
                palette,
                { onBackPressed() },
                if (showingEntries) moreButton(palette) else null,
            ),
            LinearLayout.LayoutParams(-1, dp(58)),
        )

        if (showingEntries) {
            // 子页不套 ScrollView：列表要自己回收并占满剩余高度。
            val page = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(8), dp(18), dp(8))
            }
            showEntriesPage(page, palette)
            root.addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
            pageScroll = null
            return
        }

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(6), dp(18), dp(28))
        }
        val ui = SettingsBuilder(this, dark)

        // ① 词库：我的词条与自动学习是同一个模块的两个入口。
        caption(body, palette, "词库")
        entriesCard(body, palette)
        importPreviewCard(body, palette)
        body.addView(gap(12))
        val learn = group(palette)
        ui.row(learn, "自动学习", summary = "引擎积累的用词记录") {
            if (!busy) WordLibraryToolsActivity.open(this, WordLibraryToolsActivity.Section.LEARNED)
        }
        body.addView(learn)
        body.addView(gap(18))

        // ② 联想规则：独立模块，不再和词库并列成"三套词库"。
        caption(body, palette, "联想规则")
        val rules = group(palette)
        ui.row(rules, "本地规则", summary = "触发词、推荐、邮箱后缀") {
            if (!busy) WordLibraryToolsActivity.open(this, WordLibraryToolsActivity.Section.RULES)
        }
        body.addView(rules)
        body.addView(gap(18))

        // ③ 公开词包：主词库随安装包，检查更新只动可选词包。
        caption(body, palette, "公开词包")
        statusCard(body, palette)
        body.addView(gap(12))
        autoUpdateCard(body, palette)
        body.addView(gap(12))
        val catalog = group(palette)
        ui.row(catalog, "公开输入方案", summary = "来源、安装与管理") {
            if (!busy) startActivity(Intent(this, SchemaCatalogActivity::class.java))
        }
        cardDivider(catalog, palette)
        ui.row(catalog, "词库来源与隐私", summary = "万象词库、本机离线") {
            startActivity(Intent(this, OfflinePrivacyActivity::class.java))
        }
        body.addView(catalog)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = true
            clipToPadding = false
            addView(body)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        pageScroll = scroll
        scroll.scrollTo(0, scrollY)
        scroll.post { if (pageScroll === scroll) scroll.scrollTo(0, scrollY) }
    }

    /** 分组标题：与 `SettingsBuilder.section` 同一套字号/内边距，但可直接插进自绘页面。 */
    private fun caption(
        body: LinearLayout,
        palette: Palette,
        title: String,
    ) {
        body.addView(
            TextView(this).apply {
                text = title
                textSize = 15f
                setTextColor(palette.muted)
                setPadding(dp(16), dp(8), 0, dp(8))
            },
        )
    }

    /** 卡片内 1 px 分隔线，左边距与行文字对齐。 */
    private fun cardDivider(
        card: LinearLayout,
        palette: Palette,
    ) {
        card.addView(divider(palette, 18, 0))
    }

    private fun group(palette: Palette): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(palette.group, SettingsPalette.RADIUS_GROUP)
        clipToOutline = true
    }

    private fun rounded(color: Int, radiusDp: Int = SettingsPalette.RADIUS_GROUP): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun gap(heightDp: Int): View =
        View(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(heightDp)) }

    /** 唯一保留的脚注：本机隔离与上限。其余说明一律压到行内。 */
    private fun footnote(
        body: LinearLayout,
        palette: Palette,
        text: String,
    ) {
        body.addView(
            TextView(this).apply {
                this.text = text
                textSize = 13.5f
                setTextColor(palette.muted)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(0))
            },
            LinearLayout.LayoutParams(-1, -2),
        )
    }

    private fun divider(palette: Palette, leftDp: Int, rightDp: Int): View = View(this).apply {
        setBackgroundColor(ColorUtils.setAlphaComponent(palette.ink, 28))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply {
            leftMargin = dp(leftDp)
            rightMargin = dp(rightDp)
        }
    }

    // ------------------------------------------------------------------ 检查更新卡片

    private fun statusCard(body: LinearLayout, palette: Palette) {
        val card = group(palette)
        body.addView(card, LinearLayout.LayoutParams(-1, -2))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(6))
        }
        val state = currentCheckState()
        val tint = when (state) {
            CheckState.UP_TO_DATE -> SWITCH_ON
            CheckState.FAILED -> ATTENTION
            CheckState.BUNDLED -> ACCENT
        }
        row.addView(statusBadge(state, tint), LinearLayout.LayoutParams(dp(36), dp(36)))

        // 标题只由「检查状态」决定：导入/删除这类操作的成败不再把顶部改成「检查未完成」。
        val headline = when {
            busy -> progressText.ifEmpty { "正在处理…" }
            state == CheckState.FAILED -> "更新检查未完成"
            state == CheckState.UP_TO_DATE -> "已是最新"
            else -> "随包内置词库"
        }
        row.addView(
            TextView(this).apply {
                text = headline
                textSize = 19f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.ink)
                setPadding(dp(14), 0, 0, 0)
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(0, dp(36), 1f),
        )
        card.addView(row, LinearLayout.LayoutParams(-1, -2))

        // 进度条只在真实下载时出现。
        if (busy) {
            card.addView(
                ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    isIndeterminate = progressPercent < 0
                    if (progressPercent >= 0) {
                        max = 100
                        progress = progressPercent
                    }
                    contentDescription = progressText
                },
                LinearLayout.LayoutParams(-1, dp(6)).apply {
                    leftMargin = dp(18); rightMargin = dp(18); topMargin = dp(6)
                },
            )
        }

        // 一行结论（操作反馈优先，其次检查结论）+ 一行上次检查：不再有段落式说明块。
        val detail = resultLine.ifEmpty { checkDetail(state) }
        card.addView(
            TextView(this).apply {
                text = detail
                textSize = 14f
                setTextColor(palette.muted)
                setPadding(dp(18), dp(4), dp(18), dp(2))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            },
            LinearLayout.LayoutParams(-1, -2),
        )
        card.addView(
            TextView(this).apply {
                text = "上次检查 ${formatCheckTime(packState.lastCheckTime)}"
                textSize = 13.5f
                setTextColor(palette.muted)
                setPadding(dp(18), dp(0), dp(18), dp(4))
            },
            LinearLayout.LayoutParams(-1, -2),
        )

        SettingsBuilder(this, dark).row(card, "更新来源", value = sourceLabel()) {
            if (!busy) showSourceDialog()
        }
        cardDivider(card, palette)

        card.addView(
            TextView(this).apply {
                text = "检查更新"
                textSize = 17f
                setTextColor(ACCENT)
                setPadding(dp(18), dp(4), dp(18), dp(16))
                gravity = Gravity.CENTER_VERTICAL
                contentDescription = "检查更新"
                isClickable = true
                isFocusable = true
                alpha = if (busy) .4f else 1f
                background = ripple(palette)
                setOnClickListener { if (!busy) checkForUpdates() }
            },
            LinearLayout.LayoutParams(-1, dp(42)),
        )
    }

    /** 「更新来源」右侧短值：官方 / 自定义。完整地址只在弹窗里出现。 */
    private fun sourceLabel(): String = if (PackSources.readCustom(this) == null) "官方" else "自定义"

    /** 顶部卡片的状态。图标、颜色、标题、正文都从这里取，避免再出现「绿勾 + 检查未完成」。 */
    private enum class CheckState { BUNDLED, UP_TO_DATE, FAILED }

    private fun currentCheckState(): CheckState = when {
        // 本次会话的检查结论最权威。
        checkProblem.isNotEmpty() -> CheckState.FAILED
        // 上次落盘的失败也要算未完成：清单层面的失败没有具体词包 id，只看 lastFailure，
        // 但必须同时有检查时间，避免把「记录文件损坏」这种提示当成一次检查失败。
        !packState.lastFailure.isNullOrBlank() && packState.lastCheckTime > 0L -> CheckState.FAILED
        packState.lastCheckTime > 0L -> CheckState.UP_TO_DATE
        else -> CheckState.BUNDLED
    }

    /**
     * 状态徽标：圆盒 = 随包内置（信息），绿勾 = 已是最新，琥珀叹号 = 检查未完成。
     * 三种形状不同，去掉颜色也能区分，不会让「未完成」看起来像「已通过」。
     */
    private fun statusBadge(state: CheckState, tint: Int): View = object : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val radius = dpF(16f)
            paint.color = tint
            paint.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy, radius, paint)
            paint.color = 0xFFFFFFFF.toInt()
            paint.strokeWidth = dpF(2.6f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.style = Paint.Style.STROKE
            when (state) {
                CheckState.UP_TO_DATE -> canvas.drawPath(
                    Path().apply {
                        moveTo(cx - radius * .46f, cy + radius * .04f)
                        lineTo(cx - radius * .12f, cy + radius * .40f)
                        lineTo(cx + radius * .50f, cy - radius * .34f)
                    },
                    paint,
                )
                CheckState.FAILED -> {
                    canvas.drawLine(cx, cy - radius * .50f, cx, cy + radius * .06f, paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(cx, cy + radius * .44f, dpF(1.9f), paint)
                }
                CheckState.BUNDLED -> {
                    // 盒子：词库跟着安装包一起来，不是从网上下的。
                    val left = cx - radius * .48f
                    val right = cx + radius * .48f
                    val top = cy - radius * .34f
                    val bottom = cy + radius * .50f
                    canvas.drawRect(left, top, right, bottom, paint)
                    canvas.drawLine(left, top + radius * .30f, right, top + radius * .30f, paint)
                }
            }
            paint.style = Paint.Style.FILL
        }
    }

    /** 卡片正文：一句话说清当前状态，不出现实现口吻，也不堆段落。 */
    private fun checkDetail(state: CheckState): String = when (state) {
        CheckState.BUNDLED -> "主词库随包，检查只更新词包"
        CheckState.UP_TO_DATE -> "可选词包已是最新"
        CheckState.FAILED ->
            checkProblem.ifEmpty {
                packState.lastFailure.orEmpty().ifEmpty { "上次检查没有完成" }
            }
    }

    private fun ripple(palette: Palette): StateListDrawable =
        StateListDrawable().apply {
            fun fill(color: Int) = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(22).toFloat()
            }
            val pressed = 0x14000000 or (palette.ink and 0x00FFFFFF)
            addState(intArrayOf(android.R.attr.state_pressed), fill(pressed))
            addState(intArrayOf(android.R.attr.state_focused), fill(pressed))
            addState(intArrayOf(), fill(android.graphics.Color.TRANSPARENT))
        }

    private fun formatCheckTime(millis: Long): String =
        if (millis <= 0L) {
            "从未检查"
        } else {
            SimpleDateFormat("M月d日 HH:mm", Locale.getDefault()).format(Date(millis))
        }

    // ------------------------------------------------------------------ 自动更新

    private fun autoUpdateCard(body: LinearLayout, palette: Palette) {
        val card = group(palette)
        body.addView(card, LinearLayout.LayoutParams(-1, dp(62)))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(18), 0)
            isClickable = true
            isFocusable = true
            contentDescription = "Wi-Fi 下自动更新"
        }
        row.addView(
            TextView(this).apply {
                text = "Wi-Fi 下自动更新"
                textSize = 18f
                setTextColor(palette.ink)
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(0, dp(62), 1f),
        )
        val toggle = com.liyu.ui.settingskit.IosSwitchView(this).apply {
            applyPalette(palette)
            setLabel("Wi-Fi 下自动更新")
            isChecked = autoUpdateEnabled()
            setOnCheckedChangeListener { enabled ->
                setAutoUpdate(enabled)
                runCatching { PackAutoUpdateWork.sync(this@WordLibraryActivity) }
                    .onFailure { Timber.w(it, "同步后台更新任务失败") }
            }
        }
        row.addView(
            toggle,
            LinearLayout.LayoutParams(
                dp(SettingsPalette.SWITCH_WIDTH_DP),
                dp(SettingsPalette.SWITCH_HEIGHT_DP),
            ),
        )
        row.setOnClickListener { toggle.toggle() }
        card.addView(row, LinearLayout.LayoutParams(-1, dp(62)))
    }

    // ------------------------------------------------------------------ 我的词条入口

    private fun entriesCard(body: LinearLayout, palette: Palette) {
        val card = group(palette)
        body.addView(card, LinearLayout.LayoutParams(-1, -2))

        // 标题行：我的词条 …… 1747 条 ›
        card.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), 0, dp(18), 0)
                isFocusable = true
                background = ripple(palette)
                setOnClickListener {
                    if (busy) return@setOnClickListener
                    libraryScrollY = pageScroll?.scrollY ?: 0
                    showingEntries = true
                    resultLine = ""
                    resultIsFailure = false
                    undoSnapshot = null
                    render(0)
                }
                contentDescription = "我的词条 ${rows.size} 个词"
                addView(
                    TextView(this@WordLibraryActivity).apply {
                        text = "我的词条"
                        textSize = 19f
                        setTextColor(palette.ink)
                        gravity = Gravity.CENTER_VERTICAL
                    },
                    LinearLayout.LayoutParams(0, dp(62), 1f),
                )
                addView(
                    TextView(this@WordLibraryActivity).apply {
                        text = "${rows.size} 个词 ›"
                        textSize = 16f
                        setTextColor(palette.muted)
                        gravity = Gravity.CENTER_VERTICAL or Gravity.END
                    },
                )
            },
            LinearLayout.LayoutParams(-1, dp(62)),
        )

        card.addView(divider(palette, 18, 0))

        actionRow(card, palette, "add") { addEntry() }
        card.addView(divider(palette, 68, 18))
        actionRow(card, palette, "import") { importFromFile() }
        card.addView(divider(palette, 68, 18))
        actionRow(card, palette, "ai") { showAiDictionaryNotice() }

        footnote(body, palette, "仅存本机 · 上限 5 万条")
    }

    /** 蓝色图标 + 蓝色文字的一整行，对应截图里的「添加词条」「从文件导入」「用 AI 制作自己的词库」。 */
    private fun actionRow(card: LinearLayout, palette: Palette, kind: String, action: () -> Unit) {
        val title = when (kind) {
            "add" -> "添加词条"
            "import" -> "从文件导入"
            else -> "用 AI 制作自己的词库"
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(18), 0)
            isClickable = true
            isFocusable = true
            contentDescription = title
            background = ripple(palette)
            alpha = if (busy) .5f else 1f
            setOnClickListener { if (!busy) action() }
        }
        row.addView(
            object : View(this) {
                private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
                override fun onDraw(canvas: Canvas) {
                    val inset = dpF(2f)
                    val left = inset
                    val right = width - inset
                    val top = inset
                    val bottom = height - inset
                    if (kind == "add") {
                        // 实心圆形 + 加号，与截图里的蓝色「＋ 添加词条」一致。
                        canvas.drawCircle(width / 2f, height / 2f, width / 2f - inset, paint)
                        paint.color = palette.group
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = dpF(2.1f)
                        paint.strokeCap = Paint.Cap.ROUND
                        val cx = width / 2f
                        val cy = height / 2f
                        val arm = width * .22f
                        canvas.drawLine(cx - arm, cy, cx + arm, cy, paint)
                        canvas.drawLine(cx, cy - arm, cx, cy + arm, paint)
                        paint.color = ACCENT
                    } else {
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = dpF(2.1f)
                        paint.strokeCap = Paint.Cap.ROUND
                        paint.strokeJoin = Paint.Join.ROUND
                        if (kind == "import") {
                            // Download into tray: rounded box open at the top, arrow pointing down.
                            val path = Path().apply {
                                moveTo(left, top + dpF(3f))
                                lineTo(left, bottom)
                                lineTo(right, bottom)
                                lineTo(right, top + dpF(3f))
                            }
                            canvas.drawPath(path, paint)
                            val cx = width / 2f
                            canvas.drawLine(cx, top, cx, bottom - dpF(3f), paint)
                            canvas.drawLine(cx - dpF(3.4f), bottom - dpF(5f), cx, bottom - dpF(2f), paint)
                            canvas.drawLine(cx + dpF(3.4f), bottom - dpF(5f), cx, bottom - dpF(2f), paint)
                        } else {
                            // Four-point sparkle: one tall star and one small companion.
                            val cx = width * .40f
                            val cy = height * .58f
                            sparkle(canvas, cx, cy, dpF(12f), dpF(2.6f))
                            sparkle(canvas, width * .72f, height * .26f, dpF(8f), dpF(2f))
                            sparkle(canvas, width * .82f, height * .78f, dpF(5f), dpF(2f))
                        }
                    }
                    paint.style = Paint.Style.FILL
                }

                private fun sparkle(canvas: Canvas, cx: Float, cy: Float, radius: Float, thin: Float) {
                    val path = Path().apply {
                        moveTo(cx, cy - radius)
                        quadTo(cx + thin, cy - thin, cx + radius, cy)
                        quadTo(cx + thin, cy + thin, cx, cy + radius)
                        quadTo(cx - thin, cy + thin, cx - radius, cy)
                        quadTo(cx - thin, cy - thin, cx, cy - radius)
                        close()
                    }
                    canvas.drawPath(path, paint)
                }
            },
            LinearLayout.LayoutParams(dp(24), dp(24)),
        )
        row.addView(
            TextView(this).apply {
                text = title
                textSize = 18f
                setTextColor(ACCENT)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, 0, 0)
            },
            LinearLayout.LayoutParams(0, dp(62), 1f),
        )
        card.addView(row, LinearLayout.LayoutParams(-1, dp(62)))
    }

    private fun showAiDictionaryNotice() {
        GlassDialog.show(this) {
            title("用 AI 制作自己的词库")
            message("该功能还没做，可先用「从文件导入」。")
            buttons(positiveLabel = "知道了")
        }
    }

    // ------------------------------------------------------------------ 我的词条子页

    private fun moreButton(palette: Palette): TextView =
        TextView(this).apply {
            text = "更多"
            textSize = 17f
            setTextColor(palette.ink)
            gravity = Gravity.CENTER
            setPaddingRelative(dp(14), 0, dp(14), 0)
            background = rounded(palette.group, SettingsPalette.RADIUS_PILL).apply {
                setStroke(dp(1), palette.divider)
            }
            contentDescription = "更多操作"
            isClickable = true
            isFocusable = true
            setOnClickListener { showMoreMenu(this) }
        }

    private fun showMoreMenu(anchor: View) {
        if (busy) return
        PopupMenu(this, anchor).apply {
            menu.add("导出词条").setOnMenuItemClickListener {
                exportEntries()
                true
            }
            menu.add("全部清空").setOnMenuItemClickListener {
                confirmClearAll()
                true
            }
            show()
        }
    }

    private fun showEntriesPage(page: LinearLayout, palette: Palette) {
        // 搜索栏：按词条或拼音即时过滤，上万条时过滤放到后台线程。
        val searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46)
            setPadding(dp(12), dp(2), dp(6), dp(2))
            background = rounded(palette.group, SettingsPalette.RADIUS_PILL)
        }
        searchBar.addView(
            ImageView(this).apply {
                setImageResource(com.liyu.ime.R.drawable.ic_baseline_search_24)
                setColorFilter(palette.muted)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) },
        )
        var clearControl: TextView? = null
        val field = EditText(this).apply {
            setSingleLine(true)
            textSize = 15f
            setTextColor(palette.ink)
            setHintTextColor(palette.muted)
            hint = "搜索词条或拼音"
            contentDescription = "搜索我的词条"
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
        searchBar.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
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
        searchBar.addView(clear, LinearLayout.LayoutParams(-2, -2))
        page.addView(searchBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        val status = TextView(this).apply {
            textSize = 13.5f
            setTextColor(palette.muted)
            setPadding(dp(4), dp(2), dp(4), dp(6))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        page.addView(status, LinearLayout.LayoutParams(-1, -2))
        entriesStatus = status

        val undo = TextView(this).apply {
            text = "撤销"
            textSize = 13.5f
            setTextColor(ACCENT)
            setPadding(dp(4), 0, dp(4), dp(6))
            contentDescription = "撤销上一次删除"
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            setOnClickListener { undoDelete() }
        }
        page.addView(undo, LinearLayout.LayoutParams(-1, -2))
        entriesUndo = undo

        oversizedCard(page, palette)

        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@WordLibraryActivity)
            itemAnimator = null
            clipToPadding = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            background = rounded(palette.group, SettingsPalette.RADIUS_GROUP)
            clipToOutline = true
            contentDescription = "我的词条列表"
        }
        val adapter = WordEntriesAdapter(
            palette = palette,
            onClick = { row -> if (!busy) editEntry(row) },
            onLongClick = { row -> if (!busy) confirmDelete(row) },
        )
        list.adapter = adapter
        ItemTouchHelper(
            WordEntriesSwipeCallback({ entriesAdapter }, { row ->
                if (busy) {
                    // 忙碌时拒绝删除，但要把滑开的行复位，否则这一行会留在原位之外。
                    entriesAdapter?.submit(visibleRows)
                } else {
                    deleteEntry(row)
                }
            }),
        ).attachToRecyclerView(list)
        page.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        entriesAdapter = adapter
        entriesList = list

        val empty = TextView(this).apply {
            textSize = 15f
            setTextColor(palette.muted)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(24), dp(18), dp(24))
            visibility = View.GONE
        }
        page.addView(empty, LinearLayout.LayoutParams(-1, 0, 1f))
        entriesEmpty = empty

        page.addView(
            TextView(this).apply {
                text = "点词条编辑；长按或左滑删除。"
                textSize = 13.5f
                setTextColor(palette.muted)
                setPadding(dp(16), dp(8), dp(16), dp(4))
            },
            LinearLayout.LayoutParams(-1, -2),
        )

        applyFilter(immediate = true)
    }

    /** 历史文件超出 5 万条 / 4 MB 时的提示与「截断」出口。 */
    private fun oversizedCard(page: LinearLayout, palette: Palette) {
        val warning = inventory.warning() ?: return
        val card = group(palette)
        page.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        card.addView(
            TextView(this).apply {
                text = warning
                textSize = 13f
                setTextColor(dangerColor(palette))
                setPadding(dp(16), dp(12), dp(16), dp(6))
            },
            LinearLayout.LayoutParams(-1, -2),
        )
        if (inventory.overCount > 0) {
            card.addView(
                TextView(this).apply {
                    text = "截断到 5 万条"
                    textSize = 15f
                    setTextColor(ACCENT)
                    setPadding(dp(16), dp(4), dp(16), dp(12))
                    isClickable = true
                    isFocusable = true
                    contentDescription = "截断到 5 万条"
                    background = ripple(palette)
                    setOnClickListener {
                        if (busy) return@setOnClickListener
                        truncateToLimit()
                    }
                },
                LinearLayout.LayoutParams(-1, dp(40)),
            )
        } else {
            card.addView(
                TextView(this).apply {
                    text = "先删词或清空，缩到 4 MB 内"
                    textSize = 13f
                    setTextColor(palette.muted)
                    setPadding(dp(16), dp(0), dp(16), dp(12))
                },
                LinearLayout.LayoutParams(-1, -2),
            )
        }
    }

    private fun dangerColor(palette: Palette): Int =
        if (palette.dark) 0xFFFF8A80.toInt() else 0xFFB12828.toInt()

    // ------------------------------------------------------------------ 搜索与列表

    private fun queueFilter() {
        filterJob?.cancel()
        filterJob = tasks.launch {
            delay(140)
            val query = searchText
            val snapshot = rows
            val result = withContext(Dispatchers.Default) { LocalDictionaryTransfer.filterRows(snapshot, query) }
            if (query != searchText) return@launch
            visibleRows = result
            entriesAdapter?.submit(result)
            updateEntriesStatus()
        }
    }

    private fun applyFilter(immediate: Boolean) {
        filterJob?.cancel()
        if (immediate) {
            visibleRows = LocalDictionaryTransfer.filterRows(rows, searchText)
            entriesAdapter?.submit(visibleRows)
            updateEntriesStatus()
        } else {
            queueFilter()
        }
    }

    private fun updateEntriesStatus() {
        val palette = pagePalette
        val status = entriesStatus ?: return
        status.text = when {
            busy -> progressText.ifEmpty { "正在处理…" }
            resultLine.isNotEmpty() -> resultLine
            readingEntries -> "读取中…"
            searchText.isNotBlank() -> "共 ${rows.size} 个词 · 匹配 ${visibleRows.size} 个词"
            else -> if (entries.size == rows.size) "共 ${rows.size} 个词" else "共 ${rows.size} 个词（${entries.size} 条拼音码）"
        }
        status.setTextColor(
            if (resultLine.isNotEmpty() && resultIsFailure) dangerColor(palette) else palette.muted,
        )
        entriesUndo?.visibility = if (undoSnapshot != null && !busy) View.VISIBLE else View.GONE
        val list = entriesList ?: return
        val empty = entriesEmpty ?: return
        empty.text = when {
            readingEntries -> "正在读取词条…"
            rows.isEmpty() -> "暂无词条，可添加或导入"
            searchText.isNotBlank() -> "没有匹配“${searchText.trim()}”的词条。"
            else -> "暂无词条。"
        }
        empty.visibility = if (visibleRows.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (visibleRows.isEmpty()) View.GONE else View.VISIBLE
    }

    /** 从磁盘重新载入，保持搜索条件、列表滚动位置，并刷新列表。 */
    private suspend fun reloadEntries() {
        val anchor = scrollAnchor()
        val stored = withContext(Dispatchers.IO) { store.inventory() }
        inventory = stored
        entries = stored.entries
        rows = LocalDictionaryTransfer.group(entries)
        applyFilter(immediate = true)
        restoreScroll(anchor)
    }

    /** 删除/编辑后重建列表会把列表顶回开头，这里记住并恢复第一可见项。 */
    private fun scrollAnchor(): Pair<Int, Int>? {
        val list = entriesList ?: return null
        val manager = list.layoutManager as? LinearLayoutManager ?: return null
        val position = manager.findFirstVisibleItemPosition()
        if (position == RecyclerView.NO_POSITION) return null
        val view = manager.findViewByPosition(position) ?: return null
        return position to (view.top - list.paddingTop)
    }

    private fun restoreScroll(anchor: Pair<Int, Int>?) {
        val list = entriesList ?: return
        val manager = list.layoutManager as? LinearLayoutManager ?: return
        val (position, offset) = anchor ?: return
        list.post {
            val last = (entriesAdapter?.itemCount ?: 0) - 1
            manager.scrollToPositionWithOffset(position.coerceIn(0, last.coerceAtLeast(0)), offset)
        }
    }

    // ------------------------------------------------------------------ 编辑 / 删除 / 截断

    /**
     * 编辑一个词面：对话框里改的是主码（词面 + 第一条拼音），其余副码保留。
     *
     * 列表一行代表整个词面，所以删除入口也交回整行，避免只删掉主码、副码留下来。
     */
    private fun editEntry(row: LocalDictionaryTransfer.Row) {
        if (busy) return
        val entry = row.primary
        showLocalDictionaryEntryDialog(
            context = this,
            initial = entry,
            duplicateCheck = { candidate ->
                if (candidate.key != entry.key && entries.any { it.key == candidate.key }) {
                    "已存在“${candidate.text}”和拼音“${candidate.code}”相同的词条"
                } else {
                    null
                }
            },
            onSave = { updated -> updateEntry(entry, updated) },
            onDelete = { confirmDelete(row) },
        )
    }

    private fun updateEntry(
        original: LocalDictionaryParser.Entry,
        updated: LocalDictionaryParser.Entry,
    ) {
        if (busy) return
        runTask {
            undoSnapshot = null
            val changed = withContext(Dispatchers.IO) { store.update(original, updated) }
            reloadEntries()
            resultLine = if (changed) "已更新“${updated.text}”" else "未做修改"
            resultIsFailure = false
        }
    }

    private fun confirmDelete(row: LocalDictionaryTransfer.Row) {
        if (busy) return
        GlassDialog.confirm(
            this,
            "删除词条",
            "“${row.text}”${row.codesLabel()}\n\n这 ${row.codes.size} 个拼音码会一起删除，只影响「我的词条」。",
            "删除",
        ) { deleteEntry(row) }
    }

    /**
     * 删除一行 = 删除这个词面的**全部** code。
     *
     * 只删主码会把简拼自动补出来的副码留在文件里，列表刷新后「李健」又出现一行，
     * 用户看到的就是「删了还在」。
     */
    private fun deleteEntry(row: LocalDictionaryTransfer.Row) {
        if (busy) return
        runTask {
            val snapshot = entries
            val removed = withContext(Dispatchers.IO) { store.removeAll(row.keys()) }
            if (removed == 0) {
                reloadEntries()
                resultLine = "“${row.text}”已不在词条列表里"
                resultIsFailure = true
                return@runTask
            }
            undoSnapshot = snapshot
            reloadEntries()
            resultLine = if (removed > 1) {
                "已删除“${row.text}”及它的 $removed 个拼音码"
            } else {
                "已删除“${row.text}”"
            }
            resultIsFailure = false
        }
    }

    private fun undoDelete() {
        val snapshot = undoSnapshot ?: return
        if (busy) return
        runTask {
            undoSnapshot = null
            withContext(Dispatchers.IO) { store.replaceAll(snapshot) }
            reloadEntries()
            resultLine = "已恢复被删除的词条"
            resultIsFailure = false
        }
    }

    private fun truncateToLimit() {
        if (busy) return
        val kept = inventory.entries
        GlassDialog.show(this) {
            title("截断到 5 万条")
            message("保留前 ${kept.size} 条，删除其余。建议先导出备份。")
            buttons(
                cancelLabel = "取消",
                positiveLabel = "截断",
                onPositive = {
                    runTask {
                        rebuildEntriesPage = true
                        // 清理是纯文件操作，不因为「接入输入法」失败而挡路。
                        withContext(Dispatchers.IO) { store.replaceAll(kept) }
                        undoSnapshot = null
                        reloadEntries()
                        resultLine = "已截断到 ${kept.size} 条"
                        resultIsFailure = false
                    }
                },
            )
        }
    }

    private fun confirmClearAll() {
        if (busy) return
        val count = rows.size
        if (count == 0) {
            resultLine = "还没有可清空的词条"
            resultIsFailure = true
            refreshUi()
            return
        }
        GlassDialog.show(this) {
            title("全部清空")
            message("删除「我的词条」全部 $count 个词；自动学习与本地规则不受影响。")
            buttons(
                cancelLabel = "取消",
                positiveLabel = "清空",
                onPositive = {
                    runTask {
                        rebuildEntriesPage = true
                        // 清空不依赖输入法是否已接入，失败也要能删掉本机词条。
                        withContext(Dispatchers.IO) { store.clear() }
                        undoSnapshot = null
                        reloadEntries()
                        resultLine = "已清空 $count 条词条，自动学习不受影响"
                        resultIsFailure = false
                    }
                },
            )
        }
    }

    // ------------------------------------------------------------------ 导出

    private fun exportEntries() {
        if (busy) return
        if (entries.isEmpty()) {
            resultLine = "还没有可导出的词条"
            resultIsFailure = true
            refreshUi()
            return
        }
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = LocalDictionaryTransfer.EXPORT_MIME
                putExtra(Intent.EXTRA_TITLE, LocalDictionaryTransfer.EXPORT_NAME)
            },
            REQUEST_EXPORT,
        )
    }

    private fun writeExport(uri: Uri) {
        val snapshot = entries
        runTask {
            val bytes = LocalDictionaryTransfer.encode(snapshot)
            withContext(Dispatchers.IO) {
                contentResolver.openOutputStream(uri, "w")?.use { output ->
                    output.write(bytes)
                    output.flush()
                } ?: error("无法写入所选文件，请换一个位置再试")
            }
            val caveat = if (inventory.oversized) {
                "（现存词条超出上限，只导出了已载入的 ${snapshot.size} 条）"
            } else {
                ""
            }
            val name = displayName(uri, LocalDictionaryTransfer.EXPORT_NAME)
            resultLine = "已导出 ${snapshot.size} 条到 $name$caveat"
            resultIsFailure = false
        }
    }

    // ------------------------------------------------------------------ 导入预览

    private fun importPreviewCard(body: LinearLayout, palette: Palette) {
        val pending = preview ?: return
        val plan = previewPlan
        body.addView(gap(14))
        val card = group(palette)
        body.addView(card, LinearLayout.LayoutParams(-1, -2))

        card.addView(
            TextView(this).apply {
                text = filename.ifEmpty { "所选词库" }
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.ink)
                setPadding(dp(18), dp(14), dp(18), dp(2))
            },
            LinearLayout.LayoutParams(-1, -2),
        )

        val counts = buildString {
            append("文件 ${LocalDictionaryTransfer.formatBytes(previewBytes)}")
            append(" · 共 ${pending.entries.size} 条")
            if (plan != null) {
                append(" · 新增 ${plan.diff.addedCount}")
                append(" · 更新 ${plan.appliedUpdated}")
                append(" · 删除 ${plan.removedApplied}")
            }
        }
        card.addView(
            TextView(this).apply {
                text = counts
                textSize = 14f
                setTextColor(palette.muted)
                setPadding(dp(18), 0, dp(18), dp(8))
            },
            LinearLayout.LayoutParams(-1, -2),
        )

        if (pending.errors.isNotEmpty()) {
            card.addView(
                TextView(this).apply {
                    text = "无效行：${pending.errors.joinToString("、")}"
                    textSize = 13f
                    setTextColor(palette.muted)
                    setPadding(dp(18), 0, dp(18), dp(8))
                },
                LinearLayout.LayoutParams(-1, -2),
            )
        }
        if (pending.readingMismatch > 0) {
            card.addView(
                TextView(this).apply {
                    text = "拼音与词语对不上 ${pending.readingMismatch} 条，已跳过：\n" +
                        pending.readingProblems.take(3).joinToString("\n")
                    textSize = 13f
                    setTextColor(palette.muted)
                    setPadding(dp(18), 0, dp(18), dp(8))
                },
                LinearLayout.LayoutParams(-1, -2),
            )
        }

        // 方式选择：加入现有词条 / 替换全部。
        val segments = SettingsBuilder(this, dark).segmentsView(
            LocalDictionaryTransfer.Mode.entries.map { it.label },
            previewMode.ordinal,
        ) { index ->
            val chosen = LocalDictionaryTransfer.Mode.entries[index]
            if (busy || chosen == previewMode) return@segmentsView
            previewMode = chosen
            previewPlan = null
            render()
            tasks.launch {
                val computed = withContext(Dispatchers.Default) {
                    LocalDictionaryTransfer.plan(entries, pending.entries, chosen)
                }
                if (preview === pending && previewMode == chosen) {
                    previewPlan = computed
                    render()
                }
            }
        }
        card.addView(
            segments,
            LinearLayout.LayoutParams(-1, dp(36)).apply {
                leftMargin = dp(18); rightMargin = dp(18); topMargin = dp(2); bottomMargin = dp(10)
            },
        )

        if (previewMode == LocalDictionaryTransfer.Mode.APPEND) {
            card.addView(
                TextView(this).apply {
                    text = "同名词保留原权重"
                    textSize = 13f
                    setTextColor(palette.muted)
                    setPadding(dp(18), 0, dp(18), dp(10))
                },
                LinearLayout.LayoutParams(-1, -2),
            )
        }

        if (previewMode == LocalDictionaryTransfer.Mode.REPLACE && plan != null) {
            val removed = plan.diff.removed
            if (removed.isNotEmpty()) {
                val previewLines = removed.take(6).joinToString("\n") { "· ${it.text}  ${it.code}" }
                val tail = if (removed.size > 6) {
                    "\n…共 ${removed.size} 条将被删除"
                } else {
                    "\n共 ${removed.size} 条将被删除"
                }
                card.addView(
                    TextView(this).apply {
                        text = "替换后将删除以下现有词条：\n$previewLines$tail"
                        textSize = 13f
                        setTextColor(palette.muted)
                        setPadding(dp(18), 0, dp(18), dp(10))
                    },
                    LinearLayout.LayoutParams(-1, -2),
                )
            }
        }

        if (plan == null) {
            card.addView(
                TextView(this).apply {
                    text = "正在计算差异…"
                    textSize = 13f
                    setTextColor(palette.muted)
                    setPadding(dp(18), 0, dp(18), dp(10))
                },
                LinearLayout.LayoutParams(-1, -2),
            )
        }
        plan?.overflow?.let { overflow ->
            card.addView(
                TextView(this).apply {
                    text = overflow
                    textSize = 13f
                    setTextColor(dangerColor(palette))
                    setPadding(dp(18), 0, dp(18), dp(10))
                },
                LinearLayout.LayoutParams(-1, -2),
            )
        }
        if (inventory.oversized && previewMode == LocalDictionaryTransfer.Mode.APPEND) {
            card.addView(
                TextView(this).apply {
                    text = "超出上限，先截断或改用替换"
                    textSize = 13f
                    setTextColor(dangerColor(palette))
                    setPadding(dp(18), 0, dp(18), dp(10))
                },
                LinearLayout.LayoutParams(-1, -2),
            )
        }

        val writable = plan != null && plan.fits && !busy &&
            !(inventory.oversized && previewMode == LocalDictionaryTransfer.Mode.APPEND)
        val confirmLabel = when {
            previewMode == LocalDictionaryTransfer.Mode.APPEND ->
                "加入 ${plan?.diff?.addedCount ?: 0} 条"
            else -> "替换全部（删除 ${plan?.diff?.removedCount ?: 0} 条）"
        }
        card.addView(
            TextView(this).apply {
                text = confirmLabel
                textSize = 17f
                setTextColor(if (writable) ACCENT else palette.muted)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), 0, dp(18), 0)
                contentDescription = confirmLabel
                isClickable = true
                isFocusable = true
                alpha = if (writable) 1f else .5f
                background = ripple(palette)
                setOnClickListener { if (writable) confirmImport() }
            },
            LinearLayout.LayoutParams(-1, dp(48)),
        )
        card.addView(
            TextView(this).apply {
                text = "取消本次导入"
                textSize = 17f
                setTextColor(palette.muted)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), 0, dp(18), 0)
                contentDescription = "取消本次导入"
                isClickable = true
                isFocusable = true
                background = ripple(palette)
                setOnClickListener {
                    preview = null
                    previewPlan = null
                    previewMode = LocalDictionaryTransfer.Mode.APPEND
                    render()
                }
            },
            LinearLayout.LayoutParams(-1, dp(48)),
        )
    }

    private fun confirmImport() {
        val pending = preview ?: return
        val plan = previewPlan ?: return
        if (!plan.fits || busy) return
        val mode = previewMode
        runTask {
            val summary = withContext(Dispatchers.IO) {
                LocalDictionaryIntegration.ensureInstalled(assets)
                when (mode) {
                    LocalDictionaryTransfer.Mode.APPEND -> {
                        val added = store.append(pending.entries)
                        if (added > 0) {
                            "已加入 $added 条"
                        } else {
                            "没有需要加入的新词条，现有词条未改动"
                        }
                    }
                    LocalDictionaryTransfer.Mode.REPLACE -> {
                        store.replaceAll(pending.entries)
                        "已替换为 ${plan.entryCount} 条：新增 ${plan.diff.addedCount}、" +
                            "更新 ${plan.appliedUpdated}、删除 ${plan.removedApplied}"
                    }
                }
            }
            preview = null
            previewPlan = null
            previewMode = LocalDictionaryTransfer.Mode.APPEND
            undoSnapshot = null
            reloadEntries()
            resultLine = summary
            resultIsFailure = false
        }
    }

    private fun importFromFile() {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            },
            REQUEST_IMPORT,
        )
    }

    @Deprecated("Activity result compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQUEST_IMPORT -> loadImport(uri)
            REQUEST_EXPORT -> writeExport(uri)
        }
    }

    private fun loadImport(uri: Uri) {
        preview = null
        previewPlan = null
        runTask {
            val pair = withContext(Dispatchers.IO) {
                val readings = LocalDictionaryReadings.load(assets)
                val selection = readSelection(uri)
                selection to LocalDictionaryParser.parse(selection.bytes, readings)
            }
            val name = pair.first.name
            val bytes = pair.first.bytes.size
            val parsed = pair.second
            val current = entries
            val computed = withContext(Dispatchers.Default) {
                LocalDictionaryTransfer.plan(current, parsed.entries, previewMode)
            }
            filename = name
            previewBytes = bytes
            preview = parsed
            previewPlan = computed
            resultLine = ""
            resultIsFailure = false
        }
    }

    private class Selection(val name: String, val bytes: ByteArray)

    /** SAF 文档的显示名；查询失败时用调用方给的默认名。 */
    private fun displayName(uri: Uri, fallback: String): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0).take(100) else null
        }
    }.getOrNull() ?: fallback

    /**
     * 读取 SAF 选中的文件：先看文件大小，超 4 MB 直接给出准确超出量；读不到大小就边读边卡住，
     * 防止把超大文件整个读进内存。
     */
    private fun readSelection(uri: Uri): Selection {
        var name = "所选词库"
        var declaredSize: Long? = null
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex).take(100)
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) declaredSize = cursor.getLong(sizeIndex)
                    }
                }
        }
        val limit = LocalDictionaryTransfer.MAX_IMPORT_BYTES
        val size = declaredSize
        if (size != null && size > limit) {
            throw IllegalArgumentException(
                "“$name”${LocalDictionaryTransfer.formatBytes(size)}，" +
                    "超出 4 MB 上限 ${LocalDictionaryTransfer.formatBytes(size - limit)}，请先拆分后再导入",
            )
        }
        val output = ByteArrayOutputStream()
        contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
                if (output.size() > limit) {
                    throw IllegalArgumentException(
                        "“$name”已读到 ${LocalDictionaryTransfer.formatBytes(output.size().toLong())} 仍未结束，" +
                            "超出 4 MB 上限，请先拆分后再导入",
                    )
                }
            }
        } ?: error("无法读取所选文件“$name”")
        return Selection(name, output.toByteArray())
    }

    // ------------------------------------------------------------------ 公开词库更新

    private fun checkForUpdates() {
        if (busy) return
        busy = true
        progressText = "正在检查词库…"
        progressPercent = -1
        resultLine = ""
        resultIsFailure = false
        checkProblem = ""
        render()
        tasks.launch {
            try {
                val custom = PackSources.readCustom(this@WordLibraryActivity)
                var source = ""
                val result = withContext(Dispatchers.IO) {
                    val installer = PackInstaller(
                        DataManager.userDataDir,
                        packs,
                        PackInstaller.HttpFetcher(),
                        { System.currentTimeMillis() },
                        { from, to -> Os.rename(from.absolutePath, to.absolutePath) },
                    )
                    var last = 0L
                    // 自定义源优先，清单层失败才回落官方源；两个源都不通时返回最后一个失败。
                    installer.checkAndUpdate(PackSources.candidates(custom), appVersionCode(), { done, total ->
                        val now = System.currentTimeMillis()
                        if (now - last > 200) {
                            last = now
                            runOnUiThread {
                                if (isDestroyed) return@runOnUiThread
                                progressText = if (total > 0) {
                                    "正在下载：${done * 100L / total}%（${done / 1024} / ${total / 1024} KB）"
                                } else {
                                    "正在下载：${done / 1024} KB"
                                }
                                progressPercent = if (total > 0) (done * 100L / total).toInt().coerceIn(0, 100) else -1
                                render()
                            }
                        }
                    }, onSource = { source = it })
                }
                applyCheckResult(result, custom, source)
                packState = withContext(Dispatchers.IO) { packs.read() }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                resultLine = ""
                checkProblem = "检查没有完成：${error.message ?: "未知错误"}"
                resultIsFailure = true
                // 失败也要取回落盘状态：PackInstaller 已经把这次检查的时间戳与原因写进
                // smart_packs.json，「上次检查」必须跟着刷新，否则永远停在「从未检查」。
                runCatching { packState = withContext(Dispatchers.IO) { packs.read() } }
            } finally {
                busy = false
                progressText = ""
                progressPercent = -1
                if (!isFinishing && !isDestroyed) render()
            }
        }
    }

    /**
     * 把一次检查的结论落到卡片上：成功才写 [resultLine]，失败写 [checkProblem]，
     * 这样导入/删除等操作的反馈不会被更新检查的结论顶掉，也不会反过来污染顶部状态。
     *
     * [custom] 是本次实际配置的自定义源（null = 只用官方），[source] 是真正出结果的那一个地址；
     * 两者不同就说明自定义源失败、已回落官方，必须说出来，不能让用户以为自定义源生效了。
     */
    private fun applyCheckResult(
        result: UpdateResult,
        custom: String?,
        source: String,
    ) {
        val fallback = custom != null && source.isNotEmpty() && source != custom && result !is UpdateResult.Cancelled
        resultLine = buildString {
            if (result is UpdateResult.Success) append(result.display())
            if (fallback) {
                if (isNotEmpty()) append(" · ")
                append("自定义源不可用，已用官方源")
            }
        }
        checkProblem = when (result) {
            is UpdateResult.Success, is UpdateResult.NoUpdate, is UpdateResult.Cancelled -> ""
            is UpdateResult.NetworkError -> if (result.httpCode == 404) {
                "更新源还没有发布清单（HTTP 404）"
            } else {
                "连不上更新源：${result.detail ?: result.message}"
            }
            is UpdateResult.BadPack -> "词包校验没通过：${result.reason}"
        }
        resultIsFailure = checkProblem.isNotEmpty()
    }

    /**
     * 「更新来源」弹窗：输入 https 清单地址 → 先实际取一次并解析，确认格式与可达性后再保存。
     * 保存失败或校验失败都保留原设置，检查更新继续走官方源。
     */
    private fun showSourceDialog() {
        val palette = pagePalette
        var field: EditText? = null
        val dialog =
            GlassDialog(this, SettingsPalette.isNightMode(this)).apply {
                title("更新来源")
                content {
                    addView(
                        TextView(this@WordLibraryActivity).apply {
                            text = "https 清单地址，格式同官方"
                            textSize = 13f
                            setTextColor(palette.muted)
                            setPadding(dp(20), 0, dp(20), dp(6))
                        },
                    )
                    val input =
                        EditText(this@WordLibraryActivity).apply {
                            setSingleLine(true)
                            textSize = 15f
                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                            hint = PackSources.OFFICIAL
                            setText(PackSources.readCustom(this@WordLibraryActivity).orEmpty())
                            setSelection(text.length)
                            setTextColor(palette.ink)
                            setHintTextColor(palette.muted)
                            background = null
                            setPadding(dp(20), dp(8), dp(20), dp(8))
                        }
                    field = input
                    addView(input, LinearLayout.LayoutParams(-1, -2))
                    addView(
                        TextView(this@WordLibraryActivity).apply {
                            text = "留空即恢复官方源"
                            textSize = 13f
                            setTextColor(palette.muted)
                            setPadding(dp(20), dp(6), dp(20), 0)
                        },
                    )
                }
                buttons(
                    cancelLabel = "取消",
                    positiveLabel = "保存",
                    onPositive = {
                        verifyAndSaveSource(field?.text?.toString().orEmpty())
                    },
                )
            }
        dialog.show()
    }

    /** 校验并保存自定义源；空串表示恢复官方。校验过程走页面进度条，失败只提示、不改设置。 */
    private fun verifyAndSaveSource(raw: String) {
        if (busy) return
        val text = raw.trim()
        if (text.isEmpty()) {
            PackSources.writeCustom(this, null)
            resultLine = "已恢复官方源"
            resultIsFailure = false
            render()
            return
        }
        val url = PackSources.normalize(text)
        if (url == null || url.isEmpty()) {
            checkProblem = "自定义源需要 https 清单地址"
            resultIsFailure = true
            render()
            return
        }
        busy = true
        progressText = "正在校验自定义源…"
        progressPercent = -1
        checkProblem = ""
        render()
        tasks.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching { readManifest(url) }.fold(onSuccess = { "" }, onFailure = { it.message ?: "无法读取清单" })
            }
            busy = false
            progressText = ""
            if (failure.isEmpty()) {
                PackSources.writeCustom(this@WordLibraryActivity, url)
                resultLine = "已保存自定义源"
                resultIsFailure = false
            } else {
                checkProblem = "自定义源不可用：${failure.take(80)}，仍用官方源"
                resultIsFailure = true
            }
            render()
        }
    }

    /** 只取一次清单并按与检查更新完全相同的规则解析，用于保存前校验。 */
    private fun readManifest(url: String): PackManifest {
        val buffer = ByteArrayOutputStream()
        PackInstaller.HttpFetcher().fetch(url, PackManifest.MAX_MANIFEST_BYTES.toLong(), { _, _ -> }) { chunk, count ->
            require(buffer.size() + count <= PackManifest.MAX_MANIFEST_BYTES) { "清单超过 256 KB" }
            buffer.write(chunk, 0, count)
        }
        require(buffer.size() > 0) { "清单是空的" }
        return PackManifest.parse(buffer.toByteArray())
    }

    private fun appVersionCode(): Int = try {
        packageManager.getPackageInfo(packageName, 0).versionCode
    } catch (_: Exception) {
        Int.MAX_VALUE
    }

    // ------------------------------------------------------------------ 添加词条

    private fun addEntry() {
        if (busy) return
        showLocalDictionaryEntryDialog(
            context = this,
            initial = null,
            duplicateCheck = { candidate ->
                if (entries.any { it.key == candidate.key }) {
                    "已存在“${candidate.text}”和拼音“${candidate.code}”相同的词条"
                } else {
                    null
                }
            },
            onSave = { entry ->
                // 简拼只存 lj 的话，用户以后打 lijian 出不来；能拼出全拼时补一条备用码。
                val additions = LocalDictionaryCodes.expand(entry, LocalDictionaryReadings.load(assets))
                runTask {
                    val added = withContext(Dispatchers.IO) {
                        LocalDictionaryIntegration.ensureInstalled(assets)
                        store.append(additions)
                    }
                    undoSnapshot = null
                    reloadEntries()
                    resultLine = when {
                        added == 0 -> "该词条已存在"
                        additions.size > 1 ->
                            "已添加“${entry.text}”，可用拼音：${additions.joinToString("、") { it.code }}"
                        else -> "已添加“${entry.text}”"
                    }
                    resultIsFailure = false
                }
            },
        )
    }

    companion object {
        private const val KEY_AUTO_UPDATE = "word_library_auto_update"
        private const val REQUEST_IMPORT = 18
        private const val REQUEST_EXPORT = 19

        /** 参考截图里蓝色文字与开关的颜色。 */
        private const val ACCENT = 0xFF0A84FF.toInt()
        private const val SWITCH_ON = 0xFF30D958.toInt()

        /** 「检查未完成」用琥珀色，不用红色：什么都没坏，只是没检查成。 */
        private const val ATTENTION = 0xFFFF9F0A.toInt()

        /** 官方清单地址；自定义源见 [PackSources]。两份清单同格式，都在 `packs/manifest.json`。 */
        const val MANIFEST_URL: String = PackSources.OFFICIAL
    }
}
