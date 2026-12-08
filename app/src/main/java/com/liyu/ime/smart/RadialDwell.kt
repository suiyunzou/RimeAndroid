// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 空格轮盘的「停在现在」提示计时器。
 *
 * 轮盘打开后手指停在中心不动、且还没推出（没有选中任何方向）超过 [HINT_DELAY_MS]，
 * 就显示一个向外的小箭头提示再推一点。任何移动、推出、取消、松手都会立即让它消失。
 *
 * 这里只有时间和距离判定，不读视图、不改方向阈值；[RadialMenuView] 负责画箭头。
 */
class RadialDwell(
    private val hintDelayMs: Long = HINT_DELAY_MS,
    private val toleranceDp: Float = CENTER_TOLERANCE_DP,
) {
    private var armedAt = NO_DEADLINE
    private var armed = false
    private var dismissed = false

    val isArmed: Boolean get() = armed && !dismissed

    /** 轮盘打开（[RadialMenuView.begin]）时调用。 */
    fun arm(nowMs: Long) {
        armedAt = nowMs
        armed = true
        dismissed = false
    }

    /** 松手、取消、轮盘关闭时调用；下一次打开重新计时。 */
    fun reset() {
        armedAt = NO_DEADLINE
        armed = false
        dismissed = false
    }

    /**
     * 手指当前位置。[distanceDp] 是相对手势起点的直线距离，[hasSelection] 表示已经选中了某个方向。
     * 推出中心容差或已经选中都会让提示永久消失（同一次手势内不再出现）。
     */
    fun observe(nowMs: Long, distanceDp: Float, hasSelection: Boolean) {
        if (!isArmed) return
        if (hasSelection || !distanceDp.isFinite() || distanceDp > toleranceDp) dismissed = true
    }

    fun hintVisible(nowMs: Long): Boolean = isArmed && nowMs - armedAt >= hintDelayMs

    /** 距离提示出现还差多少毫秒；已经出现或不会出现时为 null。 */
    fun millisUntilHint(nowMs: Long): Long? =
        if (isArmed && !hintVisible(nowMs)) (armedAt + hintDelayMs - nowMs).coerceAtLeast(1L) else null

    companion object {
        /** 停在「现在」0.4 s 后出现提示。 */
        const val HINT_DELAY_MS = 400L

        /** 手指抖动容差，远小于方向判定阈值（ENTER_RADIUS_DP = 18）。 */
        const val CENTER_TOLERANCE_DP = 6f

        private const val NO_DEADLINE = Long.MIN_VALUE
    }
}
