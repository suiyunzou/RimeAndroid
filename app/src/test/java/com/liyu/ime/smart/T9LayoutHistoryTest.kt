// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** 撤销栈：后进先出、步数封顶、空栈不出错。 */
class T9LayoutHistoryTest : FunSpec({
    fun config(enterLabel: String) = T9LayoutConfig(symbols = listOf(enterLabel))

    test("撤销按后进先出回放") {
        val history = T9LayoutHistory()
        val first = config("一")
        val second = config("二")
        history.push(first)
        history.push(second)
        history.canUndo shouldBe true
        history.size shouldBe 2
        history.pop() shouldBe second
        history.pop() shouldBe first
        history.canUndo shouldBe false
        history.pop() shouldBe null
    }

    test("最多保留十步，更早的被丢掉") {
        val history = T9LayoutHistory()
        (1..15).forEach { history.push(config(it.toString())) }
        history.size shouldBe T9LayoutHistory.DEFAULT_LIMIT
        // 最新的先进先出：弹出的第一个是第 15 次压入的。
        history.pop() shouldBe config("15")
        repeat(9) { history.pop() }
        history.canUndo shouldBe false
    }

    test("清空后回到没有可撤销的状态") {
        val history = T9LayoutHistory(limit = 3)
        history.push(config("一"))
        history.clear()
        history.canUndo shouldBe false
        history.pop() shouldBe null
    }
})
