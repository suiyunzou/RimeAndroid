// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * The panel grid is pure arithmetic, so its reading order is checked on the JVM: a horizontal
 * grid fills columns, and every screenful handed to it must still read left to right.
 */
class SymbolPageGridTest : FunSpec({
    /** One screenful in reading order: left to right within a row, rows top to bottom. */
    fun readOrder(screen: List<String?>): List<String> =
        screen.indices.sortedWith(compareBy({ it % SymbolPageGrid.ROWS }, { it / SymbolPageGrid.ROWS }))
            .mapNotNull { screen[it] }

    test("columns fit the panel and never drop below one") {
        SymbolPageGrid.columns(800, 100) shouldBe 8
        SymbolPageGrid.columns(800, 801) shouldBe 1
        SymbolPageGrid.columns(0, 100) shouldBe 1
        SymbolPageGrid.columns(800, 0) shouldBe 1
    }

    test("a page reads left to right across the four visible rows") {
        val symbols = (0 until 12).map { "s$it" }
        val block = SymbolPageGrid.block(symbols, columns = 8)
        block.size shouldBe 32
        block[0] shouldBe "s0"
        block[4] shouldBe "s1"
        block[8] shouldBe "s2"
        // The ninth symbol starts the second row, not a new screenful.
        block[1] shouldBe "s8"
        readOrder(block) shouldContainExactly symbols
    }

    test("a page taller than one screen continues in the next screenful") {
        val symbols = (0 until 36).map { "s$it" }
        val screens = SymbolPageGrid.screens(symbols, columns = 8)
        screens.size shouldBe 2
        screens[0].size shouldBe 32
        screens[1].filterNotNull() shouldContainExactly symbols.drop(32)
        screens.flatMap { readOrder(it) } shouldContainExactly symbols
        SymbolPageGrid.block(symbols, columns = 8).size shouldBe 48
    }

    test("a short page occupies only the columns it needs") {
        val block = SymbolPageGrid.block(listOf("，", "。", "？"), columns = 8)
        block.size shouldBe 12
        readOrder(block) shouldContainExactly listOf("，", "。", "？")
    }

    test("a one-column panel keeps its order top to bottom") {
        val symbols = (0 until 6).map { "s$it" }
        val screens = SymbolPageGrid.screens(symbols, columns = 1)
        screens.size shouldBe 2
        screens[0].filterNotNull() shouldContainExactly listOf("s0", "s1", "s2", "s3")
        screens.flatMap { readOrder(it) } shouldContainExactly symbols
    }

    test("every block is a whole number of columns so the next page starts on an edge") {
        for (size in 0..40) for (columns in 1..10) {
            SymbolPageGrid.block((0 until size).map { "s$it" }, columns).size % SymbolPageGrid.ROWS shouldBe 0
        }
        SymbolPageGrid.block(emptyList(), columns = 8).size shouldBe 0
    }
})
