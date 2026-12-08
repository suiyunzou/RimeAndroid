// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class T9LayoutConfigTest : FunSpec({
    test("seven-function swaps keep every action exactly once and can be restored") {
        val initial = T9LayoutConfig()
        for (first in 0..6) for (second in 0..6) {
            val changed = initial.swap(first, second)
            changed.functions.toSet() shouldBe T9LayoutConfig.FUNCTIONS.toSet()
            changed.functions[second] shouldBe initial.functions[first]
            changed.swap(first, second) shouldBe initial
        }
    }
    test("槽位规范化不补全：空位保留，未知动作与重复项丢弃") {
        T9LayoutConfig.normalizeFunctions(listOf("enter", "enter", "unknown")) shouldBe
            listOf("enter", "", "", "", "", "", "")
        T9LayoutConfig.normalizeFunctions(emptyList()) shouldBe List(T9LayoutConfig.SLOT_COUNT) { "" }
        T9LayoutConfig.normalizeFunctions(listOf("", "backspace")) shouldBe
            listOf("", "backspace", "", "", "", "", "")
        // 十个可用功能最多只能占七个槽位，顺序保持。
        T9LayoutConfig.normalizeFunctions(T9LayoutConfig.ALL_ACTIONS) shouldBe T9LayoutConfig.FUNCTIONS
        T9LayoutConfig.normalizeFunctions(T9LayoutConfig.ALL_ACTIONS).size shouldBe T9LayoutConfig.SLOT_COUNT
    }
    test("键库：拖出添加、拖回移除、槽位间交换") {
        val initial = T9LayoutConfig()
        initial.library shouldBe T9LayoutConfig.LIBRARY_ACTIONS
        val added = initial.place(2, "retrans")
        added.functions[2] shouldBe "retrans"
        // 「数字 0」被挤掉，回到键库；同一动作不会占两个键位。
        added.functions.count { it == "retrans" } shouldBe 1
        ("zero" in added.library) shouldBe true
        ("retrans" in added.library) shouldBe false
        // 再把已经在别处的动作放到另一个槽位：原槽位空出来。
        val moved = added.place(5, "retrans")
        moved.functions[5] shouldBe "retrans"
        moved.functions[2] shouldBe ""
        // 移除＝收起；空位再收一次不做改动。
        moved.clear(5).functions[5] shouldBe ""
        moved.clear(5).clear(5) shouldBe moved.clear(5)
        // 从键库拖到一个已有内容的槽位：被替换下来的动作回到键库，不做键位间交换。
        val replaced = initial.place(0, "enter")
        replaced.functions[0] shouldBe "enter"
        replaced.functions[6] shouldBe ""
        ("backspace" in replaced.library) shouldBe true
        // 不认识的动作不动配置。
        initial.place(0, "nope") shouldBe initial
        initial.clear(0).functions[0] shouldBe ""
        initial.slotOf("enter") shouldBe 6
        initial.slotOf("retrans") shouldBe null
    }
    test("单键高度：底排每格独立，0 表示跟随默认，超范围收敛") {
        val initial = T9LayoutConfig()
        initial.actionHeight shouldBe T9LayoutConfig.ACTION_HEIGHT
        initial.bottomHeight(0) shouldBe T9LayoutConfig.ACTION_HEIGHT
        // 抬高被「上一行文字下沿」封顶：默认行高 64 dp 时可见上限是 73 dp。
        val ceiling = initial.maxVisibleBottomHeight
        ceiling shouldBe 73
        val raised = initial.withBottomHeight(4, 88)
        raised.bottomHeights[4] shouldBe ceiling
        raised.actionHeight shouldBe ceiling
        raised.bottomHeight(4) shouldBe ceiling
        // 直接写进超大值（老配置/手改）也只能画到上限，不会盖住上一行的字。
        T9LayoutConfig(bottomHeights = listOf(0, 0, 0, 0, 96)).bottomHeight(4) shouldBe ceiling
        // 其它格不受影响。
        raised.bottomHeight(1) shouldBe T9LayoutConfig.ACTION_HEIGHT
        // 恢复跟随默认。
        raised.withBottomHeight(4, 0).actionHeight shouldBe T9LayoutConfig.ACTION_HEIGHT
        // 越界收敛到上限，越界的格号不动配置。
        initial.withBottomHeight(0, 999).bottomHeights[0] shouldBe ceiling
        initial.withBottomHeight(9, 80) shouldBe initial
        T9LayoutConfig(bottomHeights = listOf(40)).normalized().bottomHeights shouldBe
            listOf(40, 0, 0, 0, 0)
        // 拖动手势的下限：0 只由撤销/恢复默认写入，拖动止步在 MIN_BOTTOM_HEIGHT。
        T9LayoutConfig.MIN_BOTTOM_HEIGHT shouldBe 32
        (T9LayoutConfig.MIN_BOTTOM_HEIGHT < T9LayoutConfig.ACTION_HEIGHT) shouldBe true
        (T9LayoutConfig.MAX_BOTTOM_HEIGHT > T9LayoutConfig.ACTION_HEIGHT) shouldBe true
    }
    test("可见上限让格顶边停在上一行文字下沿，而不是盖住文字") {
        val config = T9LayoutConfig(rowHeight = 64)
        val rowAboveBottom = 1000f
        // 上一行的字在行内垂直居中：字高 LABEL_INK，字下沿离行底 (行高−字高)/2。
        val textBottom = rowAboveBottom - (64f - T9LayoutConfig.LABEL_INK_DP) / 2f
        val raisedTop = rowAboveBottom - (config.maxVisibleBottomHeight - T9LayoutConfig.ACTION_HEIGHT)
        (raisedTop >= textBottom + T9LayoutConfig.RAISE_GUARD_DP - 1f) shouldBe true
        // 上限随行高增长，且永远高于默认底排（否则「调高」等于没有）。
        val taller = T9LayoutConfig(rowHeight = 80)
        (taller.maxVisibleBottomHeight > config.maxVisibleBottomHeight) shouldBe true
        (config.maxVisibleBottomHeight > T9LayoutConfig.ACTION_HEIGHT) shouldBe true
    }
    test("调高命中带以可见键帽上沿为基准，覆盖上沿下方 13 dp 的落点") {
        val config = T9LayoutConfig()
        val density = 2.75f
        val cellTop = 1000f
        val visibleTop = cellTop + density * T9LayoutConfig.KEYCAP_INSET_DP
        val bandTop = config.bottomHandleTop(cellTop, density)
        val bandBottom = config.bottomHandleBottom(cellTop, density)
        // 实测失败点：可见上沿下方 13 dp（1080×2400 上约 40 px）必须命中。
        val finger = visibleTop + density * 13f
        (finger in bandTop..bandBottom) shouldBe true
        // 上沿上方 12 dp 之内也命中，再往上就不抢上一行的手势。
        (visibleTop - density * 11f in bandTop..bandBottom) shouldBe true
        (visibleTop - density * 13f in bandTop..bandBottom) shouldBe false
        // 键身深处仍归点选/长按拖放。
        (visibleTop + density * 20f in bandTop..bandBottom) shouldBe false
        // 命中带至少覆盖 12–16 dp 的键内范围。
        (kotlin.math.abs((bandBottom - visibleTop) / density - T9LayoutConfig.BOTTOM_HANDLE_BELOW_DP) < 1e-3f) shouldBe true
        (kotlin.math.abs((visibleTop - bandTop) / density - T9LayoutConfig.BOTTOM_HANDLE_ABOVE_DP) < 1e-3f) shouldBe true
    }
    test("moved keys retain the ids used by the existing flick editor") {
        T9LayoutConfig.bindingId("digit:2") shouldBe "abc"
        T9LayoutConfig.bindingId("language") shouldBe "ime"
        T9LayoutConfig.bindingId("side:？") shouldBe "？"
        T9LayoutConfig.bindingId(T9LayoutConfig().swap(0, 6).functions[6]) shouldBe "backspace"
    }
    test("square follows width while manual height stays independent") {
        val square = T9LayoutConfig(square = true, sideWidth = "equal")
        square.keyHeight(356f) shouldBe 70f
        square.keyHeight(406f) shouldBe 80f
        square.copy(square = false, rowHeight = 64).keyHeight(406f) shouldBe 64f
    }
    test("sidebar retains one to eight nonempty distinct symbols") {
        T9LayoutConfig.normalizeSymbols(listOf("", " ")) shouldBe T9LayoutConfig.DEFAULT_SYMBOLS
        T9LayoutConfig.normalizeSymbols(listOf("，", "，", "。", "\n")) shouldBe listOf("，", "。")
        T9LayoutConfig.normalizeSymbols(listOf("a\u001fb", "\u0000", "\t", "🙂")) shouldBe listOf("🙂")
        T9LayoutConfig.normalizeSymbols(T9LayoutConfig.SYMBOL_CHOICES).size shouldBe 8
    }
})
