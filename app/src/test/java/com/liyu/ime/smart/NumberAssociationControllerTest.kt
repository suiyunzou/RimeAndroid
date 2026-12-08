// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * 宿主侧数字联想的纯逻辑验收。
 *
 * 号码一律用不可能成立的合成串（以 9 开头，或纯序号），避免测试数据像真实号码。
 */
class NumberAssociationControllerTest : FunSpec({
    var now = 1_000_000L

    fun controller(
        enabled: Boolean = true,
        minLength: Int = 6,
        sensitive: Boolean = false,
    ) = NumberAssociationController(
        settings = { NumberAssociationController.Settings(enabled, minLength, sensitive) },
        clock = { now },
    )

    fun entry(
        key: String,
        raw: String = key,
        useCount: Int = 1,
        lastUsed: Long = 0L,
    ) = NumberAssociationController.Entry(key, raw, useCount, lastUsed)

    /**
     * 模拟在空输入框里逐位上屏：每次上屏后光标前就是累计文本。
     */
    fun NumberAssociationController.type(run: String, prefix: String = ""): String? {
        var text = prefix
        var ended: String? = null
        for (ch in run) {
            text += ch
            ended = record(text, ch.toString()) ?: ended
        }
        return ended
    }

    fun NumberAssociationController.endRun(committed: String, beforeCaret: String): String? =
        record(beforeCaret, committed)

    test("前缀命中时给出完整号码，点按只补缺少的后缀") {
        val c = controller()
        c.updateEntries(listOf(entry("98765432101")))
        c.type("987654")
        val suggestions = c.suggestions()
        suggestions.size shouldBe 1
        suggestions.single().display shouldBe "98765432101"
        suggestions.single().commit shouldBe "32101"
        suggestions.single().key shouldBe "98765432101"
    }

    test("同一条记忆只出一次") {
        val c = controller()
        c.updateEntries(listOf(entry("98765432101"), entry("98765432101", raw = "987 6543 2101")))
        c.type("987654")
        c.suggestions().size shouldBe 1
    }

    test("最多三条，按使用次数与最近使用排序") {
        val c = controller()
        c.updateEntries(
            listOf(
                entry("98765400001", useCount = 1, lastUsed = 10),
                entry("98765400002", useCount = 9, lastUsed = 10),
                entry("98765400003", useCount = 5, lastUsed = 10),
                entry("98765400004", useCount = 3, lastUsed = 20),
            ),
        )
        c.type("987654")
        c.suggestions().map { it.key } shouldContainExactly listOf(
            "98765400002",
            "98765400003",
            "98765400004",
        )
    }

    test("短于最短长度不出联想") {
        val c = controller(minLength = 6)
        c.updateEntries(listOf(entry("98765432101")))
        c.type("98765")
        c.suggestions().shouldBeEmpty()
    }

    test("总开关关闭时既不出联想也不写库") {
        val c = controller(enabled = false)
        c.updateEntries(listOf(entry("98765432101")))
        c.type("98765432101")
        c.suggestions().shouldBeEmpty()
        c.endRun(" ", "98765432101 ") shouldBe null
    }

    test("敏感输入框既不出联想也不写库") {
        val c = controller(sensitive = true)
        c.updateEntries(listOf(entry("98765432101")))
        c.type("98765432101")
        c.suggestions().shouldBeEmpty()
        c.endRun(" ", "98765432101 ") shouldBe null
    }

    test("已经打完整个号码时不再补全") {
        val c = controller()
        c.updateEntries(listOf(entry("98765432101")))
        c.type("98765432101")
        c.suggestions().shouldBeEmpty()
    }

    test("手打 86 国家码时按归一化前缀匹配") {
        val c = controller()
        c.updateEntries(listOf(entry("12345678901")))
        // 13 位、以 86 开头、第 3 位是 1：记忆库按归一化规则去掉了 86。
        c.type("861234567")
        val suggestions = c.suggestions()
        suggestions.size shouldBe 1
        suggestions.single().commit shouldBe "8901"
    }

    test("T9 方案下数字是编码，不联想也不写库") {
        val c = controller()
        c.onSchema("t9_pinyin")
        c.updateEntries(listOf(entry("98765432101")))
        c.type("98765432101")
        c.suggestions().shouldBeEmpty()
        c.endRun(" ", "98765432101 ") shouldBe null
    }

    test("数字串结束时交回整段数字用于写库") {
        val c = controller()
        c.type("98765432101")
        c.endRun(" ", "98765432101 ") shouldBe "98765432101"
    }

    test("输入框原有的数字不算用户打的，不写库") {
        val c = controller()
        c.type("01", prefix = "98765432")
        // 光标前是「9876543201」，但只有末尾两位是本输入法打出来的。
        c.endRun(" ", "9876543201 ") shouldBe null
    }

    test("退格后的前缀以编辑器真实文本为准") {
        val c = controller()
        c.updateEntries(listOf(entry("98765432101")))
        c.type("9876543210")
        // 用户退格删掉一位：下一次上屏的光标前文本只有 9 位。
        c.record("987654321", "1")
        c.currentDigits() shouldBe "987654321"
        c.suggestions().size shouldBe 1
    }

    test("空闲超时后上一条数字串不再合并") {
        val c = controller()
        c.updateEntries(listOf(entry("98765432101")))
        c.type("987654")
        now += NumberAssociationController.RUN_IDLE_TIMEOUT_MS + 1
        c.record("9", "9")
        c.currentDigits() shouldBe "9"
        c.suggestions().shouldBeEmpty()
    }
})
