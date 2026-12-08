// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private fun entry(
    text: String,
    code: String,
    weight: Int = 100,
) = LocalDictionaryParser.Entry(text, code, weight)

private fun tempRoot(prefix: String): File = Files.createTempDirectory(prefix).toFile()

private fun cleanup(root: File) {
    root.listFiles()?.forEach { it.delete() }
    root.delete()
}

private fun storeAt(root: File) = LocalDictionaryStore(root) { from, to ->
    Files.move(
        from.toPath(),
        to.toPath(),
        StandardCopyOption.REPLACE_EXISTING,
        StandardCopyOption.ATOMIC_MOVE,
    )
    Unit
}

class LocalDictionaryStoreTest : FunSpec({
    test("TSV normalizes pinyin, preserves weight, reports bad rows and deduplicates") {
        val result = LocalDictionaryParser.parse("你好\tni hao\t88\n你好\tni'hao\t999\n女儿\tnǚ ér\n错行\n坏码\t123\n".toByteArray())
        result.entries.map { it.code } shouldBe listOf("ni hao", "nv er")
        result.entries.first().weight shouldBe 88
        result.invalid shouldBe 2
        result.duplicates shouldBe 1
        result.errors shouldBe listOf(4,5)
    }
    test("Rime dictionary header is data only and columns are checked") {
        val valid = "---\nname: local\nversion: '1'\ncolumns: [text, code, weight]\n...\n测试\tce shi\t200\n"
        LocalDictionaryParser.parse(valid.toByteArray()).entries.single().text shouldBe "测试"
        shouldThrow<IllegalArgumentException> { LocalDictionaryParser.parse(valid.replace("text, code", "code, text").toByteArray()) }
        shouldThrow<IllegalArgumentException> { LocalDictionaryParser.parse("---\nname: broken\n".toByteArray()) }
    }
    test("empty binary oversized and invalid UTF8 imports cannot replace existing data") {
        listOf(byteArrayOf(), byteArrayOf(0,0), byteArrayOf(0xc0.toByte(),0xaf.toByte()), ByteArray(LocalDictionaryParser.MAX_BYTES + 1)).forEach {
            shouldThrow<IllegalArgumentException> { LocalDictionaryParser.parse(it) }
        }
    }
    test("atomic store persists across instances, merges without overwriting and deletes only a chosen word") {
        val root = tempRoot("local-dictionary-test")
        val a = LocalDictionaryParser.Entry("测试", "ce shi", 20)
        val b = LocalDictionaryParser.Entry("词库", "ci ku", 30)
        try {
            File(root,"unrelated.txt").writeText("preserved")
            storeAt(root).append(listOf(a)) shouldBe 1
            val revision = File(root,"smart_imported.tsv").readLines().first()
            storeAt(root).append(listOf(a.copy(weight=900),b)) shouldBe 1
            storeAt(root).read() shouldBe listOf(a,b)
            (File(root,"smart_imported.tsv").readLines().first() != revision) shouldBe true
            storeAt(root).remove(a.key) shouldBe true
            storeAt(root).read() shouldBe listOf(b)
            storeAt(root).remove("absent") shouldBe false
            File(root,"unrelated.txt").readText() shouldBe "preserved"
            storeAt(root).remove(b.key) shouldBe true
            storeAt(root).read() shouldBe emptyList()
        } finally { cleanup(root) }
    }
    test("failed atomic replacement leaves previous revision intact") {
        val root = tempRoot("local-dictionary-failure")
        try {
            val existing = entry("原词", "yuan ci")
            LocalDictionaryStore(root).append(listOf(existing))
            val failing = LocalDictionaryStore(root) { _,_ -> throw java.io.IOException("simulated failure") }
            shouldThrow<java.io.IOException> { failing.append(listOf(entry("新词", "xin ci"))) }
            LocalDictionaryStore(root).read() shouldBe listOf(existing)
            root.listFiles()!!.map { it.name } shouldBe listOf("smart_imported.tsv")
        } finally { cleanup(root) }
    }

    // ---------------------------------------------------------------- 我的词条：差异与计划

    test("diff reports added, updated, removed and unchanged separately") {
        val first = entry("甲", "jia")
        val second = entry("乙", "yi")
        val third = entry("丙", "bing")
        val result = LocalDictionaryTransfer.diff(
            listOf(first, second, third),
            listOf(second.copy(weight = 300), entry("丁", "ding")),
        )
        result.added.map { it.text } shouldBe listOf("丁")
        result.updated.map { it.text } shouldBe listOf("乙")
        result.updated.single().weight shouldBe 300
        result.removed.map { it.text } shouldBe listOf("甲", "丙")
        result.unchanged shouldBe 0

        val stable = LocalDictionaryTransfer.diff(listOf(first), listOf(first))
        stable.addedCount shouldBe 0
        stable.updatedCount shouldBe 0
        stable.removedCount shouldBe 0
        stable.unchanged shouldBe 1
    }

    test("append plan keeps existing order and weights, replace plan overwrites everything") {
        val first = entry("甲", "jia")
        val second = entry("乙", "yi")
        val third = entry("丙", "bing")
        val incoming = listOf(second.copy(weight = 300), entry("丁", "ding"))

        val append = LocalDictionaryTransfer.plan(listOf(first, second, third), incoming, LocalDictionaryTransfer.Mode.APPEND)
        append.entries.map { it.text } shouldBe listOf("甲", "乙", "丙", "丁")
        // 加入模式与 store.append 一致：同词条同拼音保留原权重，不计入「更新」。
        append.entries[1].weight shouldBe 100
        append.diff.updatedCount shouldBe 1
        append.appliedUpdated shouldBe 0
        append.removedApplied shouldBe 0
        append.fits shouldBe true

        val replace = LocalDictionaryTransfer.plan(listOf(first, second, third), incoming, LocalDictionaryTransfer.Mode.REPLACE)
        replace.entries shouldBe incoming
        replace.appliedUpdated shouldBe 1
        replace.removedApplied shouldBe 2
        replace.diff.removedCount shouldBe 2
    }

    test("replace all writes atomically and a failed replacement keeps the old revision") {
        val root = tempRoot("local-dictionary-replace")
        try {
            val first = entry("甲", "jia")
            val second = entry("乙", "yi")
            storeAt(root).append(listOf(first, second))
            val failing = LocalDictionaryStore(root) { _,_ -> throw java.io.IOException("simulated failure") }
            shouldThrow<java.io.IOException> { failing.replaceAll(listOf(entry("丙", "bing"))) }
            storeAt(root).read() shouldBe listOf(first, second)
            root.listFiles()!!.map { it.name } shouldBe listOf("smart_imported.tsv")

            val replacement = entry("丙", "bing")
            storeAt(root).replaceAll(listOf(replacement)) shouldBe 1
            storeAt(root).read() shouldBe listOf(replacement)
        } finally { cleanup(root) }
    }

    test("my-entries cap is 50k while file import keeps its own 4 MB limit") {
        LocalDictionaryTransfer.MAX_ENTRIES shouldBe 50_000
        LocalDictionaryTransfer.MAX_IMPORT_BYTES shouldBe 4 * 1024 * 1024
        // 公开词库下载仍按 8 MB / 10 万条走，两条通道没有被合并成一个常量。
        LocalDictionaryParser.MAX_BYTES shouldBe 8 * 1024 * 1024
        LocalDictionaryParser.MAX_ENTRIES shouldBe 100_000
    }

    test("appending beyond 50k is refused with the overage in the message") {
        val root = tempRoot("local-dictionary-cap")
        try {
            val full = (1..LocalDictionaryTransfer.MAX_ENTRIES).map { entry("词$it", "ci " + "a".repeat(1 + it % 4)) }
            storeAt(root).append(full) shouldBe LocalDictionaryTransfer.MAX_ENTRIES
            storeAt(root).read().size shouldBe LocalDictionaryTransfer.MAX_ENTRIES
            val error = shouldThrow<IllegalArgumentException> { storeAt(root).append(listOf(entry("多一个", "duo yi ge"))) }
            error.message.orEmpty() shouldContain "超出 5 万条上限"
            error.message.orEmpty() shouldContain "1 条"
            storeAt(root).read().size shouldBe LocalDictionaryTransfer.MAX_ENTRIES
        } finally { cleanup(root) }
    }

    test("oversized legacy file still loads 50k entries with an overage warning instead of failing") {
        val root = tempRoot("local-dictionary-legacy")
        try {
            val text = buildString {
                append("# revision legacy\n")
                repeat(LocalDictionaryTransfer.MAX_ENTRIES + 5) { index ->
                    append("旧词$index\tjiu ci\t100\n")
                }
            }
            File(root, "smart_imported.tsv").writeText(text)
            val store = storeAt(root)
            store.read().size shouldBe LocalDictionaryTransfer.MAX_ENTRIES
            val stored = store.inventory()
            stored.overCount shouldBe 5
            stored.warning().orEmpty() shouldContain "5 万条上限"
            val firstKey = entry("旧词0", "jiu ci").key
            // 超限时写入被拒绝，避免静默丢掉超出上限的部分。
            shouldThrow<IllegalArgumentException> { store.remove(firstKey) }
            // 显式截断后恢复正常写入。
            store.replaceAll(stored.entries) shouldBe LocalDictionaryTransfer.MAX_ENTRIES
            store.inventory().overCount shouldBe 0
            store.remove(firstKey) shouldBe true
            store.read().size shouldBe LocalDictionaryTransfer.MAX_ENTRIES - 1
        } finally { cleanup(root) }
    }

    test("file larger than 4 MB is refused by the store after the entry cap check") {
        val root = tempRoot("local-dictionary-bytes")
        try {
            val bulky = (1..9_000).map { entry("测".repeat(120) + it, "ci ".repeat(60) + "ma$it") }
            val error = shouldThrow<IllegalArgumentException> { storeAt(root).replaceAll(bulky) }
            error.message.orEmpty() shouldContain "4 MB"
            storeAt(root).read() shouldBe emptyList()
        } finally { cleanup(root) }
    }

    // ---------------------------------------------------------------- 我的词条：编辑与导出

    test("editing replaces the entry at its original position and rejects duplicates") {
        val root = tempRoot("local-dictionary-edit")
        try {
            val first = entry("甲", "jia")
            val second = entry("乙", "yi")
            val third = entry("丙", "bing")
            val store = storeAt(root)
            store.append(listOf(first, second, third))
            val renamed = entry("乙改", "yi gai", 300)
            store.update(second, renamed) shouldBe true
            store.read() shouldBe listOf(first, renamed, third)

            val duplicate = shouldThrow<IllegalArgumentException> { store.update(first, entry("丙", "bing", 500)) }
            duplicate.message.orEmpty() shouldContain "已存在"
            store.read() shouldBe listOf(first, renamed, third)

            shouldThrow<IllegalArgumentException> { store.update(entry("不存在", "bu cun"), entry("新", "xin")) }
            store.update(first, first) shouldBe false
            store.update(first, first.copy(weight = 900)) shouldBe true
            store.read().first().weight shouldBe 900
        } finally { cleanup(root) }
    }

    test("search matches words and pinyin with or without separators") {
        val source = listOf(
            entry("澜屿湾", "lan yu wan"),
            entry("星河工作室", "xing he gong zuo shi"),
            entry("我们的未来", "wo men de wei lai"),
        )
        LocalDictionaryTransfer.filter(source, "").size shouldBe 3
        LocalDictionaryTransfer.filter(source, "   ").size shouldBe 3
        LocalDictionaryTransfer.filter(source, "澜屿").map { it.text } shouldBe listOf("澜屿湾")
        LocalDictionaryTransfer.filter(source, "LAN").map { it.text } shouldBe listOf("澜屿湾")
        LocalDictionaryTransfer.filter(source, "lanyuwan").map { it.text } shouldBe listOf("澜屿湾")
        LocalDictionaryTransfer.filter(source, "lan'yu").map { it.text } shouldBe listOf("澜屿湾")
        LocalDictionaryTransfer.filter(source, "gongzuo").map { it.text } shouldBe listOf("星河工作室")
        LocalDictionaryTransfer.filter(source, "不存在") shouldBe emptyList()
    }

    test("export serializes the stored format and round-trips through both readers") {
        val entries = listOf(entry("星河工作室", "xing he gong zuo shi", 88), entry("澜屿湾", "lan yu wan"))
        val text = LocalDictionaryTransfer.serialize(entries, revision = "rev-test")
        text.lineSequence().first() shouldBe "# revision rev-test"
        LocalDictionaryParser.parse(text.toByteArray()).entries shouldBe entries
        LocalDictionaryTransfer.decodeStored(text.toByteArray()).entries shouldBe entries

        val root = tempRoot("local-dictionary-export")
        try {
            val store = storeAt(root)
            store.append(entries)
            // 存储文件本身就能被导入通道读回，导出格式与存储格式一致。
            LocalDictionaryParser.parse(File(root, "smart_imported.tsv").readBytes()).entries shouldBe entries
        } finally { cleanup(root) }
    }

    test("clearing my entries keeps only the revision header and stays readable") {
        val root = tempRoot("local-dictionary-clear")
        try {
            val store = storeAt(root)
            store.append(listOf(entry("甲", "jia"), entry("乙", "yi")))
            store.clear() shouldBe 0
            store.read() shouldBe emptyList()
            File(root, "smart_imported.tsv").readLines().first().startsWith("# revision") shouldBe true
            store.append(listOf(entry("丙", "bing"))) shouldBe 1
            store.read().map { it.text } shouldBe listOf("丙")
        } finally { cleanup(root) }
    }
})
