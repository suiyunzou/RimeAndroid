// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import com.liyu.data.theme.model.TextKeyboard
import com.liyu.ime.broadcast.EnterKeyDisplayDelegate
import com.liyu.ime.broadcast.InputBroadcastReceiver
import com.liyu.ime.keyboard.CommonKeyboardActionListener
import com.liyu.ime.keyboard.KeyboardWindow
import com.liyu.ime.keyboard.LandscapeShapeState
import com.liyu.ime.window.BoardWindow
import com.liyu.ime.window.BoardWindowManager
import org.kodein.di.DI
import org.kodein.di.instance

/**
 * 九宫格数字面板窗口：混合数字/符号页的 `12/34` 键打开它（26 键 `123` 先到混合页）。
 *
 * 为什么不是主题键盘页：符号条要压在前三行上、四格等分，主题的网格布局（行高统一、
 * 键不可跨行）表达不了；而 `Keyboard` 的九宫格几何属于其他支线的文件，不能在数字页里
 * 另开一套网格。所以这里按用户要求的「专用数字页视图」实现：键的内容仍从主题的
 * `number_t9_right` / `number_t9_bottom` 页读取（[NumberPadSpec.from]），几何与触控由
 * [NumberPadView] 自绘，输入全部转交给既有通道（`text:` / `KEYCODE_DEL` /
 * `KEYCODE_SPACE` / `KEYCODE_ENTER` / `symbols` / `emoji`），不新增输入逻辑。
 *
 * 高度：正文取 26 键正文高度 [SmartInputPrefs.referenceKeyboardHeight]，与主键盘
 * 「三行字母 + 一行动作」同一体系，四行合计恰好等于 26 键数字页，绝不会把键盘顶高。
 */
class NumberPadWindow(di: DI) : BoardWindow.NoBarBoardWindow(di), InputBroadcastReceiver {
    override val keepsKeyboardFooter: Boolean = true

    private val manager: BoardWindowManager by instance()
    private val scope: ThemeScope by instance()
    private val theme: Theme by instance()
    private val common: CommonKeyboardActionListener by instance()
    private val enterDisplay: EnterKeyDisplayDelegate by instance()
    private val keyboardWindow: KeyboardWindow by instance()
    private val prefs by lazy { SmartInputPrefs(context) }

    private val pad by lazy {
        NumberPadView(context).apply {
            ink = { scope.color(it) }
            onCommit = { text -> if (text.isNotEmpty()) common.listener.onSmartAction("text:$text") }
            onDelete = { common.listener.onKey(KeyEvent.KEYCODE_DEL, 0) }
            onLetters = { backToKeyboard() }
            onSymbols = { common.listener.onSmartAction("symbols_detail") }
            onEmoji = { common.listener.onSmartAction("emoji") }
            onSpace = { common.listener.onKey(KeyEvent.KEYCODE_SPACE, 0) }
            onEnter = { common.listener.onKey(KeyEvent.KEYCODE_ENTER, 0) }
            onLineBreak = { common.listener.onSmartAction(CommonSmartActions.LINE_BREAK) }
        }
    }

    private val root by lazy {
        FrameLayout(context).apply { addView(pad, FrameLayout.LayoutParams(-1, -1)) }
    }

    override fun onCreateView(): View = root

    override fun onAttached() {
        pad.spec = NumberPadSpec.from(numericThemePage(), theme.presetKeys)
        // 编辑器有动作时写「发送 / 搜索」，没有动作时写「换行」（主题给的是占位符 `↵`）。
        pad.enterLabel = NumberPadEnterLabel.of(enterDisplay.keyLabel)
        pad.holdReturnLineBreak = prefs.holdReturnLineBreak
        pad.resetRail()
        root.background = scope.drawable("keyboard_back_color")
        // 高度按 26 键数字页的同一份预算：正文 + 共享底栏；横屏再受面板预算约束。
        manager.view.layoutParams = manager.view.layoutParams?.apply { height = panelHeightPx() }
    }

    override fun onDetached() = Unit

    override fun refreshColors() {
        root.background = scope.drawable("keyboard_back_color")
        pad.invalidate()
    }

    override fun onEnterKeyLabelUpdate(label: String) {
        pad.enterLabel = NumberPadEnterLabel.of(label)
    }

    /**
     * 当前应当采用的数字面板主题页。
     *
     * 面板版式已固定（0 恒在 8 正下方、末行「符号 0 .」），两页九宫格主题页解析出来的内容
     * 等价，所以这里按「用户选的那页 → 另一页九宫格页 → 横排页」依次取第一个真实存在的页：
     * 第三方主题只抄了 `number_t9_right` 时也能拿到自己的键帽文字，不会掉回内置兜底。
     */
    private fun numericThemePage(): TextKeyboard? {
        val pages = theme.presetKeyboards
        val candidates = listOf(
            NumberPageLayout.t9Keyboard(prefs.numberPageZero),
            NumberPageLayout.T9_BOTTOM_KEYBOARD,
            NumberPageLayout.T9_RIGHT_KEYBOARD,
            NumberPageLayout.ROW_KEYBOARD,
        ).distinct()
        return candidates.firstNotNullOfOrNull { pages[it] }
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

    /** 左下角「←」：回 26 键字母页，页签与缓存的键盘视图都还在原处。 */
    private fun backToKeyboard() {
        manager.attachWindow(keyboardWindow)
    }
}
