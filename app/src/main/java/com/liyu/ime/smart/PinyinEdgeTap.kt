// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import kotlin.math.abs

/** The hit rectangle used to decide which key owns a tap. */
internal data class PinyinEdgeTap(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    private fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom

    fun nearEdge(x: Float, y: Float, inset: Float): Boolean =
        contains(x, y) && minOf(x - left, right - x, y - top, bottom - y) <= inset

    fun sharesTapEdge(neighbor: PinyinEdgeTap, downX: Float, downY: Float, upX: Float, upY: Float, inset: Float): Boolean {
        if (!contains(downX, downY) || !contains(upX, upY)) return false

        val sharedX = when {
            right == neighbor.left -> right
            left == neighbor.right -> left
            else -> null
        }
        if (sharedX != null && onSharedSide(
                downX, downY, upX, upY, sharedX, maxOf(top, neighbor.top), minOf(bottom, neighbor.bottom), inset,
            )
        ) return true

        val sharedY = when {
            bottom == neighbor.top -> bottom
            top == neighbor.bottom -> top
            else -> null
        }
        return sharedY != null && onSharedSide(
            downY, downX, upY, upX, sharedY, maxOf(left, neighbor.left), minOf(right, neighbor.right), inset,
        )
    }

    private fun onSharedSide(
        down: Float,
        downParallel: Float,
        up: Float,
        upParallel: Float,
        side: Int,
        overlapStart: Int,
        overlapEnd: Int,
        inset: Float,
    ): Boolean {
        // Keep corners out of the evidence because two adjacent rows may overlap there.
        val safeStart = overlapStart + inset
        val safeEnd = overlapEnd - inset
        return abs(down - side) <= inset && abs(up - side) <= inset &&
            downParallel >= safeStart && downParallel < safeEnd && upParallel >= safeStart && upParallel < safeEnd
    }
}
