// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.data.theme.model.KeyActionToken
import com.liyu.data.theme.model.PresetKey
import com.liyu.data.theme.model.TextKeyboard

/**
 * 数字页底部键帽上已经能直接打出的字符。
 *
 * 数字页上方那条标点条（[ReferencePunctuationStrip]）只该补充键盘上没有的符号：底部键帽
 * 已经有 `?`，顶上再来一个 `？` 就是重复。这里从**当前主题的键盘定义**里把这些字符取出来，
 * 供 [ReferencePunctuationCatalog.marksExcept] 做差集——换主题、改布局都自动跟着变，
 * 不维护手写黑名单。
 *
 * 只读数据模型（`TextKeyboard` / `PresetKey`），不碰 Android，因此可以直接单测。
 */
object NumericPageMarks {
    /** 数字页首个数字块的键帽，顺序固定；三种判据共用这一份。 */
    private val DIGIT_LABELS = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")

    /** 九宫格样式数字页的列数。 */
    const val T9_COLUMNS = 3

    /** 横排数字页的列数。 */
    const val ROW_COLUMNS = 10

    /**
     * 数字页的唯一判据：`Keyboard`（运行时键位）、`NumericPageMarks`（主题定义）与
     * `InputBarDelegate`（标点条去重）都走这一个函数，避免三处各判一套。
     *
     * - 横排数字页：10 列，前十个键帽是 `1`…`0`；
     * - 九宫格样式数字页：3 列，前九个键帽是 `1`…`9`，前十二个键里有 `0` 和一枚删除键。
     *
     * 返回数字块的列数（[ROW_COLUMNS] / [T9_COLUMNS]），`null` 表示这不是数字页。普通
     * 3 列字母键盘既没有 `1`…`9` 键帽也没有删除键，不会被误判。
     *
     * @param labels 按主题顺序排列的键帽文字（含具名预设键自己声明的键帽）
     * @param columns 首行的可点击键数；主题的 `columns` 与实际首行取较小者由调用方决定
     * @param hasBackspace 前十二个键里是否存在删除键
     */
    fun pageColumns(labels: List<String>, columns: Int, hasBackspace: Boolean): Int? {
        if (labels.isEmpty()) return null
        if (columns == ROW_COLUMNS && labels.size >= ROW_COLUMNS && labels.take(ROW_COLUMNS) == DIGIT_LABELS) {
            return ROW_COLUMNS
        }
        if (columns == T9_COLUMNS && labels.size >= 12 && hasBackspace &&
            labels.take(9) == DIGIT_LABELS.take(9) && labels.take(12).contains("0")
        ) {
            return T9_COLUMNS
        }
        return null
    }

    /**
     * 这个键盘是不是数字页。
     *
     * 只要求键数多于十个，不假设总行数——主题可以给数字页加行，但「开头是数字块」是它
     * 之所以是数字页的原因。
     */
    fun isNumericPage(keyboard: TextKeyboard): Boolean {
        val keys = keyboard.keys
        if (keys.size <= DIGIT_LABELS.size) return false
        return pageColumns(keys.map { labelOf(it) }, keyboard.columns, hasBackspaceKey(keys)) != null
    }

    /** 主题里那个数字页键盘；找不到返回 `null`，调用方据此保持标点条完整。 */
    fun numericKeyboard(keyboards: Collection<TextKeyboard>): TextKeyboard? =
        keyboards.firstOrNull { isNumericPage(it) }

    /**
     * 当前应当展示的数字页键盘。
     *
     * 先按 [NumberPageLayout] 的形态与 0 位置找对应 id（主题缺页时它已经回退到横排页），
     * 再退回「任何一个数字页」——换主题、改过主题副本都能落到真实存在的页上。
     */
    fun numericKeyboard(keyboards: Map<String, TextKeyboard>, style: String?, zero: String?): TextKeyboard? {
        val target = NumberPageLayout.keyboard(style, zero, keyboards.keys)
        keyboards[target]?.takeIf { isNumericPage(it) }?.let { return it }
        return keyboards.values.firstOrNull { isNumericPage(it) }
    }

    /**
     * 该键盘所有能直接上屏的文本。
     *
     * 覆盖单击、双击、长按与上下滑动：它们都会把字符送进输入框，键帽上也可能标出来。
     * 内联动作直接取 `commit`/`text`；具名预设键到 `preset_keys` 里查。
     */
    fun committable(keyboard: TextKeyboard, presetKeys: Map<String, PresetKey>): Set<String> {
        val out = LinkedHashSet<String>()
        for (key in keyboard.keys) {
            val tokens = listOfNotNull(
                key.click,
                key.doubleClick,
                key.longClick,
                key.swipeUp,
                key.swipeDown,
                key.swipeLeft,
                key.swipeRight,
            )
            for (token in tokens) {
                when (token) {
                    is KeyActionToken.Inline -> {
                        addText(out, token.commit)
                        addText(out, token.text)
                    }

                    is KeyActionToken.Plain -> {
                        val preset = presetKeys[token.token]
                        if (preset != null) {
                            addText(out, preset.commit)
                            addText(out, preset.text)
                        }
                    }
                }
            }
        }
        return out
    }

    private fun addText(out: MutableSet<String>, value: String?) {
        if (!value.isNullOrEmpty()) out.add(value)
    }

    /** 键帽文字：优先键自己的 `label`，否则取内联动作的 `label`。 */
    private fun labelOf(key: TextKeyboard.TextKey): String {
        if (key.label.isNotEmpty()) return key.label
        return (key.click as? KeyActionToken.Inline)?.label.orEmpty()
    }

    /** 前十二个键里有没有删除键：具名预设键按 token 名判断，内联动作按键帽判断。 */
    private fun hasBackspaceKey(keys: List<TextKeyboard.TextKey>): Boolean =
        keys.take(12).any { key ->
            val token = key.click
            when (token) {
                is KeyActionToken.Plain -> token.token.contains("backspace", ignoreCase = true)
                is KeyActionToken.Inline -> (token.label ?: "") == "⌫" || token.commit == "\b"
                null -> key.label == "⌫"
            }
        }
}
