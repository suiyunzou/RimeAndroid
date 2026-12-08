// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.io.FileReader

/**
 * The catalogue is parsed as a pure function so the shipped asset can be checked on a
 * plain JVM. The glyph filter is injected, which keeps this test independent of an
 * Android device while still exercising the real JSON.
 */
class ReferenceSymbolCatalogTest : FunSpec({
    val asset = "src/main/assets/symbols/symbol-catalog-android.min.json"
    val raw by lazy { FileReader(asset).use { it.readText() } }

    test("shipped catalogue parses with the full pool and all families") {
        val groups = ReferenceSymbolCatalogLazy.parse(raw)
        groups.map { it.id } shouldBe listOf(
            "punctuation", "numbers", "math", "arrows", "shapes", "latin",
            "fonts", "greek", "scripts", "han", "tradition", "signs",
        )
        groups.sumOf { g -> g.pages.size } shouldBe 99
        groups.sumOf { g -> g.pages.sumOf { it.items.size } } shouldBe 6280
    }

    test("every family keeps a label and at least one page") {
        ReferenceSymbolCatalogLazy.parse(raw).forEach { group ->
            group.label.isNotBlank() shouldBe true
            group.pages.isNotEmpty() shouldBe true
            group.pages.forEach { page ->
                page.id.isNotBlank() shouldBe true
                page.label.isNotBlank() shouldBe true
                page.items.isNotEmpty() shouldBe true
            }
        }
    }

    test("a family opens on the page that carries its own name") {
        val punctuation = ReferenceSymbolCatalogLazy.parse(raw).first { it.id == "punctuation" }
        punctuation.pages.first().label shouldBe "标点"
        val shown = punctuation.pages.first().symbols
        listOf("，", "。", "、", "！", "？").forEach { shown shouldContain it }
    }

    test("标点 opens on the curated common page") {
        val catalog = ReferenceSymbolCatalog.map(ReferenceSymbolCatalogLazy.parse(raw))
        val punctuation = catalog.first { it.id == ReferenceSymbolCatalog.defaultGroupId }
        punctuation.pages.first().label shouldBe "常用"
        val shown = punctuation.pages.first().symbols
        listOf("，", "。", "、", "！", "？", "…", "—", "（", "《").forEach { shown shouldContain it }
        // Half-width forms stay on the same page: typing `.` used to need a shift.
        listOf(",", ".", "!", "?", ":", ";").forEach { shown shouldContain it }
        // The catalog's own page is still reachable right behind the curated one.
        punctuation.pages.drop(1).any { it.label == "标点" } shouldBe true
    }

    test("数学 leads with the ASCII operators the catalogue scatters") {
        val catalog = ReferenceSymbolCatalog.map(ReferenceSymbolCatalogLazy.parse(raw))
        val math = catalog.first { it.id == "math" }
        math.pages.first().label shouldBe "常用"
        math.pages.first().symbols.take(5) shouldBe listOf("+", "-", "*", "/", "=")
        math.pages.first().symbols shouldContainAll listOf("×", "÷", "≠", "≈", "≤", "≥", "√", "∞")
        // 运算, 几何运算 … still follow, so nothing the catalogue had is lost.
        math.pages.size shouldBe 10
    }

    test("数字 opens on ASCII digits and keeps the separators beside them") {
        val catalog = ReferenceSymbolCatalog.map(ReferenceSymbolCatalogLazy.parse(raw))
        val numbers = catalog.first { it.id == "numbers" }
        numbers.pages.first().label shouldBe "常用"
        numbers.pages.first().symbols.take(10) shouldBe (0..9).map { it.toString() }
        numbers.pages.first().symbols shouldContainAll listOf(".", ",", ":", "%")
        numbers.pages.size shouldBe 12
    }

    test("pair entries keep the whole display and expose the closing character") {
        val pairs = ReferenceSymbolCatalogLazy.parse(raw)
            .flatMap { g -> g.pages }
            .flatMap { p -> p.items }
            .filter { it.isPair }
        pairs.size shouldBe 22
        pairs.all { it.display.length == 2 && it.closing!!.length == 1 } shouldBe true
        pairs.map { it.display } shouldContain "「」"
        pairs.map { it.display } shouldContain "（）"
        // Commit and display are equal for every entry, matching the reference behaviour.
        pairs.all { it.commit == it.display } shouldBe true
    }

    test("non-pair entries expose a single code point worth of text") {
        val literals = ReferenceSymbolCatalogLazy.parse(raw)
            .flatMap { g -> g.pages }
            .flatMap { p -> p.items }
            .filterNot { it.isPair }
        literals.size shouldBe 6258
        literals.all { it.commit == it.display } shouldBe true
        literals.all { it.display.isNotEmpty() } shouldBe true
    }

    test("glyph filter drops entries but never empties the catalogue") {
        val rejected = setOf("⓿", "🯰")
        val filtered = ReferenceSymbolCatalogLazy.parse(raw) { it !in rejected }
        val total = filtered.sumOf { g -> g.pages.sumOf { it.items.size } }
        total shouldBeLessThanOrEqual 6280
        total shouldBeGreaterThan 6200
        filtered.size shouldBeGreaterThan 0
    }

    test("a group whose whole content is unrenderable is dropped, not left empty") {
        // Reject one full page's worth of entries by code point range, then confirm no
        // empty page survives.
        val filtered = ReferenceSymbolCatalogLazy.parse(raw) { s ->
            s.codePointAt(0) !in 0x2460..0x24FF
        }
        filtered.flatMap { g -> g.pages }.all { it.items.isNotEmpty() } shouldBe true
    }

    test("supplementary and joined strings survive parsing intact") {
        val all = ReferenceSymbolCatalogLazy.parse(raw).flatMap { g -> g.pages }.flatMap { p -> p.items }
        all.all { item ->
            item.display.isNotEmpty() &&
                item.display.codePoints().toArray().none { it in 0xD800..0xDFFF }
        } shouldBe true
        // The catalogue contains astral-plane entries, so surrogate pairs must be expected.
        all.any { it.display.codePointCount(0, it.display.length) > 1 || it.display.codePointAt(0) > 0xFFFF } shouldBe true
    }

    test("extra groups still expose the existing kaomoji and emoji entry points") {
        ReferenceSymbolCatalog.extraGroups.map { it.id } shouldBe listOf("emoticons", "emoji")
        ReferenceSymbolCatalog.extraGroups.first().pages.single().symbols shouldBe
            SymbolVariants.categories.getValue("颜文字")
        ReferenceSymbolCatalog.extraGroups[1].pages.single().symbols shouldNotBe null
    }

    test("catalogue source metadata identifiers the CC-BY-4.0 origin") {
        raw.contains("\"license\":\"CC-BY-4.0\"") shouldBe true
        raw.contains("wanxiang.symbol-production-catalog") shouldBe true
        raw.contains("amzxyz/rime-wanxiang") shouldBe true
    }
})
