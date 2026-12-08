// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

class LocalDictionaryRowGroupingTest : FunSpec({
    fun entry(text: String, code: String) = LocalDictionaryParser.Entry(text, code)

    test("same word face collapses into one row and keeps every code") {
        val rows = LocalDictionaryTransfer.group(
            listOf(
                entry("李健", "lj"),
                entry("李健", "li jian"),
                entry("王五", "ww"),
            ),
        )
        rows.map { it.text } shouldContainExactly listOf("李健", "王五")
        rows.first().codes shouldContainExactly listOf("lj", "li jian")
        rows.first().codesLabel() shouldBe "lj · li jian"
        // 删除整行必须能拿到该词面的全部存储键。
        rows.first().keys() shouldContainExactly listOf("李健\tlj", "李健\tlijian")
    }

    test("single code row keeps the plain label") {
        val row = LocalDictionaryTransfer.group(listOf(entry("王五", "wu"))).single()
        row.codesLabel() shouldBe "wu"
        row.primary.code shouldBe "wu"
    }

    test("search matches the word face or any alias code") {
        val rows = LocalDictionaryTransfer.group(
            listOf(
                entry("李健", "lj"),
                entry("李健", "li jian"),
                entry("王五", "ww"),
            ),
        )
        LocalDictionaryTransfer.filterRows(rows, "李").map { it.text } shouldContainExactly listOf("李健")
        LocalDictionaryTransfer.filterRows(rows, "lijian").map { it.text } shouldContainExactly listOf("李健")
        LocalDictionaryTransfer.filterRows(rows, "li jian").map { it.text } shouldContainExactly listOf("李健")
        LocalDictionaryTransfer.filterRows(rows, "ww").map { it.text } shouldContainExactly listOf("王五")
        LocalDictionaryTransfer.filterRows(rows, "").size shouldBe 2
    }
})
