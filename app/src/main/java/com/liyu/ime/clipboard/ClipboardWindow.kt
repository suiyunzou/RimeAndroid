/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.clipboard

import android.content.Intent
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.paging.LoadState
import androidx.paging.Pager
import androidx.paging.PagingConfig
import com.liyu.ime.R
import com.liyu.data.db.ClipboardHelper
import com.liyu.data.db.CollectionHelper
import com.liyu.data.db.DatabaseBean
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.core.InputTabLayout
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.ime.bar.InputBarDelegate
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ime.segments.SegmentsWindow
import com.liyu.ime.smart.OfflinePrivacyPolicy
import com.liyu.ime.window.BoardWindow
import com.liyu.ime.window.BoardWindowManager
import com.liyu.ui.main.ClipEditActivity
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.util.AppUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.instance
import splitties.views.recyclerview.verticalLayoutManager
import splitties.dimensions.dp

class ClipboardWindow(di: DI, private val initialTab: Int = 0, private val returnTo: (() -> Unit)? = null) : BoardWindow.BarBoardWindow(di) {

    private val service: TrimeInputMethodService by instance()
    private val windowManager: BoardWindowManager by instance()
    private val scope: ThemeScope by instance()
    private val theme: Theme get() = scope.theme
    private val inputBar: InputBarDelegate by instance()

    private lateinit var clipboardLayout: ClipboardLayout
    private lateinit var clipboardPagesAdapter: ClipboardPagesAdapter
    private var wasAttached = false
    private var attachmentGeneration = 0
    private var previousBar = View.VISIBLE
    private var previousHeight = 0
    private var referenceRoot: LinearLayout? = null
    private val referenceToolbar by lazy {
        ClipboardHistoryToolbar(context, scope,
            onBack = { returnTo?.invoke() ?: windowManager.attachWindow(KeyboardWindow) },
            onTab = { clipboardLayout.viewPager.setCurrentItem(it, false) },
            onClear = ::clearCurrentPage,
            backToSegments = returnTo != null,
        )
    }

    override val showTitle: Boolean get() = !theme.isIosStyle

    private val prefs = AppPrefs.defaultInstance().clipboard
    private val clipboardReturnAfterPaste by prefs.clipboardReturnAfterPaste

    private val clipboardBeansPager by lazy {
        Pager(PagingConfig(pageSize = 16)) { ClipboardHelper.allBeans() }
    }
    private val collectionBeansPager by lazy {
        Pager(PagingConfig(pageSize = 16)) { CollectionHelper.allBeans() }
    }
    private var clipboardBeansSubmitJob: Job? = null
    private var collectionBeansSubmitJob: Job? = null

    private val clipboardBeansAdapter by lazy {
        object : ClipboardAdapter(scope) {
            override fun onPaste(bean: DatabaseBean) {
                val text = bean.text ?: return
                paste(text)
            }

            override fun onPin(id: Int) {
                service.lifecycleScope.launch { ClipboardHelper.pin(id) }
            }

            override fun onUnpin(id: Int) {
                service.lifecycleScope.launch { ClipboardHelper.unpin(id) }
            }

            override fun onEdit(id: Int) {
                AppUtils.launchClipEdit(context, id, ClipEditActivity.FROM_CLIPBOARD)
            }

            override fun onShare(bean: DatabaseBean) {
                val text = bean.text ?: return
                launchTextSharing(text)
            }

            override fun onSegment(bean: DatabaseBean) {
                val text = bean.text ?: return
                windowManager.attachWindow(SegmentsWindow(di, text))
            }

            override fun onCollect(bean: DatabaseBean) {
                service.lifecycleScope.launch {
                    CollectionHelper.addNewBean(bean.text ?: "")
                }
            }

            override fun onDelete(id: Int) {
                service.lifecycleScope.launch { ClipboardHelper.delete(id) }
            }

            override val enableCollection: Boolean = true
        }
    }

