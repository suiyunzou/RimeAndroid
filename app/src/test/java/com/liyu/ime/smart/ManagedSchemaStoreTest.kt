// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import io.kotest.core.spec.style.FunSpec
import java.io.File
import java.io.IOException
import java.util.Properties

class ManagedSchemaStoreTest : FunSpec({
    val temporary = TemporaryFolder()
    beforeTest { temporary.create() }
    afterTest { temporary.delete() }
    val id = "lisy_catalog_test"
    val raw = "# public fixture\n---\nname: original\nimport_tables: [missing_dependency]\n...\n日\ta\n月\tb\n".toByteArray()
    val license = "Fixture permission notice".toByteArray()
    fun entry(bytes: ByteArray = raw, kind: String = "cangjie", count: Int = 2) = CatalogScheme(
        id, "Test", "1", "Fixture", "https://example.invalid/source", "Fixture", "fixture.txt", "Test", kind, count, "a → 日",
        listOf(CatalogSource("dict", "https://example.invalid/dict", bytes.size.toLong(), ManagedSchemaStore.sha256(bytes))),
    )
    fun roots() = temporary.newFolder("user") to temporary.newFolder("state")
    fun compiled(root: File) {
        File(root, "build").mkdirs()
        listOf("schema.yaml", "table.bin", "prism.bin").forEach { File(root, "build/$id.$it").writeText("compiled-$it") }
    }

    test("install and remove preserve existing schemes and learning") {
        val (root, state) = roots()
        val old = File(root, "wanxiang.schema.yaml").apply { writeText("original schema") }
        val learning = File(root, "$id.userdb").apply { mkdir(); resolve("learning").writeText("learned") }
        val userWords = File(root, "smart_imported.tsv").apply { writeText("private words") }
        val store = ManagedSchemaStore(root, state)
        val pending = store.install(entry(), mapOf("dict" to raw), license)
        assertFalse(pending.ready)
        compiled(root)
        val ready = store.complete(pending)
        assertTrue(store.read(id)!!.ready)
        val removal = store.removeFiles(ready)
        store.finishRemoval(removal)
        assertNull(store.read(id))
        assertEquals("original schema", old.readText())
        assertEquals("private words", userWords.readText())
        assertEquals("learned", learning.resolve("learning").readText())
        assertFalse(File(root, "$id.schema.yaml").exists())
        assertFalse(File(root, "build/$id.table.bin").exists())
    }

    test("complete rejects missing or empty compiled artifacts") {
        val (root, state) = roots()
        val store = ManagedSchemaStore(root, state)
        val pending = store.install(entry(), mapOf("dict" to raw), license)
        assertThrows(IllegalArgumentException::class.java) { store.complete(pending) }
        compiled(root)
        File(root, "build/$id.prism.bin").writeBytes(byteArrayOf())
        assertThrows(IllegalArgumentException::class.java) { store.complete(pending) }
        assertFalse(store.read(id)!!.ready)
        store.rollbackInstall(pending)
        assertNull(store.read(id))
    }

    test("corrupt download publishes nothing") {
        val (root, state) = roots()
        val store = ManagedSchemaStore(root, state)
        assertThrows(IllegalArgumentException::class.java) { store.install(entry(), mapOf("dict" to (raw + 1)), license) }
        assertTrue(root.listFiles()!!.isEmpty())
        assertNull(store.read(id))
    }

    test("existing user file is never replaced") {
        val (root, state) = roots()
        val existing = File(root, "$id.dict.yaml").apply { writeText("custom override") }
        val store = ManagedSchemaStore(root, state)
        assertThrows(IllegalArgumentException::class.java) { store.install(entry(), mapOf("dict" to raw), license) }
        assertEquals("custom override", existing.readText())
        assertNull(store.read(id))
    }

    test("publication failure rolls back already published files") {
        val (root, state) = roots()
        var writes = 0
        val store = ManagedSchemaStore(root, state) { from, to ->
            if (++writes == 2) throw IOException("injected publication failure")
            check(from.renameTo(to))
        }
        assertThrows(IOException::class.java) { store.install(entry(), mapOf("dict" to raw), license) }
        assertTrue(root.listFiles()!!.isEmpty())
        assertNull(store.read(id))
    }

    test("modified source stops removal before any file is deleted") {
        val (root, state) = roots()
        val store = ManagedSchemaStore(root, state)
        val receipt = store.install(entry(), mapOf("dict" to raw), license)
        File(root, "$id.dict.yaml").writeText("user edited")
        assertThrows(IllegalArgumentException::class.java) { store.removeFiles(receipt) }
        assertTrue(File(root, "$id.schema.yaml").exists())
        assertEquals("user edited", File(root, "$id.dict.yaml").readText())
        assertNotNull(store.read(id))
    }

    test("deployment failure can restore removed files and record") {
        val (root, state) = roots()
        val store = ManagedSchemaStore(root, state)
        val pending = store.install(entry(), mapOf("dict" to raw), license)
        compiled(root)
        val receipt = store.complete(pending)
        val removal = store.removeFiles(receipt)
        store.restore(removal)
        store.verifySources(receipt)
        assertTrue(File(root, "build/$id.prism.bin").exists())
        assertTrue(store.read(id)!!.ready)
    }

    test("changed generated cache is retained") {
        val (root, state) = roots()
        val store = ManagedSchemaStore(root, state)
        val pending = store.install(entry(), mapOf("dict" to raw), license)
        compiled(root)
        val receipt = store.complete(pending)
        val cache = File(root, "build/$id.schema.yaml").apply { writeText("new user deployment") }
        store.finishRemoval(store.removeFiles(receipt))
        assertEquals("new user deployment", cache.readText())
    }

    test("tampered record cannot name an unrelated file") {
        val (root, state) = roots()
        val store = ManagedSchemaStore(root, state)
        store.install(entry(), mapOf("dict" to raw), license)
        val file = File(state, "$id.properties")
        val props = Properties().apply { file.inputStream().use { load(it) } }
        props.setProperty("file.../wanxiang.schema.yaml", ManagedSchemaStore.sha256(raw))
        file.outputStream().use { props.store(it, null) }
        assertThrows(IllegalArgumentException::class.java) { store.read(id) }
        assertThrows(IllegalArgumentException::class.java) { store.read("../wanxiang") }
    }

    test("conversion discards dependencies and rejects unexpected codes") {
        val converted = ManagedSchemaStore.dictionary(entry(), mapOf("dict" to raw)).toString(Charsets.UTF_8)
        assertFalse(converted.contains("missing_dependency"))
        assertTrue(converted.lineSequence().any { it == "日\ta" })
        val bad = "---\n...\n字\t../../path\n".toByteArray()
        assertThrows(IllegalArgumentException::class.java) { ManagedSchemaStore.dictionary(entry(bad, count = 1), mapOf("dict" to bad)) }
    }

    test("Yi conversion uses only the declared syllable range") {
        val data = "0041;LATIN CAPITAL LETTER A;Lu;0\nA000;YI SYLLABLE IT;Lo;0\nA001;YI SYLLABLE IX;Lo;0\n".toByteArray()
        val result = ManagedSchemaStore.dictionary(entry(data, "yi"), mapOf("dict" to data)).toString(Charsets.UTF_8)
        assertTrue(result.contains("ꀀ\tit\t100"))
        assertTrue(result.contains("ꀁ\tix\t100"))
        assertFalse(result.contains("LATIN CAPITAL"))
        assertFalse(ManagedSchemaStore.schema(entry(data, "yi")).contains("import_preset"))
    }
    test("native frequency semantics preserve missing absolute and percentage weights") {
        val data = "---\n...\n常用字\ta\n稀字\ta\t\n词语\tb\t5%\n另一词\tc\t100%\n零权\td\t0%\n固定\te\t23\n".toByteArray()
        for (kind in listOf("cangjie", "cantonese")) {
            val result = ManagedSchemaStore.dictionary(entry(data, kind, 6), mapOf("dict" to data)).toString(Charsets.UTF_8)
            val body = result.substringAfter("...\n").lineSequence().filter { it.isNotEmpty() }.toList()
            assertEquals(listOf("常用字\ta", "稀字\ta", "词语\tb\t5%", "另一词\tc\t100%", "零权\td\t0%", "固定\te\t23"), body)
            assertTrue(result.contains("use_preset_vocabulary: true\nvocabulary: essay\nmax_phrase_length: 1"))
        }
    }
})
