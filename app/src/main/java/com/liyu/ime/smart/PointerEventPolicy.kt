// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.view.MotionEvent

/** Retain the originating Android gesture clock when splitting pointer streams. */
internal object PointerEventPolicy {
    // Android may resample MOVE into the future; a real UP can have an earlier
    // timestamp. Ownership uses DOWN clocks, never the previous MOVE timestamp.
    fun belongsToGesture(start: Long, pointerStart: Long, downTime: Long, eventTime: Long): Boolean =
        start >= 0 && downTime == start && eventTime >= start && eventTime >= pointerStart

    fun releaseAction(flags: Int): Int =
        if (flags and MotionEvent.FLAG_CANCELED != 0) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
}
