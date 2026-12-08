// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 九宫格布局配置。位置永远是「槽位」，不是动作；槽位可以空着（键被收回键库）。
 *
 * 七个槽位的排布与运行时一致：右栏三行是 0/1/2，底排从左到右是 3、4、空格、5、6。
 * 可用功能 = 默认七个动作 + 键库里的「重输 / 123 / 颜文字」。
 */
data class T9LayoutConfig(
    val rowHeight: Int = 64,
    val square: Boolean = false,
    val sideWidth: String = "follow",
    val sideOnRight: Boolean = false,
    val symbols: List<String> = DEFAULT_SYMBOLS,
    /** 七个功能槽；空串表示空位（键被收起）。 */
    val functions: List<String> = FUNCTIONS,
    /** 底排五个格子的单键高度（dp），0 = 跟随默认底排高。顺序同 [BOTTOM_CELLS]。 */
    val bottomHeights: List<Int> = DEFAULT_BOTTOM_HEIGHTS,
) {
    val sideWeight: Float get() = when (sideWidth) { "narrow" -> .55f; "equal" -> 1f; else -> .8f }
    fun keyHeight(widthDp: Float): Float =
        (if (square) (widthDp - 6f) / (4f + sideWeight) else rowHeight.toFloat()).coerceIn(44f, 110f)

    /**
     * 三处共用列几何：设置预览、设置里的键盘示意图、运行时都是「四列 + 侧栏权重」。
     *
     * [width] 与 [padding] 用同一个长度单位（px 或 dp 都行），返回的每一段也是该单位。
     */
    fun columns(width: Float, padding: Float): T9Columns {
        val unit = (width - padding * 2) / (4f + sideWeight)
        val sideWidthPx = unit * sideWeight
        val sideStart = if (sideOnRight) width - padding - sideWidthPx else padding
        val gridStart = if (sideOnRight) padding + unit else padding + sideWidthPx
        val railStart = if (sideOnRight) padding else gridStart + 3f * unit
        return T9Columns(unit = unit, side = sideWidthPx, sideStart = sideStart, gridStart = gridStart, railStart = railStart)
    }

    /** 底排高度：取底排里最高的那一格，至少 [ACTION_HEIGHT]。总高上限由键盘面板继续约束。 */
    val actionHeight: Int get() = maxOf(ACTION_HEIGHT, BOTTOM_CELLS.indices.maxOf { bottomHeight(it) })

    /**
     * 底排单格**可见**高度的上限（dp）：格顶边不得越过上一行（字母行）文字的下沿。
     *
     * 默认底排高 [ACTION_HEIGHT] 的顶边正好与字母行底边齐平，所以「顶边不越过上一行底边」
     * 若按字面取到键帽底边，允许的增高恒为 0——调高会直接失效。这里把「上一行的底边」
     * 取成**上一行文字的下沿**：字在行内垂直居中，字高约 [LABEL_INK_DP]，于是最多能向
     * 上一行里长 `(行高 − 字高)/2 − 余量`。64 dp 行高对应 21 dp 增高，视觉上明显变高，
     * 又不会盖住 PQRS/TUV/WXYZ 的字。
     *
     * 三个消费方（运行时 [com.liyu.ime.smart.T9Window]、设置预览 [T9LayoutPreview]、
     * 键盘示意图 [SmartKeyboardPreview]）都只读 [bottomHeight]，因此上限只需在这里定义一次。
     */
    val maxVisibleBottomHeight: Int
        get() {
            val room = (rowHeight.coerceAtLeast(MIN_ROW_HEIGHT) - LABEL_INK_DP) / 2f - RAISE_GUARD_DP
            return (ACTION_HEIGHT + room.coerceAtLeast(0f)).toInt()
                .coerceIn(MIN_BOTTOM_HEIGHT, MAX_BOTTOM_HEIGHT)
        }

    /**
     * 「调高」命中带的上沿（px）：格子布局上边 → 画出来的键帽上沿 → 再往上
     * [BOTTOM_HANDLE_ABOVE_DP]。横向由调用方取整格宽度。
     */
    fun bottomHandleTop(cellTopPx: Float, density: Float): Float =
        cellTopPx + density * KEYCAP_INSET_DP - density * BOTTOM_HANDLE_ABOVE_DP

    /** 「调高」命中带的下沿（px）：可见键帽上沿往下 [BOTTOM_HANDLE_BELOW_DP]。 */
    fun bottomHandleBottom(cellTopPx: Float, density: Float): Float =
        cellTopPx + density * KEYCAP_INSET_DP + density * BOTTOM_HANDLE_BELOW_DP

    fun swap(first: Int, second: Int): T9LayoutConfig {
        if (first !in FUNCTIONS.indices || second !in FUNCTIONS.indices || first == second) return this
        val reordered = functions.toMutableList()
        val value = reordered[first]
        reordered[first] = reordered[second]
        reordered[second] = value
        return copy(functions = reordered)
    }

    /**
     * 把 [action] 放到 [slot]：它已经在别的槽里时原槽腾空（同一动作不会占两个键位）；
     * 目标槽原有的内容换成被拖来的那个，等价于交换。
     */
    fun place(slot: Int, action: String): T9LayoutConfig {
        if (slot !in FUNCTIONS.indices || action !in ALL_ACTIONS) return this
        val reordered = functions.toMutableList()
        val previous = reordered.indexOf(action)
        if (previous == slot) return this
        if (previous >= 0) reordered[previous] = ""
        reordered[slot] = action
        return copy(functions = reordered)
    }

    /** 把槽位清空：键被拖回键库。 */
    fun clear(slot: Int): T9LayoutConfig {
        if (slot !in FUNCTIONS.indices || functions[slot].isEmpty()) return this
        return copy(functions = functions.toMutableList().apply { this[slot] = "" })
    }

    /** 键库：可用功能里没有放进槽位的那些，顺序固定。 */
    val library: List<String> get() = ALL_ACTIONS.filter { it !in functions }

    /** 动作所在的槽位；不在键面上返回 `null`。 */
    fun slotOf(action: String): Int? = functions.indexOf(action).takeIf { it >= 0 }

    /** 底排某一格的新高度；0 恢复跟随默认。写入时按可见上限收口，避免存进看不见的高度。 */
    fun withBottomHeight(cell: Int, height: Int): T9LayoutConfig {
        if (cell !in BOTTOM_CELLS.indices) return this
        val heights = bottomHeights.toMutableList()
        while (heights.size < BOTTOM_CELLS.size) heights.add(0)
        heights[cell] = height.coerceIn(0, maxVisibleBottomHeight)
        return copy(bottomHeights = heights)
    }

    /** 某一格的实际高度（dp）：0 表示跟随默认底排高，超过可见上限时按上限绘制。 */
    fun bottomHeight(cell: Int): Int =
        (bottomHeights.getOrNull(cell)?.takeIf { it > 0 } ?: ACTION_HEIGHT)
            .coerceAtMost(maxVisibleBottomHeight)

    /** 读盘清洗：槽位数固定、空位保留、底排高度在范围内。 */
    fun normalized(): T9LayoutConfig =
        copy(functions = normalizeFunctions(functions), bottomHeights = normalizeHeights(bottomHeights))

    companion object {
        /** 默认底排（操作行）高度。 */
        const val ACTION_HEIGHT = 52

        /** 功能槽数量：右栏三行 + 底排四个功能格。 */
        const val SLOT_COUNT = 7

        /** 底排五格对应的槽位；`-1` 是空格。 */
        val BOTTOM_CELLS = listOf(3, 4, -1, 5, 6)

        val DEFAULT_SYMBOLS = listOf("，", "。", "？", "！")

        /** 默认七个功能槽，顺序即默认排布。 */
        val FUNCTIONS = listOf("backspace", "punctuation", "zero", "symbols", "emoji", "language", "enter")

        /** 键库里额外能拖出来的功能：重输 / 123 / 颜文字。 */
        val LIBRARY_ACTIONS = listOf("retrans", "numbers", "kaomoji")

        /** 所有可用功能。 */
        val ALL_ACTIONS = FUNCTIONS + LIBRARY_ACTIONS

        val DEFAULT_BOTTOM_HEIGHTS = List(BOTTOM_CELLS.size) { 0 }

        /** 单键高度上限：再高会挤掉字母键，总高另有面板上限兜底。 */
        const val MAX_BOTTOM_HEIGHT = 96

        /** 底排键帽在格子里内缩的边距（dp），与预览/运行时的画法一致。 */
        const val KEYCAP_INSET_DP = 3f

        /**
         * 「调高」命中带：画出来的键帽上沿**之上**多少 dp 仍算按住上沿。
         *
         * 以前命中带从布局格里边算，键帽又内缩了 3 dp，于是可见上沿上方只有 13 dp、
         * 下方只剩 9 dp；手指落在可见上沿下方 13 dp（实测 40 px）就掉出命中带。
         */
        const val BOTTOM_HANDLE_ABOVE_DP = 12f

        /** 「调高」命中带：可见键帽上沿**之下**多少 dp 仍算按住上沿（键身内侧）。 */
        const val BOTTOM_HANDLE_BELOW_DP = 16f

        /** 上一行键帽里文字的估算高度（dp），用来算可见增高上限。 */
        const val LABEL_INK_DP = 18f

        /** 可见上限再留的余量，保证文字下沿与本格顶边之间还有缝。 */
        const val RAISE_GUARD_DP = 2f

        /** 行高下限，防止极端配置把可见上限算成负数。 */
        const val MIN_ROW_HEIGHT = 44

        /**
         * 拖动底排单格高度时的下限（dp）。
         *
         * `0` 在存储里表示「跟随默认」（[bottomHeight]），只用来让撤销/恢复默认把某一格放回
         * 默认值；如果拖动也能落到 0，格子会从 1dp 直接跳回 52dp，手势看起来像失灵。拖动
         * 因此止步在 [MIN_BOTTOM_HEIGHT]，要恢复默认走「撤销」或「恢复九宫格默认设置」。
         */
        const val MIN_BOTTOM_HEIGHT = 32

        val SYMBOL_CHOICES = listOf("，", "。", "？", "！", "、", "：", "；", "…", "—", "（", "）", "～", "@", "#", "/", "·")

        /**
         * 槽位规范化：保留空位，丢弃不认识的动作与重复项。
         *
         * 老版本存的是「强制补全的七个动作」，读盘时按槽位数判断是否走迁移（见
         * [T9LayoutPrefs]），这里不做补全。
         */
        fun normalizeFunctions(values: List<String>): List<String> {
            val out = MutableList(SLOT_COUNT) { "" }
            val seen = mutableSetOf<String>()
            values.forEachIndexed { index, value ->
                if (index < SLOT_COUNT && value in ALL_ACTIONS && seen.add(value)) out[index] = value
            }
            return out
        }

        fun normalizeHeights(values: List<Int>): List<Int> =
            List(BOTTOM_CELLS.size) { values.getOrNull(it)?.coerceIn(0, MAX_BOTTOM_HEIGHT) ?: 0 }

        fun normalizeSymbols(values: List<String>): List<String> =
            values.filter { it.isNotBlank() && it.codePointCount(0, it.length) <= 4 && it.none(Character::isISOControl) }
                .distinct().take(8).ifEmpty { DEFAULT_SYMBOLS }

        fun label(action: String): String = when (action) {
            "backspace" -> "⌫"; "punctuation" -> "，。"; "zero" -> "0"; "symbols" -> "符"
            // 中英文键只写一个字：底排一格只有整行七分之一宽，「中/英」会顶出键帽。
            "emoji" -> "☺"; "language" -> "中"; "enter" -> "↵"; "retrans" -> "重输"
            "numbers" -> "123"; "kaomoji" -> "^^"; "" -> ""; else -> action
        }

        fun title(action: String): String = when (action) {
            "backspace" -> "删除"; "punctuation" -> "逗号与句号"; "zero" -> "数字 0"
            "symbols" -> "符号"; "emoji" -> "表情"; "language" -> "中英文"; "enter" -> "回车"
            "retrans" -> "重输"; "numbers" -> "数字页"; "kaomoji" -> "颜文字"; "" -> "空位"; else -> action
        }

        /** Preserve existing custom flick bindings when an action moves to another position. */
        fun bindingId(action: String): String = when (action) {
            "digit:1" -> "@/."; "digit:2" -> "abc"; "digit:3" -> "def"; "digit:4" -> "ghi"
            "digit:5" -> "jkl"; "digit:6" -> "mno"; "digit:7" -> "pqrs"; "digit:8" -> "tuv"; "digit:9" -> "wxyz"
            "language" -> "ime"; "zero" -> "0"; "punctuation" -> "，"
            else -> action.removePrefix("side:")
        }
    }
}

/** 九宫格的一行：键宽、侧栏宽与两段的起点，单位与调用方传入的一致。 */
data class T9Columns(
    val unit: Float,
    val side: Float,
    val sideStart: Float,
    val gridStart: Float,
    val railStart: Float,
)
