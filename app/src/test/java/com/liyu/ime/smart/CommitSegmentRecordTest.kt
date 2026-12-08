// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 连续上屏台账的边界：只有「同一编辑器 + 紧邻上屏 + 光标没动 + 回读对得上 + 非敏感」同时成立，
 * 清空才动；上拨恢复只还回真正删掉的那一段。
 */
class CommitSegmentRecordTest : FunSpec({

    beforeTest {
        CommitSegmentRecord.gapMillis = CommitSegmentRecord.DEFAULT_GAP_MS
        CommitSegmentRecord.clear()
        OfflinePrivacyPolicy.updateEditor(0, 0)
    }

    test("相邻上屏合成一段连续文本，清空后可以原样恢复") {
        val editor = FakeEditor()
        CommitSegmentRecord.record("你好", 1_000)
        CommitSegmentRecord.record("世界", 2_000)
        editor.content.append("你好世界").also { editor.caret = editor.content.length }
        CommitSegmentRecord.snapshot() shouldBe listOf("你好", "世界")

        CommitSegmentRecord.clearCommitted(editor, 2_100) shouldBe true
        editor.content.toString() shouldBe ""
        CommitSegmentRecord.snapshot() shouldBe emptyList()

        CommitSegmentRecord.restoreCommitted(editor, 2_200) shouldBe true
        editor.content.toString() shouldBe "你好世界"
        // 恢复回来的文本仍然属于这一次连续上屏，可以再次被清空。
        CommitSegmentRecord.snapshot() shouldBe listOf("你好世界")
    }

    test("超过间隔窗口的两段不算同一轮：记账断开，清空不动") {
        CommitSegmentRecord.record("早", 1_000)
        CommitSegmentRecord.record("晚", 10_000)
        CommitSegmentRecord.snapshot() shouldBe listOf("晚")

        val editor = FakeEditor("晚")
        // 最后一段上屏后 6 秒才拨动：超过默认 5 秒窗口。
        CommitSegmentRecord.clearCommitted(editor, 16_100) shouldBe false
        editor.content.toString() shouldBe "晚"
        editor.deletes shouldBe 0
        // 超时同时作废台账，避免下一拍又拿旧账去删。
        CommitSegmentRecord.snapshot() shouldBe emptyList()
    }

    test("光标移动或选区非空时不认账") {
        CommitSegmentRecord.record("苹果", 1_000)

        val movedCaret = FakeEditor("香蕉苹果")
        movedCaret.caret = 1
        CommitSegmentRecord.clearCommitted(movedCaret, 1_100) shouldBe false
        movedCaret.content.toString() shouldBe "香蕉苹果"

        CommitSegmentRecord.record("苹果", 1_200)
        val selected = FakeEditor("苹果")
        selected.range = CommitSegmentRecord.Selection(0, 2)
        CommitSegmentRecord.clearCommitted(selected, 1_300) shouldBe false
        selected.content.toString() shouldBe "苹果"
        selected.deletes shouldBe 0
    }

    test("宿主改写过文本（自动更正、粘贴、别的输入法）时不认账") {
        CommitSegmentRecord.record("苹果", 1_000)
        val rewritten = FakeEditor("苹果派")
        CommitSegmentRecord.clearCommitted(rewritten, 1_100) shouldBe false
        rewritten.content.toString() shouldBe "苹果派"
        CommitSegmentRecord.snapshot() shouldBe emptyList()
    }

    test("敏感输入既不记账也不清空") {
        OfflinePrivacyPolicy.updateEditor(0x00000081, 0) // TYPE_CLASS_TEXT | VARIATION_PASSWORD
        OfflinePrivacyPolicy.sensitiveEditor shouldBe true
        val editor = FakeEditor("hunter2")
        CommitSegmentRecord.record("hunter2", 1_000)
        CommitSegmentRecord.snapshot() shouldBe emptyList()

        CommitSegmentRecord.clearCommitted(editor, 1_100) shouldBe false
        editor.content.toString() shouldBe "hunter2"
        editor.deletes shouldBe 0
    }

    test("整段删除被宿主拒绝时退回逐字退格，恢复只还回真正删掉的后缀") {
        CommitSegmentRecord.record("一二三", 1_000)
        val editor = FakeEditor("一二三").apply {
            deleteWorks = false
            // 模拟只肯退两格就断开的宿主。
            backspaceLimit = 2
        }
        CommitSegmentRecord.clearCommitted(editor, 1_100) shouldBe true
        editor.content.toString() shouldBe "一"

        CommitSegmentRecord.restoreCommitted(editor, 1_200) shouldBe true
        editor.content.toString() shouldBe "一二三"
    }
    test("清空后又上屏或拖过窗口时，上拨不再落回原处") {
        CommitSegmentRecord.record("旧句", 1_000)
        val editor = FakeEditor("旧句")
        CommitSegmentRecord.clearCommitted(editor, 1_100) shouldBe true
        editor.content.toString() shouldBe ""

        // 中间又上屏了一段：光标已经不在清空时的位置，旧文本不能插回去。
        CommitSegmentRecord.record("新句", 1_200)
        CommitSegmentRecord.restoreCommitted(editor, 1_300) shouldBe false
        editor.content.toString() shouldBe ""

        // 重新来一次，但拖到间隔窗口之外才恢复。
        CommitSegmentRecord.clear()
        CommitSegmentRecord.record("再一句", 2_000)
        editor.content.append("再一句")
        editor.caret = editor.content.length
        CommitSegmentRecord.clearCommitted(editor, 2_100) shouldBe true
        CommitSegmentRecord.restoreCommitted(editor, 8_000) shouldBe false
        editor.content.toString() shouldBe ""
    }
})

private class FakeEditor(initial: String = "") : CommitSegmentRecord.Editor {
    val content = StringBuilder(initial)
    var caret = initial.length
    var range: CommitSegmentRecord.Selection? = null
    var deleteWorks = true
    var backspaceLimit = -1
    var commitWorks = true
    var deletes = 0
    var commits = 0

    override fun selection(): CommitSegmentRecord.Selection? =
        range ?: CommitSegmentRecord.Selection(caret, caret)

    override fun before(length: Int): CharSequence? =
        content.substring((caret - length).coerceAtLeast(0), caret)

    override fun deleteBefore(count: Int): Boolean {
        if (!deleteWorks) return false
        val from = (caret - count).coerceAtLeast(0)
        content.delete(from, caret)
        caret = from
        deletes++
        return true
    }

    override fun backspace(): Boolean {
        if (backspaceLimit == 0) return false
        if (caret == 0) return false
        if (backspaceLimit > 0) backspaceLimit--
        content.deleteCharAt(caret - 1)
        caret--
        deletes++
        return true
    }

    override fun commit(text: String): Boolean {
        if (!commitWorks) return false
        content.insert(caret, text)
        caret += text.length
        commits++
        return true
    }
}
