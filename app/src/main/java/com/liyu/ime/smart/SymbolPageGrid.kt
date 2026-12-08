// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * Cell order of the extended symbol panel.
 *
 * The panel is a four-row horizontal grid, and a horizontal [androidx.recyclerview.widget.GridLayoutManager]
 * fills each column top to bottom before moving right. Laid out naively a page therefore reads
 * down four times before moving on, which is not how anyone scans a symbol table. [block]
 * transposes each screenful so it reads left to right, and gives every page a whole number of
 * columns so the next page starts on a column edge instead of in the middle of one.
 */
internal object SymbolPageGrid {
    /** Rows of the panel; also the grid's span count. */
    const val ROWS = 4

    /** How many cells of [cellWidth] fit in [available] px, never fewer than one. */
    fun columns(available: Int, cellWidth: Int): Int =
        if (cellWidth <= 0) 1 else (available / cellWidth).coerceAtLeast(1)

    /**
     * One page cut into screenfuls, each in adapter order. Positions the grid leaves unused are
     * `null` so the caller can append them as blank, non-clickable cells.
     *
     * A screenful holds [columns] × [ROWS] symbols read by row; a short last screenful occupies
     * only the columns it needs, which still lets the next page start on a column edge.
     */
    fun screens(symbols: List<String>, columns: Int): List<List<String?>> {
        if (columns <= 0 || symbols.isEmpty()) return emptyList()
        return symbols.chunked(columns * ROWS).map { screenful ->
            val columnsUsed = minOf(columns, screenful.size)
            List(columnsUsed * ROWS) { position ->
                screenful.getOrNull((position % ROWS) * columns + position / ROWS)
            }
        }
    }

    /** [screens] flattened into the adapter's own position order. */
    fun block(symbols: List<String>, columns: Int): List<String?> =
        screens(symbols, columns).flatten()
}
