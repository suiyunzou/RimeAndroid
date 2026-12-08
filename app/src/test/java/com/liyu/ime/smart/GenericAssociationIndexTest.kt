// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.io.File

/**
 * 预编译联想索引（`gram-pairs.bin`）与 TSV 的等价性 + 装载耗时对比。
 *
 * 设备端 4.75 s 的装载来自「逐字节扫 3 MB + 切 19 万行」；JVM 有 JIT 只要 6.9 ms，
 * 所以这里量不出设备绝对值，但能证明两件事：解析路径不再扫表（耗时与 TSV 解析同阶），
 * 以及索引查出来的行与 TSV 完全一致。
 */
class GenericAssociationIndexTest : FunSpec({
    val tsvFile = File("src/main/assets/association/gram-pairs.tsv")
    val binFile = File("src/main/assets/association/gram-pairs.bin")

    fun contextsOf(tsv: ByteArray): List<String> =
        String(tsv, Charsets.UTF_8).lineSequence()
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .filter { !it.startsWith("context\t") }
            .map { it.substringBefore('\t') }
            .distinct()
            .toList()

    /** `gram-pairs.tsv` 的数据行数（去掉表头、空行与注释）。 */
    fun dataRowsOf(tsv: ByteArray): Int =
        String(tsv, Charsets.UTF_8).lineSequence()
            .count { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("context\t") }

    fun parseBestOf(bytes: ByteArray, runs: Int = 5): Pair<GenericAssociationTable, Long> {
        GenericAssociationTable.parse(bytes, null)
        GenericAssociationTable.parse(bytes, null)
        var best = Long.MAX_VALUE
        var table = GenericAssociationTable.EMPTY
        repeat(runs) {
            val started = System.nanoTime()
            table = GenericAssociationTable.parse(bytes, null)
            val elapsed = (System.nanoTime() - started) / 1_000_000L
            if (elapsed < best) best = elapsed
        }
        return table to best
    }

    test("二进制索引与 TSV 解析出同一张表、同一批后续词") {
        val tsvBytes = tsvFile.readBytes()
        val tsvTable = GenericAssociationTable.parse(tsvBytes, null)
        val binTable = GenericAssociationTable.parse(binFile.readBytes(), null)
        binTable.isEmpty shouldBe false
        binTable.contextCount shouldBe tsvTable.contextCount
        binTable.gramRowCount shouldBe tsvTable.gramRowCount
        binTable.contextCount shouldBe 68001
        binTable.gramRowCount shouldBe 186991

        // 防回归：`.bin` 必须与同名 `.tsv` 的数据行数一致。两者曾经不同步
        // （bin 192,003 行 / tsv 186,991 行，因为重建 tsv 后忘了重跑索引脚本），
        // 而运行时优先读 `.bin`，设备上就一直在用旧表。
        val dataRows = dataRowsOf(tsvBytes)
        tsvTable.gramRowCount shouldBe dataRows
        binTable.gramRowCount shouldBe dataRows

        val contexts = contextsOf(tsvFile.readBytes())
        var compared = 0
        var nonEmpty = 0
        for (index in contexts.indices step 337) {
            val context = contexts[index]
            val expected = tsvTable.lookup(context).map { it.text to it.score }
            val actual = binTable.lookup(context).map { it.text to it.score }
            actual shouldBe expected
            compared++
            if (actual.isNotEmpty()) nonEmpty++
        }
        compared shouldBe contexts.size.div(337) + 1
        // 抽样里绝大多数上下文都能查到后续词，说明索引定位没整体偏。
        (nonEmpty * 10 > compared * 8) shouldBe true
    }

    test("装载耗时：二进制索引不扫表，比 TSV 解析更快") {
        val tsvBytes = tsvFile.readBytes()
        val binBytes = binFile.readBytes()
        val (_, tsvMs) = parseBestOf(tsvBytes)
        val (_, binMs) = parseBestOf(binBytes)
        // 输出到报告里做「改前/改后」的 JVM 侧证据。
        println("association load (JVM best-of-5): tsv=${tsvMs}ms bin=${binMs}ms " +
            "tsv=${tsvBytes.size}B bin=${binBytes.size}B")
        // 索引路径只是头部校验 + 偏移表拷贝，必须明显快于逐行扫描。
        (binMs <= tsvMs) shouldBe true
    }
})
