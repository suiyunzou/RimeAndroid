// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs the symbol catalogue against the real device font chain.
 *
 * This answers the one question a desktop check cannot: how many of the 6,280 entries
 * this device can actually draw. [Paint.hasGlyph] consults the platform fallback chain,
 * so the number here is the number the user sees.
 */
@RunWith(AndroidJUnit4::class)
class SymbolCatalogDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun catalogueLoadsFromAssetWithFullEntryCount() {
        val started = System.nanoTime()
        val groups = ReferenceSymbolCatalogLazy.groups
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        val pages = groups.sumOf { it.pages.size }
        val entries = groups.sumOf { g -> g.pages.sumOf { it.items.size } }
        val pairs = groups.flatMap { g -> g.pages }.flatMap { p -> p.items }.count { it.isPair }

        val report = ReferenceSymbolCatalogLazy.filterReport()
        Log.i(
            "SymbolCatalogDeviceTest",
            "groups=${groups.size} pages=$pages entries=$entries pairs=$pairs " +
                "elapsedMs=$elapsedMs checked=${report?.checked} dropped=${report?.droppedByGlyph} " +
                "sample=${report?.droppedSample}",
        )

        // Families can be dropped when a whole one is unrenderable, but the core set must stay.
        assertTrue("expected some families, got ${groups.size}", groups.size >= 10)
        assertTrue("expected a large page count, got $pages", pages >= 80)
        assertTrue("expected most of 6280 entries, got $entries", entries >= 5000)
        assertEquals("pair entries must survive", 22, pairs)

        // Write the measurement where the harness can pull it.
        writeReport(groups, pages, entries, pairs, elapsedMs)
    }

    @Test
    fun glyphCoverageOnThisDevice() {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textSize = 48f
        }
        val raw = context.assets.open("symbols/symbol-catalog-android.min.json")
            .bufferedReader().use { it.readText() }

        // Collect every distinct code point the catalogue references.
        val codePoints = sortedSetOf<Int>()
        val perEntry = mutableListOf<String>()
        for (token in raw.split('"')) {
            if (token.isEmpty()) continue
            perEntry.add(token)
            for (cp in token.codePoints().toArray()) codePoints.add(cp)
        }

        // Entries that fail: any non-joining code point the device cannot draw.
        val joining = setOf(0x200D, 0xFE0F, 0xFE0E)
        val missingCodePoints = codePoints.filter { cp ->
            cp !in joining && !runCatching { paint.hasGlyph(String(Character.toChars(cp))) }
                .getOrDefault(true)
        }

        Log.i(
            "SymbolCatalogDeviceTest",
            "distinctCodePoints=${codePoints.size} missingCodePoints=${missingCodePoints.size} " +
                "first16=${missingCodePoints.take(16).map { "U+%04X".format(it) }}",
        )

        writeSimple(
            "glyph-coverage.json",
            """
            {
              "distinctCodePoints": ${codePoints.size},
              "missingCodePoints": ${missingCodePoints.size},
              "missingRatePercent": ${"%.4f".format(100.0 * missingCodePoints.size / codePoints.size)},
              "missingList": [${missingCodePoints.joinToString(",") { "\\\"U+%04X\\\"".format(it) }}],
              "font": "Typeface.DEFAULT",
              "device": "${android.os.Build.MODEL}",
              "sdk": ${android.os.Build.VERSION.SDK_INT}
            }
            """.trimIndent(),
        )

        // The device must render the overwhelming majority of the reference inventory.
        assertTrue(
            "missing ${missingCodePoints.size}/${codePoints.size} code points is too many",
            missingCodePoints.size * 100 < codePoints.size * 10,
        )
    }

    private fun writeReport(
        groups: List<ReferenceSymbolCatalogLazy.Group>,
        pages: Int,
        entries: Int,
        pairs: Int,
        elapsedMs: Long,
    ) {
        val report = ReferenceSymbolCatalogLazy.filterReport()
        val perFamily = groups.joinToString(",\n    ") { g ->
            """{"id":"${g.id}","pages":${g.pages.size},"entries":${g.pages.sumOf { it.items.size }}}"""
        }
        writeSimple(
            "symbol-catalog.json",
            """
            {
              "families": ${groups.size},
              "pages": $pages,
              "entries": $entries,
              "pairs": $pairs,
              "loadElapsedMs": $elapsedMs,
              "checked": ${report?.checked ?: -1},
              "droppedByGlyph": ${report?.droppedByGlyph ?: -1},
              "droppedSample": [${report?.droppedSample?.joinToString(",") { "\"$it\"" } ?: ""}],
              "device": "${android.os.Build.MODEL}",
              "sdk": ${android.os.Build.VERSION.SDK_INT},
              "perFamily": [
                $perFamily
              ]
            }
            """.trimIndent(),
        )
    }

    private fun writeSimple(name: String, content: String) {
        // The app's own external files dir is readable by adb without extra permissions.
        val dir = context.getExternalFilesDir("bench") ?: File(context.filesDir, "bench")
        dir.mkdirs()
        File(dir, name).writeText(content)
        Log.i("SymbolCatalogDeviceTest", "wrote ${File(dir, name).absolutePath}")
    }
}
