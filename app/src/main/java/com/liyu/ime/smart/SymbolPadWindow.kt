// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.res.Configuration
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import com.liyu.data.SymbolHistory
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.broadcast.EnterKeyDisplayDelegate
import com.liyu.ime.broadcast.InputBroadcastReceiver
import com.liyu.ime.keyboard.CommonKeyboardActionListener
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ime.keyboard.LandscapeShape
import com.liyu.ime.keyboard.LandscapeShapeState
import com.liyu.ime.window.BoardWindow
import com.liyu.ime.window.BoardWindowManager
import org.kodein.di.DI
import org.kodein.di.instance

/**
 * 26 键符号页窗口，两个页面态共用同一个窗口与同一份高度预算。
 *
 * - [SymbolPadMode.HOME]（默认）：26 键 `123` 进来的混合数字/符号页，版式沿用改造前的四行
 *   键帽，是 [SymbolPadView.onDetail] 的起点；
 * - [SymbolPadMode.DETAIL]：微信输入法 4.0.1 的详细符号页，三行符号 + 一条固定 94 px 格距、
 *   可横向滚动的分类栏；选中的多屏分类就地展开成屏位胶囊（自动展开、再点当前屏收起）。
 *
 * 为什么不是主题键盘页：符号页要把 `符号` 画得比标点宽、⌫ 比标点略宽、空格吃掉剩余宽度，
 * 主题的等宽网格表达不了；这一页与九宫格数字面板一样自绘，几何只此一份
 * （[SymbolPadGeometry]）。顶部那条常用标点条不归它管：那条条挂在候选栏格位
 * （`InputBarDelegate`），所以本页与 26 键逐像素等高。
 *
 * 输入全部走既有通道：字符 `text:`、删除 `KEYCODE_DEL`、空格/回车各自的键码、长按回车
 * `line_break`。详细符号页的分类内容来自随包符号数据（[SymbolCategoryCatalog]），
 * 「最近使用」来自 [SymbolHistory]（只记详细符号页上屏的字符，不把 HOME 的数字算进去）。
 */
