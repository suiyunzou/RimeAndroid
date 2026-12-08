// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class PackEntryFileTest : FunSpec({
    fun atomicReplace(): (File, File) -> Unit = { from, to ->
        Files.move(
            from.toPath(),
            to.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
        Unit
    }

    fun withRoot(block: (File) -> Unit) {
        val root = Files.createTempDirectory("pack-entry-test").toFile()
        try {
            block(root)
        } finally {
            root.walkBottomUp().forEach { if (it.isFile) it.delete() else it.delete() }
        }
    }

    /** 在临时根目录里造一份 `smart_packs/<id>.tsv`，与 App 的落盘位置一致。 */
    fun packFile(
        root: File,
        text: String,
    ): File {
        val directory = File(root, PackStore.DIR_NAME).apply { mkdirs() }
        return File(directory, "mingren.tsv").apply { writeBytes(text.toByteArray(Charsets.UTF_8)) }
    }

    fun leftovers(file: File): List<String> = file.parentFile?.list()?.filter { it.endsWith(".tmp") }.orEmpty()

    test("解析跳过注释与空行，未删除时逐字节写回") {
        val source = "# 头\n阿扁\tā biǎn\t82\n\n乙\tyi\t1\n"
        val document = PackEntryFile.parse(source.toByteArray(Charsets.UTF_8))
        document.entries.map { it.text } shouldBe listOf("阿扁", "乙")
        document.entries.first().code shouldBe "ā biǎn"
        document.entries.first().weight shouldBe "82"
        document.encode().toString(Charsets.UTF_8) shouldBe source
        document.skipped shouldBe 0
    }

    test("删除只移除目标行，其余行与末尾换行逐字节不变") {
        withRoot { root ->
            val source = "# 头\n甲\tjia\t1\n乙\tyi\t2\n丙\tbing\t3\n"
            val file = packFile(root, source)
            val document = PackEntryFile.load(file)
            val target = document.entries.single { it.text == "乙" }

            val edit = PackEntryFile.replace(file, document.without(listOf(target)), atomicReplace())

            file.readBytes().toString(Charsets.UTF_8) shouldBe "# 头\n甲\tjia\t1\n丙\tbing\t3\n"
            edit.bytes shouldBe file.length()
            edit.sha256 shouldBe PackManifest.sha256(file.readBytes())
            leftovers(file) shouldBe emptyList()
        }
    }

    test("CRLF 词包删除后仍写 CRLF，不会混进 LF") {
        withRoot { root ->
            val source = "# 头\r\n甲\tjia\t1\r\n乙\tyi\t2\r\n"
            val file = packFile(root, source)
            val document = PackEntryFile.load(file)
            val target = document.entries.single { it.text == "甲" }

            PackEntryFile.replace(file, document.without(listOf(target)), atomicReplace())

            file.readBytes().toString(Charsets.UTF_8) shouldBe "# 头\r\n乙\tyi\t2\r\n"
        }
    }

    test("词条行被外部改动后拒绝删除，避免删错行") {
        val document = PackEntryFile.parse("甲\tjia\t1\n".toByteArray(Charsets.UTF_8))
        val stale = document.entries.single().copy(raw = "甲\tjia\t9")
        val error = shouldThrow<IllegalArgumentException> { document.without(listOf(stale)) }
        error.message.orEmpty() shouldContain "改动"
    }

    test("替换失败时旧文件逐字节不变，且不留临时文件") {
        withRoot { root ->
            val source = "甲\tjia\t1\n"
            val file = packFile(root, source)
            val document = PackEntryFile.load(file)
            val before = file.readBytes()
            val failing: (File, File) -> Unit = { _, _ -> throw IOException("模拟替换失败") }

            val error = shouldThrow<IOException> {
                PackEntryFile.replace(file, document.without(listOf(document.entries.single())), failing)
            }

            error.message.orEmpty() shouldContain "未删除"
            file.readBytes() shouldBe before
            leftovers(file) shouldBe emptyList()
        }
    }

    test("搜索：编码去声调去空格后也能命中") {
        val document = PackEntryFile.parse(
            "阿扁\tā biǎn\t82\n艾斯\tài sī\t257\n".toByteArray(Charsets.UTF_8),
        )
        document.filter("bian").map { it.text } shouldBe listOf("阿扁")
        document.filter("a bian").map { it.text } shouldBe listOf("阿扁")
        document.filter("阿扁").map { it.text } shouldBe listOf("阿扁")
        document.filter("si").map { it.text } shouldBe listOf("艾斯")
        document.filter("  ").size shouldBe 2
        document.filter("没有这个词").size shouldBe 0
    }

    test("recordLocalEdit 只换 bytes/sha256，保留版本与安装时间") {
        withRoot { root ->
            val store = PackStore(root) { from, to -> atomicReplace()(from, to) }
            store.recordInstalled(
                PackManifest.PackEntry(
                    id = "mingren",
                    title = "万象 · 名人",
                    version = 3,
                    url = "https://example.com/mingren.tsv",
                    bytes = 11,
                    sha256 = "a".repeat(64),
                    minAppVersion = 1,
                ),
                at = 1000L,
            )

            val state = store.recordLocalEdit("mingren", 9, "B".repeat(64))
            val pack = state.packs.getValue("mingren")
            pack.version shouldBe 3
            pack.installedAt shouldBe 1000L
            pack.title shouldBe "万象 · 名人"
            pack.bytes shouldBe 9
            // 落盘统一小写，与 recordInstalled 的写法一致
            pack.sha256 shouldBe "b".repeat(64)

            // schema 没变，既有读取路径照旧可用（旧版本客户端读新文件也不会崩）
            val reopened = PackStore(root) { from, to -> atomicReplace()(from, to) }.read()
            reopened.schema shouldBe 1
            reopened.packs.getValue("mingren").sha256 shouldBe "b".repeat(64)

            // 未安装的 id 不会凭空生出记录
            store.recordLocalEdit("yiren", 1, "c".repeat(64)).packs.containsKey("yiren") shouldBe false
        }
    }
})
