// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.liyu.ime.smart.PointerEventPolicy
import kotlin.math.abs

/** A rejected candidate path cannot be revived by a later UP or reused pointer. */
internal class CandidateTouchPath(private val slop: Float) {
    var pointerId = -1
        private set
    private var downTime = -1L
    private var pointerDownTime = -1L
    private var downX = 0f
    private var downY = 0f

    fun begin(id: Int, start: Long, time: Long, x: Float, y: Float): Boolean {
        finish()
        if (id < 0 || start < 0 || time < start || !x.isFinite() || !y.isFinite()) return false
        pointerId = id
        downTime = start
        pointerDownTime = time
        downX = x
        downY = y
        return true
    }

    fun owns(start: Long, time: Long): Boolean = pointerId >= 0 &&
        PointerEventPolicy.belongsToGesture(downTime, pointerDownTime, start, time)

    fun sample(time: Long, x: Float, y: Float): Boolean {
        if (pointerId < 0 || time < pointerDownTime || !x.isFinite() || !y.isFinite() ||
            abs(x - downX) > slop || abs(y - downY) > slop) {
            finish()
            return false
        }
        return true
    }

    fun finish() { pointerId = -1 }
}
