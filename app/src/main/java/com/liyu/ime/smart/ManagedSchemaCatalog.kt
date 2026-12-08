// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.res.AssetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import kotlin.coroutines.coroutineContext

data class CatalogSource(val name: String, val url: String, val bytes: Long, val sha256: String)

data class CatalogScheme(
    val id: String,
    val name: String,
    val version: String,
    val source: String,
    val sourceUrl: String,
    val license: String,
    val licenseAsset: String,
    val description: String,
    val kind: String,
    val entries: Int,
    val example: String,
    val files: List<CatalogSource>,
) {
    val downloadBytes get() = files.sumOf { it.bytes }
}

/** Public, pinned data only. The application supplies dependency-free native Rime schemas. */
object ManagedSchemaCatalog {
    fun load(assets: AssetManager): List<CatalogScheme> {
        val root = assets.open("schema_catalog/catalog.json").bufferedReader().use { JSONObject(it.readText()) }
        val entries = root.getJSONArray("schemes")
        return (0 until entries.length()).map { index ->
            val item = entries.getJSONObject(index)
            val sources = item.getJSONArray("files")
            CatalogScheme(
                item.getString("id"), item.getString("name"), item.getString("version"),
                item.getString("source"), item.getString("sourceUrl"), item.getString("license"),
                item.getString("licenseAsset"), item.getString("description"), item.getString("kind"),
                item.getInt("entries"), item.getString("example"),
                (0 until sources.length()).map { fileIndex ->
                    val file = sources.getJSONObject(fileIndex)
                    CatalogSource(file.getString("name"), file.getString("url"), file.getLong("bytes"), file.getString("sha256"))
                },
            ).also { scheme ->
                require(scheme.id.matches(Regex("lisy_catalog_[a-z]+")))
                require(scheme.kind in setOf("cangjie", "cantonese", "yi"))
                require(scheme.licenseAsset.matches(Regex("schema_catalog_licenses/[a-z]+\\.txt")))
                require(scheme.entries in 1..500_000 && scheme.files.isNotEmpty())
                require(scheme.files.map { it.name }.distinct().size == scheme.files.size)
            }
        }
    }

    suspend fun download(scheme: CatalogScheme, progress: (Long, Long) -> Unit): Map<String, ByteArray> = withContext(Dispatchers.IO) {
        val completed = linkedMapOf<String, ByteArray>()
        var bytesDone = 0L
        scheme.files.forEach { source ->
            coroutineContext.ensureActive()
            require(source.bytes in 1..ManagedSchemaStore.MAX_SOURCE_BYTES)
            val url = URL(source.url)
            require(url.protocol == "https" && url.host in setOf("raw.githubusercontent.com", "www.unicode.org"))
            val output = ByteArrayOutputStream(source.bytes.toInt())
            val context = coroutineContext
            // Reuse the existing public-pack HTTPS reader and its bounded/cancellable transfer.
            PackInstaller.HttpFetcher(readTimeoutMs = 15_000).fetch(
                source.url, source.bytes,
                { done, _ -> progress(bytesDone + done, scheme.downloadBytes) },
            ) { buffer, count -> context.ensureActive(); output.write(buffer, 0, count) }
            val bytes = output.toByteArray()
            require(bytes.size.toLong() == source.bytes && ManagedSchemaStore.sha256(bytes) == source.sha256) { "下载不完整或校验不符，未安装任何文件" }
            completed[source.name] = bytes
            bytesDone += bytes.size
        }
        completed
    }
}
