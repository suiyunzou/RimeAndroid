// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.data.theme.ThemeManager
import com.liyu.data.theme.model.KeyActionToken

/**
 * 「键帽角标」（左上角的拨动符号）与「按键提示」（主题给键帽配的小字）的**唯一判据**。
 *
 * 实时键盘（[com.liyu.ime.keyboard.KeyView]）与设置页预览
 * （[SmartKeyboardPreview]）都调用这里。以前两处各写一份条件：预览多了一层
 * 「拨动方向」，实时键只看 `showFlick`，于是同一个开关在两处表现不同——关掉角标后
 * 预览与示意图像素不变，真机却少了 31% 的角标像素。
 *
 * 判据只有三条，全部由调用方传入原始事实，方便单测：
 * 1. 智能特性开启（[smartFeaturesEnabled]）；
 * 2. 拨动可用：方向不是「关闭」，或者方向关闭但「退格键」仍可拨（[flickEnabled]）；
 * 3. 角标开关没被关掉（[hideKeySymbol]），且这个键确实有东西可画
 *    （自定义绑定，或主题给的非图标、单行符号）。
 */
object KeyBadgePolicy {
    /**
     * 这个键当前是否参与拨动。
     *
     * 方向选「关闭」时字母不拨，但「退格键」开关打开后 ⌫ 照常拨——实时键盘一直如此，
     * 预览此前漏掉这一层，方向关闭时连 ⌫ 的角标也不画。
     */
    fun flickEnabled(
        direction: FlickDirection,
        backspaceOnly: Boolean,
        backspaceKey: Boolean,
    ): Boolean = direction != FlickDirection.OFF || (backspaceOnly && backspaceKey)

    /**
     * 是否画左上角角标。
     *
     * @param hasBinding 这个键在当前拨动方向上有自定义绑定（短语/动作）。
     * @param mark 没有自定义绑定时画的主题符号（如 `1`、`@`）；空串表示没有。
     * @param markIsIcon [mark] 是图标字体：角标位置画不了图标，交给标签路径处理。
     */
    fun showsCornerBadge(
        smartFeaturesEnabled: Boolean,
        direction: FlickDirection,
        backspaceOnly: Boolean,
        backspaceKey: Boolean,
        hideKeySymbol: Boolean,
        hasBinding: Boolean,
        mark: String,
        markIsIcon: Boolean = false,
    ): Boolean {
        if (!smartFeaturesEnabled || hideKeySymbol) return false
        if (!flickEnabled(direction, backspaceOnly, backspaceKey)) return false
        return hasBinding || (mark.isNotEmpty() && !markIsIcon && '\n' !in mark)
    }

    /** 是否画「按键提示」：主题配了提示且开关没关。上下两个符号位共用这一条。 */
    fun showsKeyHint(hideKeyHint: Boolean, hint: String): Boolean = !hideKeyHint && hint.isNotEmpty()

    /**
     * 当前主题给这个键配的提示文字。
     *
     * 实时键盘的 `Key.hint` 来自主题 `TextKey.hint`；预览没有 `Key` 对象，于是以前
     * 完全不画提示，「显示按键提示」这个开关在预览里永远没有效果。这里按主题的
     * `click` / `label` 记号建一张 记号→提示 的表，预览按同一个记号取，和实机同一来源。
     *
     * 随包主题目前一个 `hint:` 都没有，所以正常配置下返回空串；表按主题缓存，绘制
     * 路径上只做一次 map 查找。
     */
    fun themeHint(key: String, t9: Boolean): String {
        if (t9) return ""
        val id = key.lowercase()
        return themeHints()[id].orEmpty()
    }

    @Volatile
    private var cachedThemeName: String? = null

    @Volatile
    private var cachedHints: Map<String, String> = emptyMap()

    private fun themeHints(): Map<String, String> {
        val theme = runCatching { ThemeManager.activeTheme }.getOrNull() ?: return emptyMap()
        val name = theme.name
        if (cachedThemeName == name) return cachedHints
        val out = LinkedHashMap<String, String>()
        for (keyboard in theme.presetKeyboards.values) {
            for (definition in keyboard.keys) {
                val hint = definition.hint.trim()
                if (hint.isEmpty()) continue
                val token = when (val click = definition.click) {
                    is KeyActionToken.Plain -> click.token
                    is KeyActionToken.Inline -> click.commit ?: click.text ?: ""
                    null -> ""
                }
                val label = definition.label
                for (alias in listOf(token, label)) {
                    val id = alias.trim().lowercase()
                    if (id.isNotEmpty() && !out.containsKey(id)) out[id] = hint
                }
            }
        }
        cachedHints = out
        cachedThemeName = name
        return out
    }
}
