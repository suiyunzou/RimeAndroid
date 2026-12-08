// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import androidx.annotation.Keep
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Symbol catalogue loaded from `assets/symbols/symbol-catalog-android.min.json`.
 *
 * The asset is a compact form of the reference production catalogue: 12 families, 99 groups
 * and 6,280 entries, where entries live once in a flat pool and groups store only indices.
 * That is 103,415 B against 3.59 MB of source JSON, so the panel can ship the full inventory
 * without a per-entry Kotlin literal.
 *
 * Loading is lazy and thread-safe. The first [groups] access parses the JSON, applies the
 * glyph filter and caches the result. Later access reads a volatile field.
 *
 * Glyphs are filtered per code point. Checking a whole cluster with [Paint.hasGlyph] is
 * unreliable across Android versions, and joining controls (ZWJ, variation selectors) never
 * have a glyph of their own, so testing them directly would drop every composed emoji.
 *
 * The filter may only hide single entries. A group it would empty is restored unfiltered, and
 * a family whose every group had to be restored is counted in [FilterReport.restoredFamilies],
 * so a thin symbol font can never remove 标点/数字/数学 from the panel.
 */
@Keep
object ReferenceSymbolCatalogLazy {
    private const val TAG = "SymbolCatalogLazy"
    private const val ASSET = "symbols/symbol-catalog-android.min.json"

    /** Joining controls carry no glyph of their own and must not be tested. */
    private const val ZWJ = 0x200D
    private const val VS16 = 0xFE0F
    private const val VS15 = 0xFE0E
    private const val KEYCAP = 0x20E3

    data class SymbolItem(
        val display: String,
        val commit: String = display,
        val isPair: Boolean = false,
        val closing: String? = null,
    )

    data class Page(
        val id: String,
        val label: String,
        val items: List<SymbolItem>,
        val shortLabel: String = "",
    ) {
        val symbols: List<String> get() = items.map { it.display }
    }

    data class Group(val id: String, val label: String, val example: String, val pages: List<Page>)

    data class FilterReport(
        val checked: Int,
        val droppedByGlyph: Int,
        val droppedSample: List<String>,
        val elapsedMs: Long,
        val source: String,
        /** Groups the glyph filter would have emptied and that were restored unfiltered. */
        val restoredGroups: Int = 0,
        /** Families whose every group had to be restored; they would otherwise vanish. */
        val restoredFamilies: Int = 0,
    )

    @Volatile private var loaded: List<Group>? = null
    @Volatile private var report: FilterReport? = null
    private val lock = Any()

    val groups: List<Group>
        get() = loaded ?: synchronized(lock) { loaded ?: load().also { loaded = it } }

    /** Result of the first load, or null before it happens. For the diagnostics screen. */
    fun filterReport(): FilterReport? = report

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Parses and indexes the shipped catalogue. Returns the families that survive filtering.
     * The glyph predicate is injected so this can run on a plain JVM in tests.
     */
    internal fun parse(raw: String, canRender: (String) -> Boolean = { true }): List<Group> {
        val root = json.parseToJsonElement(raw).jsonObject
        val pool = root["items"]!!.jsonArray
        val families = root["families"]!!.jsonArray

        // Decode the pool once, then reference entries by index. `items` keeps every entry and
        // `renderable` only marks the ones the font can draw, so a group the device cannot draw
        // can still be restored instead of disappearing.
        val items = arrayOfNulls<SymbolItem>(pool.size)
        val renderable = BooleanArray(pool.size)
        var dropped = 0
        val droppedSample = ArrayList<String>()
        for (i in pool.indices) {
            val entry = pool[i].jsonArray
            val display = entry[0].jsonPrimitive.content
            items[i] = if (entry.size > 1 && entry[1].jsonPrimitive.content == "1") {
                SymbolItem(display, display, isPair = true, closing = entry[2].jsonPrimitive.content)
            } else {
                SymbolItem(display)
            }
            if (canRender(display)) {
                renderable[i] = true
            } else {
                dropped++
                if (droppedSample.size < 24) droppedSample.add(display)
            }
        }

        var restoredGroups = 0
        var restoredFamilies = 0
        val result = ArrayList<Group>(families.size)
        for (familyEl in families) {
            val family = familyEl.jsonObject
            val groupsJson = family["g"]!!.jsonArray
            val pages = ArrayList<Page>(groupsJson.size)
            var restoredInFamily = 0
            for (grpEl in groupsJson) {
                val grp = grpEl.jsonObject
                val id = grp["id"]!!.jsonPrimitive.content
                val label = grp["t"]!!.jsonPrimitive.content
                val indices = grp["i"]!!.jsonArray
                val pageItems = ArrayList<SymbolItem>(indices.size)
                for (indexEl in indices) {
                    val idx = indexEl.jsonPrimitive.content.toInt()
                    if (renderable[idx]) items[idx]?.let(pageItems::add)
                }
                // The glyph predicate is a hint, not an authority: font fallback, a thin
                // symbol font, or a device that reports no glyph for a whole block must not
                // make a whole group (数学/标点/数字 …) disappear from the panel. Restoring the
                // group unfiltered is the difference between "some tofu" and "no such category".
                if (pageItems.isEmpty() && indices.isNotEmpty()) {
                    restoredInFamily++
                    for (indexEl in indices) {
                        items[indexEl.jsonPrimitive.content.toInt()]?.let(pageItems::add)
                    }
                }
                if (pageItems.isEmpty()) continue
                val short = grp["st"]?.jsonPrimitive?.content ?: label
                pages.add(Page(id, label, pageItems, short))
            }
            // A family's own name marks its canonical page: 标点 has to open on 标点, not on
            // the typesetting signs (☑ ⌘ ⌥ ␣) the reference catalogue happens to list first.
            if (pages.size > 1) {
                val familyLabel = family["t"]!!.jsonPrimitive.content
                val canonical = pages.indexOfFirst { it.label == familyLabel }
                if (canonical > 0) pages.add(0, pages.removeAt(canonical))
            }
            // A family only survives the filter when at least one group survived. Every group
            // is restored above, so this can only be zero when the asset itself has no entries.
            if (pages.isEmpty()) continue
            if (restoredInFamily > 0 && restoredInFamily == groupsJson.size) restoredFamilies++
            restoredGroups += restoredInFamily
            result.add(
                Group(
                    family["id"]!!.jsonPrimitive.content,
                    family["t"]!!.jsonPrimitive.content,
                    family["e"]?.jsonPrimitive?.content ?: "",
                    pages,
                ),
            )
        }
        report = FilterReport(
            checked = pool.size,
            droppedByGlyph = dropped,
            droppedSample = droppedSample,
            elapsedMs = 0L,
            source = ASSET,
            restoredGroups = restoredGroups,
            restoredFamilies = restoredFamilies,
        )
        return result
    }

