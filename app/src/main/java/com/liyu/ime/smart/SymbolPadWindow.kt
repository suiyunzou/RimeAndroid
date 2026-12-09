// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.res.Configuration
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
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
 * 26 键符号页窗口。
 *
 * 为什么不是主题键盘页：符号页要把「符号」画得比标点宽、⌫ 比标点略宽、空格吃掉剩余宽度，
 * 主题的等宽网格表达不了；这一页与九宫格数字面板一样自绘，几何只此一份
 * （[SymbolPadGeometry]）。顶部那条常用标点条不归它管：那条条挂在候选栏格位
 * （`InputBarDelegate`），所以本页与 26 键逐像素等高。
 *
 * 输入全部走既有通道：字符 `text:`、删除 `KEYCODE_DEL`、空格/回车各自的键码、长按回车
 * `line_break`。分类内容读随包符号目录（[ReferenceSymbolCatalog]），不新增数据文件。
 */
class SymbolPadWindow(di: DI) : BoardWindow.NoBarBoardWindow(di), InputBroadcastReceiver {
    override val keepsKeyboardFooter: Boolean = true

    private val manager: BoardWindowManager by instance()
    private val scope: ThemeScope by instance()
    private val theme: Theme by instance()
    private val common: CommonKeyboardActionListener by instance()
    private val enterDisplay: EnterKeyDisplayDelegate by instance()
    private val keyboardWindow: KeyboardWindow by instance()
    private val prefs by lazy { SmartInputPrefs(context) }

    /** 随包符号目录只读一次：分类键与分类页都从这里取。 */
    private val symbolGroups by lazy { ReferenceSymbolCatalog.groups }

    private val pad by lazy {
        SymbolPadView(context).apply {
            ink = { scope.color(it) }
            onCommit = { text -> if (text.isNotEmpty()) common.listener.onSmartAction("text:$text") }
            onDelete = { common.listener.onKey(KeyEvent.KEYCODE_DEL, 0) }
            onLetters = { backToKeyboard() }
            onEmoji = { common.listener.onSmartAction("emoji") }
            onNumbers = { manager.attachWindow(NumberPadWindow(di)) }
            onSpace = { common.listener.onKey(KeyEvent.KEYCODE_SPACE, 0) }
            onEnter = { common.listener.onKey(KeyEvent.KEYCODE_ENTER, 0) }
            onLineBreak = { common.listener.onSmartAction(CommonSmartActions.LINE_BREAK) }
            onSymbolCategory = { page = SymbolPadSpec.categoryPage(symbolGroups, SymbolPadSpec.CATEGORY_IDS.first()) }
            onCategory = { id -> page = SymbolPadSpec.categoryPage(symbolGroups, id) }
            onHome = { page = SymbolPadSpec.HOME }
            onSwipe = { forward ->
                val current = page
                if (current.categoryId != null) {
                    val next = SymbolPadSpec.categoryPage(
                        symbolGroups,
                        current.categoryId,
                        current.pageIndex + if (forward) 1 else -1,
                    )
                    // 已经在第一屏/最后一屏：不重建页面，避免一次误滑把版式刷一遍。
                    if (next.pageIndex != current.pageIndex) page = next
                }
            }
        }
    }

    private val root by lazy {
        FrameLayout(context).apply { addView(pad, FrameLayout.LayoutParams(-1, -1)) }
    }

    override fun onCreateView(): View = root

    override fun onAttached() {
        pad.edgeInsetPx = sidePaddingPx()
        pad.page = SymbolPadSpec.HOME
        pad.enterLabel = enterDisplay.keyLabel
        pad.holdReturnLineBreak = prefs.holdReturnLineBreak
        root.background = scope.drawable("keyboard_back_color")
        // 与九宫格数字面板同一份高度预算：正文 + 共享底栏，横屏再受面板预算约束。
        // 从九宫格键盘（高度可自定义）进来也回到 26 键口径，符号页不跟着别的页变高。
        manager.view.layoutParams = manager.view.layoutParams?.apply { height = panelHeightPx() }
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

    /** 底行「ABC」：回 26 键字母页，页签与缓存的键盘视图都还在原处。 */
    private fun backToKeyboard() {
        manager.attachWindow(keyboardWindow)
    }
}
