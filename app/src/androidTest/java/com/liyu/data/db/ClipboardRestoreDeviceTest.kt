/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.data.db

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.BuildConfig
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ClipboardRestoreDeviceTest {
    @Test
    fun clearAllRemovesSnapshotsAndRetainingPinnedLeavesThemAvailable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(
            "Use an isolated debug install to test clearing all history",
            BuildConfig.DEBUG && context.packageName != "com.liyu.ime" &&
                InstrumentationRegistry.getArguments().getString("clipboardFixturePackage") == context.packageName,
        )
        check(ClipboardHelper.historySnapshot().isEmpty())
        val dir = File(context.cacheDir, "restore-clear-test-${UUID.randomUUID()}").apply { check(mkdir()) }
        val snapshots = ClipboardRestoreBundle.snapshotDirectory(context)
        val marker = "SyntheticRestoreSnapshot-${UUID.randomUUID()}"
        val pref = AppPrefs.defaultInstance().clipboard.clipboardLimit
        val previousLimit = pref.getValue()
        val hadLimit = pref.sharedPreferences.contains(pref.key)
        val before = JSONObject().put("pinned", 1).put("type", 0).put("time", 1L).put("text", marker)
        val later = JSONObject().put("pinned", 0).put("type", 0).put("time", 2L).put("text", "$marker donor")
        try {
            assertEquals(1, ClipboardHelper.restoreHistory(bundle(dir, "before", listOf(before))).added)
            assertEquals(1, ClipboardHelper.restoreHistory(bundle(dir, "later", listOf(later))).added)
            assertTrue(snapshots.listFiles().orEmpty().any { snapshot ->
                File(snapshot, "databases").listFiles().orEmpty().any { file ->
                    file.isFile && file.readBytes().toString(Charsets.ISO_8859_1).contains(marker)
                }
            })

            ClipboardHelper.deleteAll(skipPinned = true)
            assertEquals(listOf(marker), ClipboardHelper.historySnapshot().map { it.text })
            assertTrue(snapshots.isDirectory)

            ClipboardHelper.deleteAll(skipPinned = false)
            assertTrue(ClipboardHelper.historySnapshot().isEmpty())
            assertTrue(!snapshots.exists())
            ClipboardHelper.deleteAll(skipPinned = false)
            assertTrue(!snapshots.exists())
        } finally {
            ClipboardHelper.deleteAll(skipPinned = false)
            val editor = pref.sharedPreferences.edit()
            if (hadLimit) editor.putInt(pref.key, previousLimit) else editor.remove(pref.key)
            editor.commit()
            dir.deleteRecursively()
        }
    }

    @Test
    fun mergePreservesCurrentRowsAndPinsAndSkipsLegacyImageRows() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "restore-test-${UUID.randomUUID()}").apply { check(mkdir()) }
        val marker = UUID.randomUUID().toString()
        val existing = ClipboardHelper.historySnapshot()
        val pref = AppPrefs.defaultInstance().clipboard.clipboardLimit
        val startingLimit = pref.getValue()
        val hadLimit = pref.sharedPreferences.contains(pref.key)
        val existingText = "$marker current  空格💾\n"
        val donorText = "$marker donor"
        val old = JSONObject().put("pinned", 0).put("type", 0).put("time", 1L).put("text", existingText)
        val donor = JSONObject().put("pinned", 1).put("type", 1).put("time", 2L).put("text", donorText)
            .put("html", "<b>$donorText</b>")
        // A backup written before image history was removed: its image row and bytes are ignored.
        val legacyImage = JSONObject().put("pinned", 1).put("type", 2).put("time", 3L)
            .put("imagePath", "${"0".repeat(64)}.png").put("imageHash", "0".repeat(64))
        val legacyBytes = byteArrayOf(1, 2, 3)
        try {
            val current = bundle(dir, "current", listOf(old))
            assertEquals(1, ClipboardHelper.restoreHistory(current).added)
            val before = ClipboardHelper.historySnapshot()
            val source = bundle(dir, "donor", listOf(old, donor, legacyImage), "images/${"0".repeat(64)}.png" to legacyBytes)
            val merged = ClipboardHelper.restoreHistory(source)
            assertEquals(before.size, merged.before)
            assertEquals(1, merged.added)
            assertEquals(before.size + 1, merged.total)
            assertTrue(merged.capacity >= 100)
            val after = ClipboardHelper.historySnapshot()
            assertTrue(after.containsAll(before))
            assertTrue(after.any { it.text == donorText && it.html == "<b>$donorText</b>" && it.pinned && it.time == 2L })
            // The legacy image row must not reappear.
            assertEquals(0, after.count { it.type == DatabaseBean.BeanType.IMAGE })
            assertEquals(0, ClipboardHelper.restoreHistory(source).added)
            assertEquals(after, ClipboardHelper.historySnapshot())

            val unexpected = bundle(dir, "unexpected", listOf(donor), "notes/readme.txt" to byteArrayOf(0))
            assertTrue(runCatching { ClipboardHelper.restoreHistory(unexpected) }.isFailure)
            assertEquals(after, ClipboardHelper.historySnapshot())
            assertEquals(merged.capacity, pref.getValue())
        } finally {
            ClipboardHelper.deleteMany(ClipboardHelper.historySnapshot()
                .filter { it.text == existingText || it.text == donorText }
                .map { it.id })
            val editor = pref.sharedPreferences.edit()
            if (hadLimit) editor.putInt(pref.key, startingLimit) else editor.remove(pref.key)
            editor.commit()
            dir.deleteRecursively()
        }
        assertEquals(existing, ClipboardHelper.historySnapshot())
    }

    private fun bundle(dir: File, name: String, rows: List<JSONObject>, extra: Pair<String, ByteArray>? = null): Uri {
        val file = File(dir, "$name.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            val manifest = JSONObject().put("format", 1).put("minUnpinnedCapacity", 100).put("rows", JSONArray(rows))
            zip.putNextEntry(ZipEntry("clipboard.json"))
            zip.write(manifest.toString().toByteArray())
            zip.closeEntry()
            extra?.let { (filename, data) ->
                zip.putNextEntry(ZipEntry(filename))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return Uri.fromFile(file)
    }
}