class SymbolPadWindow(
    di: DI,
    /** 初始页面态；默认 HOME，保持 26 键 `123` 的现状。 */
    private val initial: SymbolPadMode = SymbolPadMode.HOME,
) : BoardWindow.NoBarBoardWindow(di), InputBroadcastReceiver {
    override val keepsKeyboardFooter: Boolean = true

    private val manager: BoardWindowManager by instance()
    private val scope: ThemeScope by instance()
    private val theme: Theme by instance()
    private val common: CommonKeyboardActionListener by instance()
    private val enterDisplay: EnterKeyDisplayDelegate by instance()
    private val keyboardWindow: KeyboardWindow by instance()
    private val prefs by lazy { SmartInputPrefs(context) }

    /** 随包分类数据只读一次：底栏与内容都从这里取。 */
    private val categories by lazy { SymbolCategoryCatalog.load(context) }

    /**
     * 最近使用：只存详细符号页上屏的字符，容量两屏。
     *
     * 读写失败（文件系统异常、应用上下文还没就绪）时退回空历史：符号页照常能开，
     * 只是「最近使用」显示空态，不让一次 IO 把整页带崩。
     */
    private val history by lazy {
        runCatching { SymbolHistory(HISTORY_CAPACITY).apply { load() } }.getOrNull()
    }

    private var mode: SymbolPadMode = initial
    private var selectedCategoryId: String = SymbolCategoryCatalog.INITIAL_ID
    private var screenIndex: Int = 0
    private var screensOpen: Boolean = false

    private val pad by lazy {
        SymbolPadView(context).apply {
            ink = { scope.color(it) }
            onCommit = { text -> commit(text) }
            onDelete = { common.listener.onKey(KeyEvent.KEYCODE_DEL, 0) }
            onLetters = { backToKeyboard() }
            onEmoji = { common.listener.onSmartAction("emoji") }
            onNumbers = { manager.attachWindow(NumberPadWindow(di)) }
            onSpace = { common.listener.onKey(KeyEvent.KEYCODE_SPACE, 0) }
            onEnter = { common.listener.onKey(KeyEvent.KEYCODE_ENTER, 0) }
            onLineBreak = { common.listener.onSmartAction(CommonSmartActions.LINE_BREAK) }
            onDetail = { showDetail() }
            onCategory = { id -> selectCategory(id) }
            onScreen = { index -> selectScreen(index) }
            onToggleScreens = { open -> setScreensOpen(open) }
            onSwipeCategory = { forward -> swipeCategory(forward) }
        }
    }

    private val root by lazy {
        FrameLayout(context).apply { addView(pad, FrameLayout.LayoutParams(-1, -1)) }
    }

    override fun onCreateView(): View = root

    override fun onAttached() {
        pad.edgeInsetPx = sidePaddingPx()
        pad.enterLabel = enterDisplay.keyLabel
        pad.holdReturnLineBreak = prefs.holdReturnLineBreak
        root.background = scope.drawable("keyboard_back_color")
        // 与九宫格数字面板同一份高度预算：正文 + 共享底栏，横屏再受面板预算约束。
        // 从九宫格键盘（高度可自定义）进来也回到 26 键口径，符号页不跟着别的页变高。
        manager.view.layoutParams = manager.view.layoutParams?.apply { height = panelHeightPx() }
        // 入口直接是详细符号页时，同样让多屏分类一进来就展开胶囊。
        if (mode == SymbolPadMode.DETAIL) screensOpen = hasMultipleScreens(selectedCategoryId)
        refresh()
    }

    /**
     * 主题给键盘留的侧边距（px，左右各一份）。
     *
     * 26 键的按键视图比这块内容宽，可见边距从屏幕边缘算起；本页视图被同一份 padding 内缩，
     * 所以把这份宽度传给几何，扣掉后可见左右边距与字母页一致。悬浮面板没有这份侧边距。
     */
    private fun sidePaddingPx(): Int {
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape && LandscapeShapeState.current() == LandscapeShape.FLOATING) return 0
        val sidePadding = if (landscape) theme.style.keyboardPaddingLand else theme.style.keyboardPadding
        return (sidePadding * context.resources.displayMetrics.density).toInt()
    }

    override fun onDetached() = Unit

    override fun refreshColors() {
        root.background = scope.drawable("keyboard_back_color")
        pad.invalidate()
    }

    override fun onEnterKeyLabelUpdate(label: String) {
        pad.enterLabel = label
    }

    /** 当前页面态对应的整页数据。最外层只在这里拼一次，View 不持有页面逻辑。 */
    private fun refresh() {
        pad.page = when (mode) {
            SymbolPadMode.HOME -> SymbolPadSpec.HOME
            SymbolPadMode.DETAIL -> SymbolPadSpec.detailPage(
                categories = allCategories(),
                selectedId = selectedCategoryId,
                screenIndex = screenIndex,
                screensOpen = screensOpen,
            )
        }
    }

    /** 底栏顺序：最近使用在前，其余是随包分类；最近使用的内容每次现取（上屏后会变）。 */
    private fun allCategories(): List<SymbolCategory> {
        val recent = SymbolCategoryCatalog.recentCategory(orderedHistory())
        return listOf(recent) + categories
    }

    /** 最近使用的上屏顺序；历史不可用时是空表，分类照样出现在底栏。 */
    private fun orderedHistory(): List<String> =
        history?.let { runCatching { it.toOrderedList() }.getOrNull() }.orEmpty()

    private fun showDetail() {
        mode = SymbolPadMode.DETAIL
        selectedCategoryId = SymbolCategoryCatalog.INITIAL_ID
        screenIndex = 0
        // 多屏分类一进来就展示屏位胶囊，不用再点一次图标。
        screensOpen = hasMultipleScreens(selectedCategoryId)
        refresh()
    }

    private fun selectCategory(id: String) {
        selectedCategoryId = id
        screenIndex = 0
        screensOpen = hasMultipleScreens(id)
        refresh()
    }

    /** 屏位胶囊默认跟随：选中多屏分类自动展开，单屏分类保持收起。 */
    private fun hasMultipleScreens(id: String): Boolean =
        allCategories().firstOrNull { it.id == id }?.screens?.size?.let { it > 1 } ?: false

    private fun selectScreen(index: Int) {
        screenIndex = index
        screensOpen = true
        refresh()
    }

    private fun setScreensOpen(open: Boolean) {
        if (screensOpen == open) return
        screensOpen = open
        refresh()
    }

    /** 左右滑动换相邻分类；到两端就停住，不绕回。 */
    private fun swipeCategory(forward: Boolean) {
        if (mode != SymbolPadMode.DETAIL) return
        val ids = allCategories().map { it.id }
        val current = ids.indexOf(selectedCategoryId).coerceAtLeast(0)
        val next = (current + if (forward) 1 else -1).coerceIn(0, (ids.size - 1).coerceAtLeast(0))
        val changed = next != current || screensOpen
        selectedCategoryId = ids.getOrElse(next) { selectedCategoryId }
        screenIndex = 0
        // 滑到哪一类就展示哪一类的胶囊：多屏自动展开，单屏自动收起。
        screensOpen = hasMultipleScreens(selectedCategoryId)
        if (changed) refresh()
    }

    /**
     * 上屏一个字符。
     *
     * 详细符号页的上屏会记进「最近使用」；HOME 的数字与常用标点不记，否则最近使用会被
     * 数字挤满。停在最近使用分类时再上屏，顺序会变，顺手重画一遍。
     */
    private fun commit(text: String) {
        if (text.isEmpty()) return
        common.listener.onSmartAction("text:$text")
        if (mode != SymbolPadMode.DETAIL) return
        history?.let { store ->
            runCatching {
                store.insert(text)
                store.save()
            }
        }
        if (selectedCategoryId == SymbolCategoryCatalog.RECENT_ID) refresh()
    }

    private fun panelHeightPx(): Int {
        val density = context.resources.displayMetrics.density
        val referenceBody = (prefs.referenceKeyboardHeight * density).toInt()
        val footer = manager.footerHeight
        return NumberPadHeight.panelHeight(
            referenceBodyPx = referenceBody,
            footerPx = footer,
            maxPanelPx = LandscapeShapeState.bodyBudgetPx,
            minBodyPx = (NumberPadHeight.MIN_BODY_DP * density).toInt(),
        )
    }

    /** 底行「←」：回 26 键字母页，页签与缓存的键盘视图都还在原处。 */
    private fun backToKeyboard() {
        manager.attachWindow(keyboardWindow)
    }

    private companion object {
        /** 「最近使用」留两屏的容量，够回看又不至于把整页占满。 */
        const val HISTORY_CAPACITY = SymbolCategoryCatalog.SCREEN_CAPACITY * 2
    }
}
