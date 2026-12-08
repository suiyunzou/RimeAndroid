// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.io.File

/**
 * Reachability contract of the symbol panel: what the home row must expose, and what the
 * glyph filter is allowed to remove.
 *
 * The user report was "标点 / 数学 / 数字 cannot be found, the panel has no entry for them".
 * These tests pin the two halves of that answer on a plain JVM:
 *  - the shipped asset really carries all three families, with 运算 / 微积分 and the common
 *    math operators inside 数学;
 *  - the panel's home row leads with 标点 / 数字 / 数学 no matter how thin the catalogue is;
 *  - the glyph filter may hide single entries but never a whole group or family.
 */
class SymbolPanelReachabilityTest : FunSpec({
    val asset = File("src/main/assets/symbols/symbol-catalog-android.min.json")
    val raw by lazy { asset.readText(Charsets.UTF_8) }

    fun mathFamilyOf(items: List<ReferenceSymbolCatalogLazy.Group>) =
        items.firstOrNull { it.id == "math" }

    fun symbolsOf(group: ReferenceSymbolCatalogLazy.Group): List<String> =
        group.pages.flatMap { it.symbols }

    fun codePointsOf(value: String): List<Int> = value.codePoints().toArray().toList()

    test("the shipped asset carries 标点 / 数字 / 数学") {
        val groups = ReferenceSymbolCatalogLazy.parse(raw) { true }
        val labels = groups.map { it.label }

        labels shouldContain "标点"
        labels shouldContain "数字"
        labels shouldContain "数学"

        groups.first { it.label == "标点" }.let {
            it.pages.size shouldBe 5
            it.pages.sumOf { page -> page.items.size } shouldBe 304
        }
        groups.first { it.label == "数字" }.let {
            it.pages.size shouldBe 11
            it.pages.sumOf { page -> page.items.size } shouldBe 716
        }
        groups.first { it.label == "数学" }.let {
            it.pages.size shouldBe 9
            it.pages.sumOf { page -> page.items.size } shouldBe 623
        }
    }

    test("数学 resolves into 运算 and 微积分 and keeps the common operators") {
        val math = mathFamilyOf(ReferenceSymbolCatalogLazy.parse(raw) { true })!!
        math.pages.map { it.id } shouldBe listOf(
            "math-arithmetic", "math-geometry", "math-relations", "math-sets", "math-calculus",
            "math-logic", "math-operators", "math-units", "math-currency",
        )
        // The panel's second level is the group label, so these two are the entry points the
        // report could not reach. "数学字母" is not a group of this catalogue: the mathematical
        // alphanumerics live inside math-calculus / math-operators.
        math.pages.map { it.label } shouldContainAll listOf("运算", "微积分")

        val symbols = symbolsOf(math).toSet()
        val expected = listOf("+", "−", "×", "÷", "=", "≠", "≈", "≤", "≥", "∑", "∞", "√", "±")
        symbols shouldContainAll expected
        // π is a Greek letter in this catalogue, and ASCII "-" belongs to 标点; both are still
        // reachable, just not from the 数学 family.
        val acrossCatalogue = ReferenceSymbolCatalogLazy.parse(raw) { true }
            .flatMap { group -> group.pages }
            .flatMap { page -> page.symbols }
            .toSet()
        acrossCatalogue shouldContainAll expected + listOf("π", "-")
        expected.size shouldBeGreaterThanOrEqual 10
    }

    test("defaultGroupId resolves and the home row leads with the three core families") {
        val catalog = ReferenceSymbolCatalog.map(ReferenceSymbolCatalogLazy.parse(raw) { true })

        ReferenceSymbolCatalog.defaultGroupId shouldBe "punctuation"
        catalog.map { it.id } shouldContain ReferenceSymbolCatalog.defaultGroupId

        val home = ReferenceSymbolCatalog.homeGroups(catalog)
        home.take(3).map { it.id } shouldBe listOf("punctuation", "numbers", "math")
        home.take(3).map { it.label } shouldBe listOf("标点", "数字", "数学")
        // The asset already starts with them, so pinning must not reorder anything else.
        home.map { it.id } shouldBe catalog.map { it.id }

        // Real object lookup, resolved without an Android context: this is the fallback the
        // window constructor now uses instead of `groups.first()` throwing.
        ReferenceSymbolCatalog.group(ReferenceSymbolCatalog.defaultGroupId) shouldNotBe null
        ReferenceSymbolCatalog.group("数学") shouldNotBe null
        ReferenceSymbolCatalog.defaultGroup().id shouldBe "punctuation"
    }

    test("a catalogue missing 数学 still renders it on the home row") {
        val catalog = ReferenceSymbolCatalog.map(ReferenceSymbolCatalogLazy.parse(raw) { true })
        val thin = catalog.filterNot { it.id == "math" }
        thin.map { it.id } shouldNotContain "math"

        val home = ReferenceSymbolCatalog.homeGroups(thin)
        home.take(3).map { it.id } shouldBe listOf("punctuation", "numbers", "math")
        val math = home[2]
        math.pages.flatMap { it.symbols } shouldContainAll listOf("+", "−", "×", "÷", "=", "∑", "∞", "√", "±")
    }

    test("glyph filter that drops every 数学 symbol still leaves the family intact") {
        val unfiltered = ReferenceSymbolCatalogLazy.parse(raw) { true }
        val mathSymbols = symbolsOf(mathFamilyOf(unfiltered)!!)
            .flatMap { codePointsOf(it) }
            .toSet()

        // Simulate a device font with no glyph for any of the 数学 code points.
        val filtered = ReferenceSymbolCatalogLazy.parse(raw) { value ->
            codePointsOf(value).none { it in mathSymbols }
        }
        val math = mathFamilyOf(filtered)
        math shouldNotBe null
        math!!.pages.size shouldBe 9
        math.pages.sumOf { page -> page.items.size } shouldBe 623
        math.pages.flatMap { it.symbols } shouldContainAll listOf("∑", "∞", "√", "≠", "≈", "≤", "≥")

        // The relaxed filter is reported, so a device log can explain the panel's content.
        val report = ReferenceSymbolCatalogLazy.filterReport()
        report shouldNotBe null
        report!!.droppedByGlyph shouldBeGreaterThan 0
        report.restoredFamilies shouldBeGreaterThanOrEqual 1
        report.restoredGroups shouldBeGreaterThanOrEqual 9

        // Every other family must still have a non-empty group as well.
        filtered.flatMap { it.pages }.forEach { it.items.isNotEmpty() shouldBe true }
    }

    test("a single emptied group is restored instead of being dropped") {
        val unfiltered = ReferenceSymbolCatalogLazy.parse(raw) { true }
        val calculus = mathFamilyOf(unfiltered)!!.pages.first { it.id == "math-calculus" }
        val calculusCodePoints = calculus.symbols.flatMap { codePointsOf(it) }.toSet()

        val filtered = ReferenceSymbolCatalogLazy.parse(raw) { value ->
            codePointsOf(value).none { it in calculusCodePoints }
        }
        val restored = mathFamilyOf(filtered)!!.pages.firstOrNull { it.id == "math-calculus" }
        restored shouldNotBe null
        restored!!.items.size shouldBe calculus.items.size
        restored.symbols shouldContain "∞"
        ReferenceSymbolCatalogLazy.filterReport()!!.restoredGroups shouldBeGreaterThanOrEqual 1
    }

    test("a filter that rejects everything cannot empty the catalogue") {
        val groups = ReferenceSymbolCatalogLazy.parse(raw) { false }
        groups.size shouldBe 12
        groups.sumOf { it.pages.size } shouldBe 99
        groups.sumOf { group -> group.pages.sumOf { page -> page.items.size } } shouldBe 6280
        groups.forEach { group ->
            group.label.isNotBlank() shouldBe true
            group.pages.forEach { it.items.isNotEmpty() shouldBe true }
        }
        val report = ReferenceSymbolCatalogLazy.filterReport()!!
        report.droppedByGlyph shouldBe 6280
        report.restoredGroups shouldBe 99
        report.restoredFamilies shouldBe 12
    }
})
