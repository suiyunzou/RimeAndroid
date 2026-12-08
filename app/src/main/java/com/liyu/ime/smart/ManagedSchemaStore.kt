// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID

/** Owns only catalog-prefixed source files and matching generated caches, never userdb/custom files. */
class ManagedSchemaStore(
    private val userRoot: File,
    private val stateRoot: File,
    private val move: (File, File) -> Unit = { from, to ->
        check(!to.exists() && from.renameTo(to)) { "无法发布方案文件" }
    },
) {
    data class Receipt(val id: String, val ready: Boolean, val hashes: Map<String, String>)
    data class Removal(val receipt: Receipt, val backup: File, val removed: List<String>)

    fun read(id: String): Receipt? {
        validateId(id)
        val file = record(id)
        if (!file.exists()) return null
        require(file.length() <= 64 * 1024) { "安装记录损坏" }
        val properties = Properties().apply { file.inputStream().use { load(it) } }
        require(properties.getProperty("id") == id) { "安装记录不匹配" }
        val hashes = properties.stringPropertyNames().filter { it.startsWith("file.") }.associate {
            val path = it.removePrefix("file.")
            validatePath(id, path)
            val hash = properties.getProperty(it)
            require(hash.matches(Regex("[0-9a-f]{64}"))) { "安装记录校验值无效" }
            path to hash
        }
        require(hashes.keys.containsAll(sourceNames(id))) { "安装记录缺少文件" }
        return Receipt(id, properties.getProperty("ready") == "true", hashes)
    }

    /** All downloads and conversions finish before the first published file. Schema is published last. */
    fun install(scheme: CatalogScheme, downloads: Map<String, ByteArray>, license: ByteArray): Receipt {
        validateId(scheme.id)
        require(read(scheme.id) == null) { "方案已有安装记录，请先完成或移除该安装" }
        require(license.isNotEmpty() && license.size <= 128 * 1024) { "许可文件无效" }
        val dictionary = dictionary(scheme, downloads)
        val files = linkedMapOf(
            "${scheme.id}.dict.yaml" to dictionary,
            "${scheme.id}.LICENSE.txt" to license,
            "${scheme.id}.schema.yaml" to schema(scheme).toByteArray(Charsets.UTF_8),
        )
        files.keys.forEach { require(!target(scheme.id, it).exists()) { "存在同名个人文件，安装已停止：$it" } }
        val staging = scratch(userRoot, scheme.id)
        val published = mutableListOf<String>()
        val receipt = Receipt(scheme.id, false, files.mapValues { sha256(it.value) })
        try {
            files.forEach { (name, bytes) -> writeSynced(File(staging, name), bytes) }
            save(receipt)
            files.keys.forEach { name ->
                val destination = target(scheme.id, name)
                require(!destination.exists()) { "出现同名文件，安装已停止：$name" }
                move(File(staging, name), destination)
                published += name
            }
            return receipt
        } catch (error: Exception) {
            published.asReversed().forEach { name ->
                val file = target(scheme.id, name)
                if (file.isFile && sha256(file.readBytes()) == receipt.hashes[name]) file.delete()
            }
            if (published.none { target(scheme.id, it).exists() }) record(scheme.id).delete()
            throw error
        } finally {
            cleanScratch(staging)
        }
    }

    fun complete(receipt: Receipt): Receipt {
        verifySources(receipt)
        listOf("schema.yaml", "table.bin", "prism.bin").forEach { suffix ->
            val compiled = target(receipt.id, "build/${receipt.id}.$suffix")
            require(compiled.isFile && compiled.length() > 0) { "方案编译产物不完整：$suffix" }
        }
        val hashes = receipt.hashes.toMutableMap()
        CACHE_SUFFIXES.forEach { suffix ->
            val path = "build/${receipt.id}.$suffix"
            val file = target(receipt.id, path)
            if (file.isFile) hashes[path] = sha256(file)
        }
        return Receipt(receipt.id, true, hashes).also(::save)
    }

    /** Used after a failed deployment; exact content checks preserve any intervening user edits. */
    fun rollbackInstall(receipt: Receipt) {
        receipt.hashes.forEach { (path, hash) ->
            val file = target(receipt.id, path)
            if (file.exists()) {
                require(file.isFile && sha256(file) == hash) { "文件已被修改，已保留：$path" }
                check(file.delete()) { "无法清理失败的安装：$path" }
            }
        }
        check(!record(receipt.id).exists() || record(receipt.id).delete()) { "无法清理安装记录" }
    }

    fun verifySources(receipt: Receipt) {
        sourceNames(receipt.id).forEach { path ->
            val file = target(receipt.id, path)
            require(file.isFile && sha256(file) == receipt.hashes[path]) { "方案文件缺失或已有个人修改，未删除：$path" }
        }
    }

    fun removeFiles(receipt: Receipt): Removal {
        verifySources(receipt)
        val backup = scratch(stateRoot, receipt.id)
        val removed = mutableListOf<String>()
        try {
            receipt.hashes.forEach { (path, hash) ->
                val file = target(receipt.id, path)
                if (file.isFile && sha256(file) == hash) {
                    val copy = File(backup, path.replace('/', '_'))
                    file.inputStream().use { input -> copy.outputStream().use { output -> input.copyTo(output); output.fd.sync() } }
                }
            }
            receipt.hashes.forEach { (path, hash) ->
                val copy = File(backup, path.replace('/', '_'))
                if (!copy.exists()) return@forEach
                val file = target(receipt.id, path)
                require(file.isFile && sha256(file) == hash) { "文件在移除前发生变化：$path" }
                check(file.delete()) { "无法移除：$path" }
                removed += path
            }
            return Removal(receipt, backup, removed)
        } catch (error: Exception) {
            restore(Removal(receipt, backup, removed))
            throw error
        }
    }

    fun restore(removal: Removal) {
        removal.removed.forEach { path ->
            val destination = target(removal.receipt.id, path)
            val backup = File(removal.backup, path.replace('/', '_'))
            require(sha256(backup) == removal.receipt.hashes[path]) { "恢复副本校验失败" }
            if (destination.exists()) {
                require(destination.isFile && sha256(destination) == removal.receipt.hashes[path]) { "已有新的个人文件，未覆盖：$path" }
            } else {
                destination.parentFile?.mkdirs()
                check(destination.createNewFile()) { "恢复位置已被占用：$path" }
                backup.inputStream().use { input -> destination.outputStream().use { output -> input.copyTo(output); output.fd.sync() } }
            }
        }
        cleanScratch(removal.backup)
    }

    fun finishRemoval(removal: Removal) {
        check(record(removal.receipt.id).delete()) { "无法更新安装记录" }
        cleanScratch(removal.backup)
    }

    private fun save(receipt: Receipt) {
        stateRoot.mkdirs()
        val properties = Properties().apply {
            setProperty("id", receipt.id)
            setProperty("ready", receipt.ready.toString())
            receipt.hashes.forEach { (path, hash) -> validatePath(receipt.id, path); setProperty("file.$path", hash) }
        }
        val destination = record(receipt.id)
        val temporary = File(stateRoot.canonicalFile, "${receipt.id}-${UUID.randomUUID()}.tmp")
        try {
            temporary.outputStream().use { properties.store(it, "Lisy managed public schema; no learning data"); it.fd.sync() }
            // Both files are in private application storage, not the Rime user directory.
            val previous = File(stateRoot.canonicalFile, "${receipt.id}-${UUID.randomUUID()}.previous")
            if (destination.exists()) check(destination.renameTo(previous)) { "无法暂存旧安装记录" }
            if (!temporary.renameTo(destination)) {
                if (previous.exists()) previous.renameTo(destination)
                throw IOException("无法保存安装记录")
            }
            previous.delete()
        } finally { temporary.delete() }
    }

    private fun record(id: String): File {
        validateId(id)
        stateRoot.mkdirs()
        return File(stateRoot.canonicalFile, "$id.properties").also {
            require(it.canonicalFile == it.absoluteFile) { "安装记录路径无效" }
        }
    }

    private fun target(id: String, path: String): File {
        validatePath(id, path)
        userRoot.mkdirs()
        return File(userRoot.canonicalFile, path).also {
            require(it.canonicalFile == it.absoluteFile && it.canonicalPath.startsWith(userRoot.canonicalPath + File.separator)) { "方案路径无效" }
        }
    }

    private fun validatePath(id: String, path: String) {
        validateId(id)
        require(path in sourceNames(id) || CACHE_SUFFIXES.any { path == "build/$id.$it" }) { "安装记录包含非托管路径" }
    }

    companion object {
        const val MAX_SOURCE_BYTES = 16L * 1024 * 1024
        private val CACHE_SUFFIXES = listOf("schema.yaml", "table.bin", "prism.bin", "reverse.bin")
        private fun validateId(id: String) = require(id.matches(Regex("lisy_catalog_[a-z]+"))) { "方案标识无效" }
        private fun sourceNames(id: String) = listOf("$id.schema.yaml", "$id.dict.yaml", "$id.LICENSE.txt")
        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        private fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        private fun writeSynced(file: File, bytes: ByteArray) = file.outputStream().use { it.write(bytes); it.fd.sync() }
        private fun scratch(root: File, id: String): File {
            root.mkdirs()
            return File(root.canonicalFile, ".$id-${UUID.randomUUID()}").also { check(it.mkdir()) { "无法创建暂存目录" } }
        }
        private fun cleanScratch(directory: File) {
            // Cleanup cannot undo a committed transaction; never recurse into unexpected content.
            directory.listFiles()?.forEach { if (it.isFile) it.delete() }
            directory.delete()
        }

        /** No YAML parser, scripts, includes, or executable upstream schemas are accepted. */
        fun dictionary(scheme: CatalogScheme, downloads: Map<String, ByteArray>): ByteArray {
            val rows = ArrayList<String>()
            scheme.files.forEach { source ->
                val bytes = requireNotNull(downloads[source.name]) { "缺少下载文件" }
                require(bytes.size.toLong() == source.bytes && source.bytes <= MAX_SOURCE_BYTES && sha256(bytes) == source.sha256) { "数据校验失败" }
                val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
                require(!text.contains('\u0000')) { "不接受二进制数据" }
                if (scheme.kind == "yi") {
                    text.lineSequence().forEach { line ->
                        val parts = line.split(';')
                        val cp = parts.firstOrNull()?.toIntOrNull(16) ?: return@forEach
                        if (cp in 0xA000..0xA48C && parts.getOrNull(1)?.startsWith("YI SYLLABLE ") == true) {
                            val code = parts[1].removePrefix("YI SYLLABLE ").lowercase(java.util.Locale.ROOT)
                            require(code.matches(Regex("[a-z]+")))
                            rows += "${String(Character.toChars(cp))}\t$code\t100"
                        }
                    }
                } else {
                    val lines = text.lineSequence().toList()
                    val start = lines.indexOfFirst { it.trim() == "..." }
                    require(start >= 0) { "码表缺少正文分隔符" }
                    lines.drop(start + 1).forEach { line ->
                        if (line.isBlank() || line.trimStart().startsWith('#')) return@forEach
                        val parts = line.trimEnd('\r').split('\t')
                        require(parts.size in 2..3 && parts[0].isNotEmpty() && parts[0].none { it.isISOControl() }) { "码表行无效" }
                        require(parts[1].matches(Regex("[a-z0-9]+(?: [a-z0-9]+)*"))) { "码表编码无效" }
                        // Native Rime resolves missing weights through the preset vocabulary;
                        // percentages scale that frequency, while numeric weights are absolute.
                        val weight = parts.getOrNull(2)?.trim().orEmpty()
                        require(weight.isEmpty() || weight.matches(Regex("[0-9]+(?:\\.[0-9]+)?%?"))) { "码表权重无效" }
                        rows += if (weight.isEmpty()) "${parts[0]}\t${parts[1]}" else "${parts[0]}\t${parts[1]}\t$weight"
                    }
                }
                require(rows.size <= 500_000) { "码表条目超限" }
            }
            require(rows.size == scheme.entries) { "码表条目数与目录不符" }
            // Lookup applies to explicit words too; limiting auto-imports to one character
            // prevents adding an unrelated phrase table to these basic adaptations.
            val vocabulary = if (scheme.kind == "yi") "use_preset_vocabulary: false\n"
                else "use_preset_vocabulary: true\nvocabulary: essay\nmax_phrase_length: 1\n"
            val revision = if (scheme.kind == "yi") "catalog-1" else "catalog-2"
            return ("# Adapted public data; source: ${scheme.sourceUrl}\n# License and attribution: ${scheme.id}.LICENSE.txt\n---\nname: ${scheme.id}\nversion: \"$revision\"\nsort: by_weight\n" + vocabulary + "...\n" + rows.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8)
        }

        fun schema(scheme: CatalogScheme): String {
            validateId(scheme.id)
            val translator = if (scheme.kind == "cantonese") "script_translator" else "table" + "_translator"
            val algebra = if (scheme.kind == "cantonese") """
  algebra:
    - derive/\d//
    - xform/1/v/
    - xform/4/vv/
    - xform/2/x/
    - xform/5/xx/
    - xform/3/q/
    - xform/6/qq/
""".trimEnd() else ""
            return """
# Lisy dependency-free basic adaptation. See ${scheme.id}.LICENSE.txt.
schema:
  schema_id: ${scheme.id}
  name: "${scheme.name}"
  version: "1.0"
  author: ["笠语输入法基础适配；原始数据见来源与许可"]
switches:
  - name: ascii_mode
    reset: 0
    states: [中文, 英文]
engine:
  processors: [ascii_composer, recognizer, key_binder, speller, punctuator, selector, navigator, express_editor]
  segmentors: [ascii_segmentor, abc_segmentor, punct_segmentor, fallback_segmentor]
  translators: [punct_translator, $translator]
  filters: [uniquifier]
speller:
  alphabet: abcdefghijklmnopqrstuvwxyz
  delimiter: " '"
$algebra
translator:
  dictionary: ${scheme.id}
  user_dict: ${scheme.id}
  enable_sentence: ${scheme.kind == "cantonese"}
  enable_user_dict: true
  enable_completion: true
punctuator:
  half_shape:
    ',': '，'
    '.': '。'
    '?': '？'
    '!': '！'
key_binder:
  bindings: []
recognizer:
  patterns: {}
""".trimStart()
        }
    }
}
