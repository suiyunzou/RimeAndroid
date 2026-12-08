/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.candidates

import android.view.MotionEvent

/**
 * Keeps a tap that lands on the strip's bottom edge from typing the key directly
 * under it.
 *
 * The compact candidate strip and the keyboard touch with no gap between them
 * (measured on device: the strip's last row is at y = keyboardTop - 1 and the `q`
 * row starts at y = keyboardTop + 1). A finger aiming at the lower half of the
 * first candidate therefore types `q` on a one-pixel miss instead of picking the
 * candidate. The guard swallows such a gesture: nothing is committed and no key
 * is pressed, so the user can simply tap again.
 *
 * Coordinates are the strip's parent space, the same space [barBottom] uses.
 */
class CandidateEdgeGuard(private val bandPx: Float) {
    private var swallowing = false

    val isSwallowing: Boolean get() = swallowing

    /**
     * @param action masked action of the touch event.
     * @param y touch y in the parent space of the candidate strip.
     * @param barBottom bottom edge of the candidate strip, or 0 when it is not laid out.
     * @param candidatesShown whether the strip currently shows tappable candidates.
     * @return true when the event must be dropped instead of reaching a key.
     */
    fun onTouch(
        action: Int,
        y: Float,
        barBottom: Int,
        candidatesShown: Boolean,
    ): Boolean {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                swallowing = candidatesShown &&
                    barBottom > 0 &&
                    y >= barBottom &&
                    y < barBottom + bandPx
                return swallowing
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val swallow = swallowing
                swallowing = false
                return swallow
            }

            else -> return swallowing
        }
    }
}
