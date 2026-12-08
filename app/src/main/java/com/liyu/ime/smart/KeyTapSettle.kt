// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * Pure decision for "this press is still a plain tap on its original key".
 *
 * The touch controller uses it in two places:
 * - a second thumb presses down while the first thumb is still held: the first
 *   letter must be committed first even when it rolled a few pixels;
 * - the first thumb lifts after rolling past the flick distance without ever
 *   producing a flick: the key must not be silently dropped.
 *
 * A detected flick, a long press, or a press that left its key face is not a
 * tap and keeps the existing gesture behavior.
 */
internal object KeyTapSettle {
    fun isInsideKey(
        x: Float,
        y: Float,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
    ): Boolean = x >= left && x < right && y >= top && y < bottom

    /** A quick thumb roll may retain the original key only within touch slop. */
    fun canRetainQuickTap(
        durationMs: Long,
        x: Float,
        y: Float,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
        slop: Float,
    ): Boolean = durationMs in 0L until 220L && slop.isFinite() && slop >= 0f &&
        isInsideKey(x, y, left - slop, right + slop, top - slop, bottom + slop)

    /** A path that left its key must not become a tap when the finger returns. */
    fun retainEligibility(
        previouslyEligible: Boolean,
        durationMs: Long,
        x: Float,
        y: Float,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
        slop: Float,
    ): Boolean = previouslyEligible && durationMs >= 0 && x.isFinite() && y.isFinite() &&
        (isInsideKey(x, y, left, right, top, bottom) ||
            canRetainQuickTap(durationMs, x, y, left, right, top, bottom, slop))

    fun canSettle(
        state: KeyFlickGesture.State,
        pendingFlick: KeyFlickGesture.Action,
        insideHeldKey: Boolean,
    ): Boolean = state == KeyFlickGesture.State.DOWN &&
        pendingFlick == KeyFlickGesture.Action.NONE &&
        insideHeldKey
}
