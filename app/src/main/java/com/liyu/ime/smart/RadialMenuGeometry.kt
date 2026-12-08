// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import kotlin.math.atan2
import kotlin.math.abs
import kotlin.math.hypot

/** Actions are ordered visually from left to right. Coordinates are local pixels. */
class RadialMenuGeometry(private val density: Float, includeLunar: Boolean = true) {
    init { require(density > 0f && density.isFinite()) }
    val timeActions = if (includeLunar) TIME_ACTIONS else TIME_ACTIONS.take(5)
    val timeLabels = TIME_LABELS.take(timeActions.size)
    var isActive = false
        private set
    var originX = 0f
        private set
    var originY = 0f
        private set
    var gestureOriginX = 0f
        private set
    var gestureOriginY = 0f
        private set
    var slots: List<String> = DEFAULT_SLOTS
        private set
    var selectedIndex = -1
        private set
    var selectedAction: String? = null
        private set
    var timeArmed = false
        private set
    var timeFormatIndex = 0
        private set
    private var timeEntryX = 0f
    private var timeEntryY = 0f
    private var timeSlideX = 0f

    /** The painted center may move; direction and cancellation always use the original touch. */
    fun begin(
        x: Float,
        y: Float,
        actions: List<String> = DEFAULT_SLOTS,
        gestureOriginX: Float = x,
        gestureOriginY: Float = y,
    ) {
        require(x.isFinite() && y.isFinite() && gestureOriginX.isFinite() && gestureOriginY.isFinite())
        originX = x
        originY = y
        this.gestureOriginX = gestureOriginX
        this.gestureOriginY = gestureOriginY
        slots = actions.filter { it in SUPPORTED_ACTIONS }.distinct().take(MAX_SLOTS)
        selectedIndex = -1
        selectedAction = null
        timeArmed = false
        timeFormatIndex = 0
        isActive = slots.isNotEmpty()
    }

    fun hitTest(x: Float, y: Float): Int {
        if (!isActive || !x.isFinite() || !y.isFinite()) return -1
        val angle = selectionAngle(x, y, hypot(x - gestureOriginX, y - gestureOriginY) / density, ENTER_RADIUS_DP)
        return if (angle == null) -1 else sectorIndex(angle)
    }

    private val sectorWidth get() = 180.0 / slots.size

    private fun sectorIndex(angle: Double) = (angle / sectorWidth).toInt().coerceAtMost(slots.lastIndex)

    private fun selectionAngle(x: Float, y: Float, distanceDp: Float, minDistanceDp: Float): Double? {
        val dx = x - gestureOriginX
        val dy = y - gestureOriginY
        if (distanceDp < minDistanceDp || distanceDp > OUTER_RADIUS_DP || dy > 0f) return null
        if (dy == 0f) return if (dx < 0f) 0.0 else 180.0
        return 180.0 - Math.toDegrees(atan2(-dy.toDouble(), dx.toDouble()))
    }

    /** Time is a second-level horizontal carousel, not another radial sector. */
    fun update(x: Float, y: Float): Boolean {
        if (!isActive) return false
        if (!x.isFinite() || !y.isFinite()) { cancel(); return false }
        if (timeArmed) {
            if (hypot(x-gestureOriginX, y-gestureOriginY) < CANCEL_RADIUS_DP*density ||
                y > gestureOriginY + TIME_CANCEL_DISTANCE_DP * density) {
                timeArmed = false
                selectedIndex = -1
                selectedAction = null
                return false
            }
            val steps = ((x - timeSlideX) / (TIME_FORMAT_STEP_DP * density)).toInt()
            if (steps != 0) {
                timeSlideX += steps * TIME_FORMAT_STEP_DP * density
                val next = (timeFormatIndex + steps).coerceIn(timeActions.indices)
                if (next == timeFormatIndex) return false
                timeFormatIndex = next
                selectedAction = timeActions[timeFormatIndex]
                return true
            }
            return false
        }
        // Test before radial hit-testing: an upward drag must be allowed to leave
        // the clock sector to enter the separate date/time preview.
        val rise = timeEntryY - y
        if (selectedIndex >= 0 && slots[selectedIndex] == "time" &&
            rise >= SUBGESTURE_DISTANCE_DP * density && abs(x - timeEntryX) <= rise * .8f
        ) {
            timeArmed = true
            timeSlideX = x
            timeFormatIndex = 0
            selectedAction = timeActions[0]
            return true
        }
        val distanceDp = hypot(x - gestureOriginX, y - gestureOriginY) / density
        val angle = selectionAngle(x, y, distanceDp, if (selectedIndex < 0) ENTER_RADIUS_DP else CANCEL_RADIUS_DP)
        val next = angle?.let(::sectorIndex) ?: -1
        if (angle != null && selectedIndex >= 0 && next != selectedIndex) {
            // A selected slot keeps a little extra travel at both edges, like a detent.
            val margin = Math.toDegrees(atan2(DETENT_TRAVEL_DP, distanceDp.toDouble())).coerceIn(5.0, sectorWidth / 3)
            val left = selectedIndex * sectorWidth
            if (angle in (left - margin)..(left + sectorWidth + margin)) return false
        }
        val changed = next != selectedIndex
        if (changed) {
            selectedIndex = next
            selectedAction = slots.getOrNull(next)
            timeEntryX = x
            timeEntryY = y
        }
        return changed && next >= 0
    }

    fun release(x: Float, y: Float): String? {
        if (!isActive) return null
        update(x, y)
        val action = if (isActive && (timeArmed || selectedIndex >= 0)) selectedAction else null
        cancel()
        return action
    }

    fun cancel() {
        isActive = false
        selectedIndex = -1
        selectedAction = null
        timeArmed = false
    }

    companion object {
        // Direction selection is independent of the painted arcs and icons.
        const val ENTER_RADIUS_DP = 18f
        const val CANCEL_RADIUS_DP = 12f
        private const val DETENT_TRAVEL_DP = 6.0
        const val OUTER_RADIUS_DP = 120f
        const val MAX_SLOTS = 6
        const val SUBGESTURE_DISTANCE_DP = 24f
        const val TIME_FORMAT_STEP_DP = 36f
        const val TIME_CANCEL_DISTANCE_DP = 24f
        val DEFAULT_SLOTS = listOf("time", "traditional", "symbols", "clipboard", "settings")
        val SUPPORTED_ACTIONS = DEFAULT_SLOTS.toSet() + setOf("calculator", "quotes")
        val TIME_ACTIONS = listOf("chinese_date", "time", "weekday", "datetime", "date", "lunar_date", "lunar_datetime")
        val TIME_LABELS = listOf("中文日期", "时间", "星期", "日期时间", "日期", "农历日期", "农历时辰")
    }
}