    private val collectionBeansAdapter by lazy {
        object : ClipboardAdapter(scope) {
            override fun onPaste(bean: DatabaseBean) {
                val text = bean.text ?: return
                paste(text)
            }

            override fun onEdit(id: Int) {
                AppUtils.launchClipEdit(context, id, ClipEditActivity.FROM_COLLECTION)
            }

            override fun onShare(bean: DatabaseBean) {
                val text = bean.text ?: return
                launchTextSharing(text)
            }

            override fun onSegment(bean: DatabaseBean) {
                val text = bean.text ?: return
                windowManager.attachWindow(SegmentsWindow(di, text))
            }

            override fun onDelete(id: Int) {
                service.lifecycleScope.launch { CollectionHelper.delete(id) }
            }

            override val enableCollection: Boolean = false
        }
    }

    private val clipboardPage by lazy {
        ClipboardPageUi(context, scope).apply {
            recyclerView.apply {
                layoutManager = verticalLayoutManager()
                adapter = clipboardBeansAdapter
            }
            clipboardBeansAdapter.addLoadStateListener { state ->
                showEmpty(state.refresh is LoadState.NotLoading && clipboardBeansAdapter.itemCount == 0,
                    "暂无最近记录\n复制文字后会显示在这里")
            }
        }
    }

    private val collectionPage by lazy {
        ClipboardPageUi(context, scope).apply {
            recyclerView.apply {
                layoutManager = verticalLayoutManager()
                adapter = collectionBeansAdapter
            }
            collectionBeansAdapter.addLoadStateListener { state ->
                showEmpty(state.refresh is LoadState.NotLoading && collectionBeansAdapter.itemCount == 0,
                    "暂无收藏\n长按记录可以收藏")
            }
        }
    }

    private fun createClipboardLayout() = ClipboardLayout(context, scope).apply {
        clipboardLayout = this
        clipboardPagesAdapter = object : ClipboardPagesAdapter() {
            override fun getItemCount(): Int = 2
            override fun onCreatePage(position: Int): ClipboardPageUi = when (position) {
                0 -> clipboardPage
                else -> collectionPage
            }
        }
        viewPager.apply {
            adapter = clipboardPagesAdapter
        }
        titleUi.apply {
            tabLayout.onConfigureTab(viewPager) { tabUi, position ->
                configureTab(tabUi, position)
            }
            deleteAllButton.setOnClickListener {
                clearCurrentPage()
            }
        }
    }

