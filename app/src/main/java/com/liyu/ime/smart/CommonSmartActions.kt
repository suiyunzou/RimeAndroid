// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 全键盘与九宫格共用的 `smart_input` 动作名。
 *
 * 这些动作只做实机运行时的事，参数里不含用户数据；设置页与键盘两侧都从这里取名字，
 * 避免同一个语义在两处写成不同的字符串。
 */
object CommonSmartActions {
    /**
     * 长按回车换行。换行是纯文本，不能走 Return 键码——那会触发编辑器的「发送/搜索」。
     * 组合中的拼音先丢弃，已上屏的文本不动。
     */
    const val LINE_BREAK = "line_break"

    /** 重输：丢弃正在组合的拼音，已上屏的文本不动（九宫格「重输」键）。 */
    const val CLEAR_COMPOSITION = "discard_composition"
}
