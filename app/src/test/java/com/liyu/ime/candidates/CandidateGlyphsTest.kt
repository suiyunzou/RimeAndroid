// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import com.osfans.trime.core.CandidateProto
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CandidateGlyphsTest : FunSpec({
    fun source(t2s: String?, common: String?) = object : CandidateGlyphSource {
        override fun readTraditionalToSimplified(): String? = t2s
        override fun readCommon(): String? = common
    }

    fun failingSource() = object : CandidateGlyphSource {
        override fun readTraditionalToSimplified(): String? = error("资产读取失败")
        override fun readCommon(): String? = null
    }

    fun CandidateGlyphLoader.awaitLoaded(): CandidateGlyphs {
        ensureLoaded()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!isFinished && System.nanoTime() < deadline) Thread.sleep(5)
        check(isFinished) { "字形表加载线程没有在 5 秒内结束" }
        return current()
    }

    test("t2s 解析：注释/空行跳过，多字形与制表符外的空白都能读") {
        val table = CandidateGlyphs.parseTraditionalToSimplified(
            "# 注释\n" +
                "\n" +
                "窩\t窝\n" +
                "乾\t干 乾\n" +
                "發\t发\n",
        )
        table.keys shouldBe setOf('窩'.code, '乾'.code, '發'.code)
        table.getValue('窩'.code).toList() shouldContainExactly listOf('窝'.code)
        table.getValue('乾'.code).toList() shouldContainExactly listOf('干'.code, '乾'.code)
    }

    test("t2s 解析：首字段不是单个码点或没有字形时跳过，不丢其他行") {
        val table = CandidateGlyphs.parseTraditionalToSimplified(
            "窝窝\t窝\n\t窝\n窩\t\n窩\t窝\n",
        )
        table.keys shouldBe setOf('窩'.code)
    }

    test("常用字解析：多行、空白与注释都能容忍") {
        val table = CandidateGlyphs.parseCommon("# 注释\n我 握沃\n\n你他\n")
        table shouldBe setOf('我'.code, '握'.code, '沃'.code, '你'.code, '他'.code)
    }

    test("空文本解析成空表，两张表可用性独立判定") {
        CandidateGlyphs.parseTraditionalToSimplified("").isEmpty() shouldBe true
        CandidateGlyphs.parseCommon("").isEmpty() shouldBe true
        val onlyCommon = CandidateGlyphs(common = setOf('我'.code))
        onlyCommon.isCommonAvailable shouldBe true
        onlyCommon.isTraditionalAvailable shouldBe false
        onlyCommon.isEmpty shouldBe false
    }

    test("加载器：后台装表后回调一次，再次调用不再回调") {
        val loader = CandidateGlyphLoader(source("窩\t窝\n", "我握沃\n"))
        val latch = CountDownLatch(1)
        var callbacks = 0
        loader.ensureLoaded {
            callbacks++
            latch.countDown()
        }
        latch.await(5, TimeUnit.SECONDS) shouldBe true
        loader.current().isTraditionalAvailable shouldBe true
        loader.current().commonCount shouldBe 3
        callbacks shouldBe 1
        // 已装好之后再挂回调不会被调用：调用方此时读到的就是最终快照。
        loader.ensureLoaded { callbacks++ }
        callbacks shouldBe 1
    }

    test("加载器：读取抛异常时保持空表、不回调、不崩") {
        val loader = CandidateGlyphLoader(failingSource())
        var called = false
        loader.ensureLoaded { called = true }
        loader.awaitLoaded().isEmpty shouldBe true
        called shouldBe false
    }

    test("加载器：资产缺失（返回 null）时对应表不可用，另一张照常生效") {
        val loader = CandidateGlyphLoader(source(null, "我\n"))
        val glyphs = loader.awaitLoaded()
        glyphs.isCommonAvailable shouldBe true
        glyphs.isTraditionalAvailable shouldBe false
    }

    test("加载器：并发调用只启动一次加载") {
        val loader = CandidateGlyphLoader(source("窩\t窝\n", "我\n"))
        val latch = CountDownLatch(3)
        repeat(3) { loader.ensureLoaded { latch.countDown() } }
        latch.await(5, TimeUnit.SECONDS) shouldBe true
        loader.current().traditionalCount shouldBe 1
    }

    test("打包资产与设备观测一致：繁体表命中观测到的繁体字，不含常用简体字") {
        val asset = CandidateGlyphs.parseTraditionalToSimplified(
            assetText("t2s.txt"),
        )
        listOf('窩', '臥', '蝸', '渦', '萵', '撾', '齷', '請', '輕', '慶', '傾').forEach { glyph ->
            asset.containsKey(glyph.code) shouldBe true
        }
        listOf('我', '握', '沃', '清', '请', '轻', '后', '发', '干', '说', '里').forEach { glyph ->
            asset.containsKey(glyph.code) shouldBe false
        }
        // 自映射条目（简繁同形）必须被剔除，否则简体候选会被误杀。
        asset.containsKey('乾'.code) shouldBe false
        (asset.size in 3000..4200) shouldBe true
    }

    test("打包资产与设备观测一致：常用字含常用简体字与常用词用字，不含观测到的生僻字") {
        val common = CandidateGlyphs.parseCommon(assetText("common-chars.txt"))
        listOf('请', '轻', '谁', '认', '识', '谢', '清', '我', '握', '沃', '〇').forEach { glyph ->
            common.contains(glyph.code) shouldBe true
        }
        // 用二级字拼的常用词（深圳、尴尬、魅力）不算生僻，否则这些词会被后置。
        listOf('深', '圳', '尴', '尬', '魅', '崛', '莓', '蝠', '伽', '鳄').forEach { glyph ->
            common.contains(glyph.code) shouldBe true
        }
        listOf('罄', '磬', '箐', '檠', '黥', '綮', '苘', '圊', '鲭', '勍', '庼', '碃', '靘').forEach { glyph ->
            common.contains(glyph.code) shouldBe false
        }
        (common.size in 3800..4200) shouldBe true
    }

    test("设备实测的 wo 菜单：过滤拉丁与繁体、生僻后置，引擎下标一个不丢") {
        val glyphs = CandidateGlyphs(
            traditionalToSimplified = CandidateGlyphs.parseTraditionalToSimplified(assetText("t2s.txt")),
            common = CandidateGlyphs.parseCommon(assetText("common-chars.txt")),
        )
        val menu = listOf(
            "我", "握", "沃", "卧", "窝", "涡", "蜗", "挝", "渥", "斡", "莴", "龌", "倭", "幄", "肟",
            "踒", "硪", "偓", "涴", "呙", "窩", "臥", "蝸", "渦", "萵", "撾", "仴", "楃", "喔", "瓁",
            "臒", "齷", "woe", "won", "wow", "work", "word", "world", "women",
        )
        val items = menu.mapIndexed { index, text ->
            IndexedCandidate(index, CandidateProto(text, "", ""))
        }
        val rules = CandidatePolicy.rulesFor("wanxiang", "wo", asciiMode = false, traditional = false)
        val visible = CandidatePolicy.apply(items, rules, glyphs, highlightedIndex = 0)

        // 拉丁行与繁体行全部消失。
        visible.none { CandidatePolicy.isPureLatinCandidate(it.candidate.text) } shouldBe true
        visible.none { CandidatePolicy.containsTraditional(it.candidate.text, glyphs) } shouldBe true
        // 首行仍是引擎的第 0 号候选。
        visible.first().candidate.text shouldBe "我"
        visible.first().index shouldBe 0
        // 过滤只丢行，不改下标：结果下标集合 = 原下标集合 - 被丢的行。
        val survivors = items.filterNot {
            val text = it.candidate.text
            (CandidatePolicy.isPureLatinCandidate(text) ||
                CandidatePolicy.containsTraditional(text, glyphs)) && it.index != 0
        }
        visible.map { it.index }.sorted() shouldBe survivors.map { it.index }.sorted()
        visible.size shouldNotBe items.size
        // 稳定分区：结果 = 常用段 + 生僻段，两段各自严格递增（生僻段整体后移）。
        val rareStart = visible.indexOfFirst {
            CandidatePolicy.isRareCandidate(it.candidate.text, glyphs)
        }
        if (rareStart > 0) {
            visible.subList(0, rareStart).map { it.index }.zipWithNext()
                .forEach { (left, right) -> (left < right) shouldBe true }
            visible.subList(rareStart, visible.size).map { it.index }.zipWithNext()
                .forEach { (left, right) -> (left < right) shouldBe true }
        }
    }
})

/**
 * 读仓库内的打包资产。单测的工作目录是模块目录（`app/`），所以向上找仓库根
 * （`settings.gradle.kts` 所在目录）再拼相对路径。
 */
private fun assetText(name: String): String {
    var directory: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
    while (directory != null) {
        if (File(directory, "settings.gradle.kts").isFile) {
            val asset = File(directory, "app/src/main/assets/candidate-policy/$name")
            check(asset.isFile) { "缺少打包资产：${asset.path}" }
            return asset.readText()
        }
        directory = directory.parentFile
    }
    error("找不到仓库根目录（settings.gradle.kts）")
}