    override fun onCreateView(): View {
        val pages = createClipboardLayout()
        if (!theme.isIosStyle) return pages
        pages.viewPager.registerOnPageChangeCallback(object : androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) { referenceToolbar.select(position) }
        })
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(scope.colors.keyboardBackColor)
            addView(referenceToolbar, LinearLayout.LayoutParams(-1, context.dp(64)))
            addView(pages, LinearLayout.LayoutParams(-1, 0, 1f))
            referenceRoot = this
        }
    }

    private fun clearCurrentPage() {
        if (OfflinePrivacyPolicy.sensitiveEditor) return
        when (clipboardLayout.viewPager.currentItem) {
            0 -> promptDeleteAll { ClipboardHelper.deleteAll(true) }
            else -> promptDeleteAll { CollectionHelper.deleteAll(CollectionHelper.haveUnpinned()) }
        }
    }

    private fun paste(text: String) {
        if (OfflinePrivacyPolicy.sensitiveEditor) return
        val generation = attachmentGeneration
        service.commitPanelText(text, isActive = {
            wasAttached && generation == attachmentGeneration && !OfflinePrivacyPolicy.sensitiveEditor
        }) { success ->
            if (success && clipboardReturnAfterPaste && wasAttached && generation == attachmentGeneration) {
                windowManager.attachWindow(KeyboardWindow)
            }
        }
    }

    private fun launchTextSharing(text: String) {
        val target = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(target, null).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        service.startActivity(chooser)
    }

    private fun promptDeleteAll(action: suspend () -> Unit) {
        // IME 服务层弹窗：经 service.showDialog 挂到输入法窗口 token 上展示。
        service.showDialog(
            GlassDialog(context, SettingsPalette.isNightMode(context)).apply {
                title(context.getString(R.string.delete_all))
                message(if (clipboardLayout.viewPager.currentItem == 0)
                    "删除未固定的历史记录？固定记录和系统剪贴板会保留。"
                else context.getString(R.string.ask_to_delete_all))
                buttons(
                    cancelLabel = context.getString(R.string.cancel),
                    positiveLabel = context.getString(R.string.ok),
                    onPositive = {
                        service.lifecycleScope.launch {
                            action()
                        }
                    },
                )
            },
        )
    }

    private fun configureTab(
        tabUi: InputTabLayout.TabUi,
        position: Int,
    ) {
        val label =
            when (position) {
                0 -> R.string.clipboard
                else -> R.string.collection
            }
        tabUi.label.apply {
            setText(label)
            textSize = theme.style.candidateTextSize
            setTypeface(theme.fonts.candidate, Typeface.BOLD)
            setTextColor(scope.colors.keyTextColor)
        }
    }

    override fun onAttached() {
        wasAttached = true
        attachmentGeneration++
        if (theme.isIosStyle) {
            previousBar = inputBar.view.visibility
            previousHeight = windowManager.view.layoutParams.height
            val extra = if (previousBar != View.GONE) inputBar.view.height.takeIf { it > 0 }
                ?: context.dp(inputBar.themedHeight) else 0
            inputBar.view.visibility = View.GONE
            windowManager.view.updateLayoutParams { height = previousHeight + extra }
        }
        clipboardLayout.viewPager.setCurrentItem(initialTab, false)
        if (theme.isIosStyle) referenceToolbar.select(initialTab)
        refreshColors()
        if (OfflinePrivacyPolicy.sensitiveEditor) {
            clipboardPage.showEmpty(true, "当前输入框不显示剪贴板记录")
            collectionPage.showEmpty(true, "当前输入框不显示收藏")
            return
        }
        clipboardBeansSubmitJob = service.lifecycleScope.launch {
            clipboardBeansPager.flow.collect {
                clipboardBeansAdapter.submitData(it)
            }
        }
        collectionBeansSubmitJob = service.lifecycleScope.launch {
            collectionBeansPager.flow.collect {
                collectionBeansAdapter.submitData(it)
            }
        }
    }

    override fun onDetached() {
        wasAttached = false
        attachmentGeneration++
        clipboardBeansAdapter.dismissPopupMenu()
        collectionBeansAdapter.dismissPopupMenu()
        clipboardBeansSubmitJob?.cancel()
        collectionBeansSubmitJob?.cancel()
        if (theme.isIosStyle) {
            inputBar.view.visibility = previousBar
            windowManager.view.updateLayoutParams { height = previousHeight }
        }
    }

    override fun refreshColors() {
        if (!wasAttached) return
        referenceRoot?.setBackgroundColor(scope.colors.keyboardBackColor)
        if (theme.isIosStyle) referenceToolbar.refreshColors()
        clipboardLayout.titleUi.deleteAllButton.refreshColors()
        clipboardLayout.titleUi.tabLayout.reconfigureTabs { tabUi, position ->
            configureTab(tabUi, position)
        }
        clipboardBeansAdapter.refreshColors()
        collectionBeansAdapter.refreshColors()
        clipboardPage.refreshColors()
        collectionPage.refreshColors()
    }

    override fun onCreateBarView(): View? {
        if (theme.isIosStyle) return null
        val back = returnTo ?: return clipboardLayout.titleUi.root
        return android.widget.LinearLayout(context).apply {
            addView(android.widget.TextView(context).apply { text = "‹ 分词"; textSize = 15f; setTextColor(scope.colors.keyTextColor); gravity = android.view.Gravity.CENTER; contentDescription = "返回分词"; setOnClickListener { back() } }, android.widget.LinearLayout.LayoutParams(context.resources.displayMetrics.density.times(68).toInt(), -1))
            (clipboardLayout.titleUi.root.parent as? android.view.ViewGroup)?.removeView(clipboardLayout.titleUi.root)
            addView(clipboardLayout.titleUi.root, android.widget.LinearLayout.LayoutParams(0, -1, 1f))
        }
    }
}
