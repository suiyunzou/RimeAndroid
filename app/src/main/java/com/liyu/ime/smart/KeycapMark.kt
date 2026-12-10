// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 键帽角标的**唯一**解析口径：键面显示什么，拨动就提交什么。
 *
 * 以前这条规则被拆成两处各写一遍：
 * - 显示：`KeyView` 直接取主题的 `label_symbol`（`Key.symbolLabel`），设置页预览取
 *   [KeyBindingLabels.defaultHint] 这张主题镜像表；
 * - 提交：先读 [SmartInputPrefs.binding] 的自定义绑定，没有才读主题 `swipe_*` 动作的
 *   `commit`（`KeyView.smartFlick` 与 `SmartKeyboardTouchController.dispatchFlick`）。
 *
 * 两条来源一旦不同——用户在设置里把某个键的角标配成中文标点（`text:、`），或主题把
 * `label_symbol` 与 `commit` 写成两种标点——键面就会画着英文半角符号、按下去上屏的却是
 * 中文标点，也就是「展示效果与设置时不一致」。把取值收进这里以后，实机键帽、设置页按键
 * 预览与「显示按键角标」动效卡调用同一个函数，显示与提交不会再各走一条路。
 *
 * 解析顺序（先到先得）：
 * 1. [binding] 非空：用户的自定义绑定。`text:` 取其内容（`text:` 空内容表示「不输入」，
 *    结果就是空串，**不能**再退回主题，否则键面会承诺它并不提交的字）；`action:` 取动作名。
 * 2. [committedText] 非空：这次拨动真正会提交的文字，即主题 `swipe_*` 的 `commit`。
 *    主题角标与提交对不上时以这里为准，因为这才是按下键之后上屏的东西。
 * 3. [themeMark]：主题 `label_symbol`。只在这条拨动本来就不提交文字时使用——例如 Shift
 *    的 `swipe_down: Mode_switch` 是切换中英，没有字符可提交，键面继续显示 `EN`。
 *
 * 纯函数：不读 Android、不碰 Canvas，单测可以直接验算。
 */
object KeycapMark {
    fun resolve(binding: String?, committedText: String?, themeMark: String): String = when {
        binding != null -> KeyBindingLabels.label(binding)
        committedText.isNullOrEmpty() -> themeMark
        else -> committedText
    }

    /**
     * 一次拨动真正会提交的文字。
     *
     * 与 `KeyView.smartFlick` / `SmartKeyboardTouchController.dispatchFlick` 同一条解析：
     * 先看当前方向的映射，上拨没有映射时沿用下拨；只有带文本 `commit` 的动作才算有文字，
     * 切中英、剪切粘贴这类动作返回 null，角标继续用主题符号。
     */
    fun flickCommitText(
        direction: FlickDirection,
        upAction: String?,
        downAction: String?,
    ): String? {
        if (direction == FlickDirection.OFF) return null
        val mapped = if (direction == FlickDirection.UP) upAction ?: downAction else downAction
        return mapped?.takeIf { it.isNotEmpty() }
    }
}
