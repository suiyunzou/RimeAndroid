// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 布局撤销栈：只保留最近 [limit] 步，先压入的是更早的状态。
 *
 * 「恢复默认」与拖动单键高度（一次手势压一次）都走同一条栈，所以撤销覆盖所有布局变更。
 * 纯数据结构，可以直接单测。
 */
class T9LayoutHistory(private val limit: Int = DEFAULT_LIMIT) {
    init {
        require(limit > 0) { "撤销步数必须为正数" }
    }

    private val stack = ArrayDeque<T9LayoutConfig>()

    val size: Int get() = stack.size
    val canUndo: Boolean get() = stack.isNotEmpty()

    fun push(config: T9LayoutConfig) {
        stack.addLast(config)
        while (stack.size > limit) stack.removeFirst()
    }

    fun pop(): T9LayoutConfig? = stack.removeLastOrNull()

    fun clear() = stack.clear()

    companion object {
        /** 官方只要求能撤销；这里保留最近 10 步。 */
        const val DEFAULT_LIMIT = 10
    }
}
