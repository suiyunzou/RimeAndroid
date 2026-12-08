// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.osfans.trime.core.CandidateProto
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * 「中英文混输」关闭时的候选可见性。
 *
 * 判定必须是纯函数：只读候选文本与引擎下标，不碰偏好、不碰引擎，这样横条、展开窗
 * 和分页源才能共用同一份结论。
 */
class CandidateVisibilityTest : FunSpec({
    fun c(text: String) = CandidateProto(text, "", "")

    test("混输开启时纯英文候选照常保留") {
        CandidateVisibility.keep(c("work"), mixedEnabled = true) shouldBe true
        CandidateVisibility.keep(c("我"), mixedEnabled = true) shouldBe true
    }

    test("混输关闭时丢掉纯 ASCII 且含字母的候选") {
        listOf("work", "won", "Wi-Fi", "AK47").forEach { text ->
            CandidateVisibility.keep(c(text), mixedEnabled = false) shouldBe false
        }
    }

    test("混输关闭时汉字、标点、数字与表情都保留") {
        listOf("我", "你好", "，", "2026", "😀", "中文abc").forEach { text ->
            CandidateVisibility.keep(c(text), mixedEnabled = false) shouldBe true
        }
    }

    test("混输开启时过滤器为 null，收集路径与改造前完全一致") {
        CandidateVisibility.filter(mixedEnabled = true) shouldBe null
        (CandidateVisibility.filter(mixedEnabled = false) != null) shouldBe true
    }

    test("过滤器只影响显示列表：引擎下标不前移") {
        val seen = HashSet<String>()
        val kept = CandidateDeduplicator.collect(
            arrayOf(c("work"), c("我"), c("won"), c("握")),
            start = 32,
            seen = seen,
            keep = CandidateVisibility.filter(mixedEnabled = false),
        )
        kept.map { it.candidate.text } shouldContainExactly listOf("我", "握")
        kept.map { it.index } shouldContainExactly listOf(33, 35)
        // 被丢掉的行不占用跨页去重名额。
        seen shouldBe setOf("我", "握")
    }

    test("关闭混输时高亮英文行仍保留") {
        // 空格提交的就是高亮行：藏起来会「看不见却被上屏」，所以必须豁免。
        val kept = CandidateDeduplicator.collect(
            arrayOf(c("work"), c("我"), c("won")),
            start = 0,
            keep = CandidateVisibility.filter(mixedEnabled = false, highlighted = 2),
        )
        kept.map { it.candidate.text } shouldContainExactly listOf("我", "won")
        kept.map { it.index } shouldContainExactly listOf(1, 2)
    }

    test("关闭混输时非高亮英文行被丢弃") {
        val keep = requireNotNull(CandidateVisibility.filter(mixedEnabled = false, highlighted = 2))
        keep(c("work"), 0) shouldBe false
        keep(c("won"), 1) shouldBe false
        // 只有高亮那一行按引擎下标放行，文本判定对它不生效。
        keep(c("won"), 2) shouldBe true
        // 汉字行无论下标都保留。
        keep(c("我"), 0) shouldBe true
    }
})
