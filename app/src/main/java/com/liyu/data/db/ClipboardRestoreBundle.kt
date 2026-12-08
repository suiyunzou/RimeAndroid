/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.data.db

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * An explicit document import of text clipboard history.
 *
 * Untrusted input is fully validated before opening a write transaction. Backups written while
 * image history still existed are accepted too: their `images/` members are skipped and their
 * image rows are dropped, so the text records still merge.
 */
internal object ClipboardRestoreBundle {
    private const val MANIFEST = "clipboard.json"
    private const val MAX_ROWS = 10_000
    private const val MAX_MANIFEST = 8L * 1024 * 1024
    private const val IMAGE_PREFIX = "images/"

    data class Restore(
        val rows: List<DatabaseBean>,
        val minUnpinnedCapacity: Int,
    )

    fun stagingDirectory(context: Context): File =
        File(context.cacheDir, "clipboard-restore-${UUID.randomUUID()}").also { check(it.mkdir()) }

    fun read(context: Context, uri: Uri, staging: File): Restore {
        var manifest: JSONObject? = null
        val input = checkNotNull(context.contentResolver.openInputStream(uri))
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(!entry.isDirectory)
                when {
                    entry.name == MANIFEST -> {
                        require(manifest == null)
                        val bytes = ByteArrayOutputStream()
                        copyBounded(zip, bytes, MAX_MANIFEST)
                        manifest = JSONObject(bytes.toString(Charsets.UTF_8.name()))
                    }
                    // Older backups carried owned image copies; they are not restored any more.
                    // closeEntry() below drains their bytes without storing them.
                    entry.name.startsWith(IMAGE_PREFIX) -> Unit
                    else -> throw IllegalArgumentException("Unexpected entry: ${entry.name}")
                }
                zip.closeEntry()
            }
        }
        val document = requireNotNull(manifest)
        require(document.getInt("format") == 1)
        val capacity = if (document.has("minUnpinnedCapacity")) document.getInt("minUnpinnedCapacity") else 0
        require(capacity in 0..MAX_ROWS)
        val records = document.getJSONArray("rows")
        require(records.length() in 1..MAX_ROWS)
        val rows = buildList {
            for (index in 0 until records.length()) {
                val row = records.getJSONObject(index)
                val type = requireNotNull(DatabaseBean.BeanType.entries.getOrNull(row.getInt("type")))
                // A manifest from an older release may still list image rows; they have no bytes.
                if (type == DatabaseBean.BeanType.IMAGE) continue
                val pinned = row.getInt("pinned")
                require(pinned in 0..1)
                require(row.nullableString("imagePath") == null)
                require(row.nullableString("imageHash") == null)
                add(
                    DatabaseBean(
                        text = row.nullableString("text"),
                        html = row.nullableString("html"),
                        type = type,
                        time = row.getLong("time").also { require(it >= 0) },
                        pinned = pinned == 1,
                    ),
                )
            }
        }
        return Restore(rows, capacity)
    }

    private fun JSONObject.nullableString(key: String) = if (isNull(key)) null else getString(key)

    private fun copyBounded(input: InputStream, output: OutputStream, limit: Long): Long {
        val buffer = ByteArray(16 * 1024)
        var count = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) return count
            count += read
            require(count <= limit)
            output.write(buffer, 0, read)
        }
    }

    internal fun snapshotDirectory(context: Context): File {
        val root = File(context.noBackupFilesDir.canonicalFile, "clipboard-restore-backups")
        check(root.canonicalFile == root)
        return root
    }

    fun clearSnapshots(context: Context) {
        val root = snapshotDirectory(context)
        if (root.exists()) check(root.deleteRecursively())
    }

    /** A private, coherent pre-import copy: the caller holds the clipboard mutex and a DB transaction. */
    fun snapshot(context: Context): File {
        val root = snapshotDirectory(context).also { check(it.isDirectory || it.mkdirs()) }
        val id = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
        val pending = File(root, ".tmp-$id").also { check(it.mkdir()) }
        try {
            val database = context.getDatabasePath("clipboard.db")
            val databaseDir = File(pending, "databases").also { check(it.mkdir()) }
            for (suffix in listOf("", "-wal", "-shm")) {
                val file = File(database.path + suffix)
                if (suffix.isEmpty() || file.exists()) file.copyTo(File(databaseDir, file.name))
            }
            return File(root, id).also { check(pending.renameTo(it)) }
        } finally {
            if (pending.exists()) pending.deleteRecursively()
        }
    }
}