    private fun load(): List<Group> {
        val started = System.nanoTime()
        val context = TrimeAppContextHolder.context() ?: return emptyList()
        val raw = runCatching {
            context.assets.open(ASSET).bufferedReader().use { it.readText() }
        }.getOrElse {
            Log.w(TAG, "symbol catalogue asset missing: $ASSET", it)
            return emptyList()
        }
        val checker = GlyphChecker(context)
        // An all-empty catalogue would hide the whole panel; fall back to no filtering.
        var filtered = runCatching { parse(raw, checker::canRender) }.getOrElse {
            Log.w(TAG, "parsing with glyph filter failed, retrying unfiltered", it)
            runCatching { parse(raw) }.getOrElse { emptyList() }
        }
        if (filtered.isEmpty()) {
            Log.w(TAG, "glyph filter left no family at all, retrying unfiltered")
            filtered = runCatching { parse(raw) }.getOrElse { emptyList() }
        }
        val elapsed = (System.nanoTime() - started) / 1_000_000
        report = report?.copy(elapsedMs = elapsed)
        val restored = (report?.restoredGroups ?: 0) + (report?.restoredFamilies ?: 0)
        if (restored > 0) {
            Log.w(
                TAG,
                "glyph filter relaxed: restoredGroups=${report?.restoredGroups} " +
                    "restoredFamilies=${report?.restoredFamilies} " +
                    "sample=${report?.droppedSample?.take(8)}",
            )
        }
        Log.i(
            TAG,
            "loaded groups=${filtered.size} checked=${report?.checked} " +
                "dropped=${report?.droppedByGlyph} restoredGroups=${report?.restoredGroups} " +
                "restoredFamilies=${report?.restoredFamilies} elapsedMs=$elapsed",
        )
        return filtered
    }

    /** Per-code-point glyph availability with a code-point cache. */
    private class GlyphChecker(context: Context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textSize = 48f
        }
        private val cache = HashMap<Int, Boolean>()

        fun canRender(value: String): Boolean {
            var i = 0
            var sawDrawable = false
            while (i < value.length) {
                val cp = value.codePointAt(i)
                val n = Character.charCount(cp)
                i += n
                when (cp) {
                    ZWJ, VS16, VS15 -> continue
                    KEYCAP -> {
                        sawDrawable = true
                        continue
                    }
                }
                val ok = cache.getOrPut(cp) {
                    runCatching { paint.hasGlyph(String(Character.toChars(cp))) }
                        .getOrDefault(true)
                }
                if (!ok) return false
                sawDrawable = true
            }
            return sawDrawable
        }
    }
}

/** Indirection so the catalogue does not depend on the application class directly. */
internal object TrimeAppContextHolder {
    @Volatile private var ref: Context? = null
    fun attach(context: Context) {
        ref = context.applicationContext
    }
    fun context(): Context? = ref
}
