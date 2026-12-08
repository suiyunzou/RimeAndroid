// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 输入页的行集，按当前键盘形态决定。
 *
 * - 全键盘：拼音纠错（开时再出三种纠错样式）、整句候选、模糊拼音、滑行输入、拼音光标移动。
 * - 九宫格：模糊拼音、拼音光标移动（九宫格暂无拼音纠错）。
 *
 * 只有「整句候选」「滑行输入」是进阶项，行右侧带小绿芽；其余行不带标记。
 * 纯逻辑，页面只照着渲染。
 */
enum class InputPageRow(
    /** 是否属于进阶项（行右侧、开关前的小绿芽）。 */
    val advanced: Boolean = false,
) {
    CORRECTION,
    /** 拼音纠错打开后出现的三档样式；不是独立开关，不参与行集布尔判断。 */
    CORRECTION_STYLES,
    SENTENCE(advanced = true),
    FUZZY,
    GLIDE(advanced = true),
    PINYIN_CURSOR,
}

object InputPagePlan {
    /**
     * @param layout 当前键盘形态，`qwerty` 或 `t9`
     * @param correction 「拼音纠错」是否打开，决定三种样式入口是否出现
     */
    fun rows(layout: String, correction: Boolean): List<InputPageRow> =
        if (layout == "t9") {
            listOf(InputPageRow.FUZZY, InputPageRow.PINYIN_CURSOR)
        } else {
            buildList {
                add(InputPageRow.CORRECTION)
                if (correction) add(InputPageRow.CORRECTION_STYLES)
                add(InputPageRow.SENTENCE)
                add(InputPageRow.FUZZY)
                add(InputPageRow.GLIDE)
                add(InputPageRow.PINYIN_CURSOR)
            }
        }
}
