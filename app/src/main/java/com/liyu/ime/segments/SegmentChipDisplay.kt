/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.ime.segments

/** Display-only spacing. Input actions always use the token's untouched text. */
internal data class SegmentChipDisplay(
    val displayText: String,
    val boundaries: List<Boundary>,
) {
    data class Boundary(val sourceOffset: Int, val displayOffset: Int)

    companion object {
        fun from(source: String, splitPoints: List<Int>): SegmentChipDisplay {
            val boundaries = mutableListOf<Boundary>()
            val display = buildString {
                var start = 0
                splitPoints.distinct().sorted().filter { point ->
                    point > 0 && point < source.length &&
                        !(source[point - 1].isHighSurrogate() && source[point].isLowSurrogate())
                }.take(16).forEach { point ->
                    append(source, start, point)
                    boundaries.add(Boundary(point, length))
                    // Invisible even if a TextView implementation does not draw the span.
                    // No original glyph is replaced, including emoji ZWJ/VS16 clusters.
                    append('\u200B')
                    start = point
                }
                append(source, start, source.length)
            }
            return SegmentChipDisplay(display, boundaries)
        }
    }
}
