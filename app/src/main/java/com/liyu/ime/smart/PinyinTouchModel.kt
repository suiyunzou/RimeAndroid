// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.ln

internal data class PinyinTouchKey(
    val code: Int,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val valid: Boolean get() = left.isFinite() && top.isFinite() &&
        width.isFinite() && height.isFinite() && width > 0f && height > 0f
    val logArea: Float = ln(width) + ln(height)

    fun offsetX(x: Float): Float = (x - left) / width - 0.5f
    fun offsetY(y: Float): Float = (y - top) / height - 0.5f
}

internal class PinyinTouchLayout(
    val keys: List<PinyinTouchKey>,
    orientation: Int,
    layoutMode: String,
) {
    private val keysByCode = keys.filter(PinyinTouchKey::valid).associateBy(PinyinTouchKey::code)
    private val rows = keysByCode.values.map(PinyinTouchKey::top).distinct().sorted()
    val rowCount: Int get() = rows.size

    // A change to visible key placement or orientation selects its own calibration.
    val id: String = MessageDigest.getInstance("SHA-256").digest(buildString {
        append(orientation).append('/').append(layoutMode)
        for (key in keysByCode.values.sortedBy(PinyinTouchKey::code)) {
            append(';').append(key.code).append(',').append(key.left).append(',').append(key.top)
                .append(',').append(key.width).append(',').append(key.height)
        }
    }.encodeToByteArray()).toHexString()

    fun key(code: Int): PinyinTouchKey? = keysByCode[code]

    fun row(key: PinyinTouchKey): Int = rows.indexOf(key.top)

    fun sample(code: Int, x: Float, y: Float): PinyinTouchSample? {
        val key = key(code) ?: return null
        val dx = key.offsetX(x)
        val dy = key.offsetY(y)
        // Include crossing the key boundary, with a limit for slips well away from the target.
        if (!(abs(dx) <= 1f && abs(dy) <= 1f)) return null
        return PinyinTouchSample(row(key), dx, dy)
    }
}

internal data class PinyinTouchSample(val row: Int, val x: Float, val y: Float)

internal data class PinyinTouchOffset(val x: Float, val y: Float, val samples: Int)

internal class PinyinTouchAccumulator(rowCount: Int) {
    private val counts = IntArray(rowCount)
    private val xSums = FloatArray(rowCount)
    private val ySums = FloatArray(rowCount)

    fun add(sample: PinyinTouchSample) {
        counts[sample.row]++
        xSums[sample.row] += sample.x.coerceIn(-SAMPLE_LIMIT, SAMPLE_LIMIT)
        ySums[sample.row] += sample.y.coerceIn(-SAMPLE_LIMIT, SAMPLE_LIMIT)
    }

    fun offsets(): List<PinyinTouchOffset> = counts.indices.map { row ->
        val count = counts[row]
        val weight = count + DEFAULT_CENTER_WEIGHT
        PinyinTouchOffset(
            (xSums[row] / weight).coerceIn(-OFFSET_LIMIT, OFFSET_LIMIT),
            (ySums[row] / weight).coerceIn(-OFFSET_LIMIT, OFFSET_LIMIT),
            count,
        )
    }

    companion object {
        const val OFFSET_LIMIT = 0.2f
        private const val SAMPLE_LIMIT = 0.75f
        private const val DEFAULT_CENTER_WEIGHT = 8
    }
}

internal object PinyinTouchModel {
    // Shared diagonal covariance in units of key width and height, with equal key priors.
    private const val AXIS_SIGMA = 0.32f
    private const val INVERSE_TWO_VARIANCE = 1f / (2f * AXIS_SIGMA * AXIS_SIGMA)
    private val maxLogGap = -ln(0.60f)
    // favor at which the evidence saturates: ≈ 55:1 odds, i.e. |offset| ≈ 0.91 key
    // widths.  Only matters for how much one letter is worth, never for whether it
    // is emitted at all.
    private const val FAVOR_FULL = 4.0f

    fun allowsAlternate(
        layout: PinyinTouchLayout,
        offsets: List<PinyinTouchOffset>?,
        primary: Int,
        alternate: Int,
        x: Float,
        y: Float,
    ): Boolean {
        if (primary == alternate || !x.isFinite() || !y.isFinite()) return false
        val primaryKey = layout.key(primary) ?: return false
        val alternateKey = layout.key(alternate) ?: return false
        val primaryDistance = squaredDistance(layout, offsets, primaryKey, x, y)
        val alternateDistance = squaredDistance(layout, offsets, alternateKey, x, y)
        val gap = (alternateDistance - primaryDistance) * INVERSE_TWO_VARIANCE + alternateKey.logArea - primaryKey.logArea
        return gap <= maxLogGap
    }

    /**
     * 逐字母证据：0 = 不发；1..100 = 一个修复点的百分之一。
     *
     * 复用 [allowsAlternate] 的同一个似然比 `favor = (priDist − altDist) / 2σ²`，所以
     * 门控与代价不会各说一套。发射阈值是 `favor ≥ 0`（手指跨过键边界），不是
     * `allowsAlternate` 的 −maxLogGap：旧数据里 0.47–0.48 键宽的三次「按对的其实是原键」
     * 恰好都落在那个更松的边界内，而 0.49/0.50 的两次都是真的邻键。
     *
     * 跨行共享边（`q↔a`、`a↔z`）两个假设落在不同排，行校准偏移不再抵消，差值最大
     * 0.4 键宽、折合 favor 约 3.9 nats，足以决定发不发；这里统一取 primary 那一排的
     * 偏移（design §6.2 的 a 方案），只让校准平移阈值，不让它翻转结论。
     */
    fun evidence(
        layout: PinyinTouchLayout,
        offsets: List<PinyinTouchOffset>?,
        primary: Int,
        alternate: Int,
        x: Float,
        y: Float,
    ): Int {
        if (primary == alternate || !x.isFinite() || !y.isFinite()) return 0
        val primaryKey = layout.key(primary) ?: return 0
        val alternateKey = layout.key(alternate) ?: return 0
        val row = layout.row(primaryKey)
        val favor = (squaredDistance(layout, offsets, primaryKey, x, y, row) -
            squaredDistance(layout, offsets, alternateKey, x, y, row)) * INVERSE_TWO_VARIANCE
        if (favor < 0f) return 0
        return (1 + 99 * (favor / FAVOR_FULL)).toInt().coerceIn(1, 100)
    }

    private fun squaredDistance(
        layout: PinyinTouchLayout,
        offsets: List<PinyinTouchOffset>?,
        key: PinyinTouchKey,
        x: Float,
        y: Float,
        row: Int = layout.row(key),
    ): Float {
        val offset = offsets?.getOrNull(row)
        val dx = key.offsetX(x) - (offset?.x ?: 0f)
        val dy = key.offsetY(y) - (offset?.y ?: 0f)
        return dx * dx + dy * dy
    }
}
