// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.keyboard

/**
 * 连删节拍。两件事：
 *
 * 1. [intervalMillis]：从慢到快缓入到用户配置的间隔（原有行为）；
 * 2. [nextTarget]/[waitMillis]：按「计划时刻」而不是「协程醒来时刻」推进。
 *
 * 旧实现每拍都 `delay(interval)`，也就是从「实际醒来」那一刻重新计时。⌫ 键的 DOWN 被
 * 系统边缘防误触扣住 100ms+ 时，连续删除的每一拍都会被主线程的晚醒拖长，用户看到的是
 * 「按住退格不动」——这是丢拍（节拍被拉长），不是丢字。改成锚定计划时刻后，晚醒的一拍
 * 会立刻补发，节奏按真实时间保持；落后超过 [MAX_CATCH_UP] 拍时直接对齐回当前时间，
 * 避免一次长卡顿后连续删掉一大片。
 */
internal object BackspaceRepeat {
    /** 单次卡顿最多补发的拍数。 */
    const val MAX_CATCH_UP = 4

    /** 单拍间隔的下限：再快就不是「按住删」而是「一次删一片」了。 */
    const val MIN_INTERVAL_MS = 10L

    /** 距离满提速后锁定到最快速；更远也按它算。 */
    const val FULL_TRAVEL_DP = 96f

    /** 最快速占用户配置间隔的比例。用户设置越慢，能从距离里榨出的余量越大。 */
    private const val FASTEST_SHARE = 0.35f

    /** Ease into repeated deletion; the user's configured interval is the final speed. */
    fun intervalMillis(baseInterval: Int, repeatingForMillis: Long): Long {
        val remaining = (1200L - repeatingForMillis.coerceIn(0L, 1200L))
        return baseInterval.coerceIn(10, 100) + 70L * remaining / 1200L
    }

    /**
     * 在 [intervalMillis] 的缓入结果上按手指左移距离压缩节拍：滑得越远删得越快，滑回起点
     * 立刻回到缓入值。`travelDp` 为 0（或非法）时与 [intervalMillis] **完全相等**，这是回归护栏：
     * 不滑动的长按手感和改造前没有任何区别。
     *
     * [fullTravelDp] 是「滑多远算满速」的距离，设置里的灵敏度就是换算它；非法值回落默认。
     * 结果是 travelDp 的单调非增函数，且永远不低于 [MIN_INTERVAL_MS]。
     */
    fun distanceInterval(
        baseInterval: Int,
        repeatingForMillis: Long,
        travelDp: Float,
        fullTravelDp: Float = FULL_TRAVEL_DP,
    ): Long {
        val eased = intervalMillis(baseInterval, repeatingForMillis)
        if (!travelDp.isFinite() || travelDp <= 0f) return eased
        val base = baseInterval.coerceIn(10, 100)
        val fastest = (base * FASTEST_SHARE).toLong().coerceAtLeast(MIN_INTERVAL_MS).coerceAtMost(eased)
        val span = if (fullTravelDp.isFinite() && fullTravelDp > 0f) fullTravelDp else FULL_TRAVEL_DP
        val share = (travelDp / span).coerceIn(0f, 1f)
        return (eased - (eased - fastest) * share).toLong().coerceIn(fastest, eased)
    }

    /**
     * 这一拍之后的计划时刻。
     *
     * 正常情况 = 上一拍计划时刻 + 间隔（不受晚醒影响）；落后过多时 =
     * `now - interval * (maxCatchUp - 1)`，即最多立刻补发 [maxCatchUp] 拍（含当前这拍）
     * 就把节奏重新对齐到当前时间。
     */
    fun nextTarget(targetMs: Long, nowMs: Long, intervalMs: Long, maxCatchUp: Int = MAX_CATCH_UP): Long {
        val interval = intervalMs.coerceAtLeast(1L)
        val catchUp = maxCatchUp.coerceAtLeast(1)
        val earliest = nowMs - interval * (catchUp - 1)
        return maxOf(targetMs + interval, earliest)
    }

    /** 距离下一拍还要等多久；≤ 0 表示已经到期，应当立刻补发。 */
    fun waitMillis(targetMs: Long, nowMs: Long): Long = targetMs - nowMs
}
