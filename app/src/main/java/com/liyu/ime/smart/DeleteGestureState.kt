// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.ime.keyboard.BackspaceRepeat

/**
 * ⌫ 的手势语义。这里只做纯计算：方向怎么映射、位移换算成多少 dp、多少 dp 对应几段回填、
 * 以及按距离压缩后的连删节拍。不碰 View、不读编辑器，全部可以在 JVM 里直接测。
 *
 * 位移约定（与 `GestureFrame.ACTION_MOVE` 的 `dx = x - startX` 一致）：
 * - 向左是负 dx，对应「删得更快」；
 * - 向右是正 dx，对应「先降速、越过阈值后逐段回填」。
 */
internal object DeleteGestureState {

    /** 拨动方向落在删除键上时的语义。关闭拨动或用户自己绑了内容时为 [HORIZONTAL]。 */
    enum class FlickMode { HORIZONTAL, DOWN_CLEARS, UP_CLEARS }

    /** 拨动这一次具体做什么。 */
    enum class SwipeAction { CLEAR, RESTORE }

    /** 右移多少 dp 才开始回填第一段。留在 16 dp 是为了让手掌微动不会被判成撤销。 */
    const val RESTORE_THRESHOLD_DP = 16f

    /** 之后每多右移多少 dp 再回填一段，与左滑删除的步长同一量级。 */
    const val RESTORE_STEP_DP = 24f

    /** 距离加速的默认灵敏度百分比，100 = 滑满 [BackspaceRepeat.FULL_TRAVEL_DP] 达到最快速。 */
    const val DEFAULT_SENSITIVITY = 100

    /** 灵敏度可调范围。设置页只暴露三档，这里给出硬边界兜住脏数据。 */
    val SENSITIVITY_RANGE = 50..200

    /**
     * 全局拨动方向为下且 ⌫ 没有自定义下拨内容时，下拨 = 清空本次连续上屏，上拨 = 原样恢复；
     * 方向为上时对称。用户自己给这个键绑了短语或指令时完全交回通用拨动路径，不抢用户的配置。
     *
     * [backspaceOnly] 对应「方向=关闭 + 退格键开关」：字母不拨，⌫ 仍按「关闭前的默认方向」
     * （下拨清空、上拨恢复）继续工作。两个方向都被用户自定义过时不接管。
     */
    fun modeFor(
        direction: FlickDirection,
        downBinding: String?,
        upBinding: String?,
        backspaceOnly: Boolean = false,
    ): FlickMode = when {
        direction == FlickDirection.DOWN && downBinding == null -> FlickMode.DOWN_CLEARS
        direction == FlickDirection.UP && upBinding == null -> FlickMode.UP_CLEARS
        direction == FlickDirection.OFF && backspaceOnly && downBinding == null && upBinding == null ->
            FlickMode.DOWN_CLEARS
        else -> FlickMode.HORIZONTAL
    }

    /** 这一次拨动落到删除语义的哪一半；null 表示本方向不接管。 */
    fun swipeAction(up: Boolean, mode: FlickMode): SwipeAction? = when (mode) {
        FlickMode.HORIZONTAL -> null
        FlickMode.DOWN_CLEARS -> if (up) SwipeAction.RESTORE else SwipeAction.CLEAR
        FlickMode.UP_CLEARS -> if (up) SwipeAction.CLEAR else SwipeAction.RESTORE
    }

    /** 向左累计的删除距离（dp）。手指回到起点或向右时归零。 */
    fun deleteTravelDp(dx: Float, density: Float): Float =
        if (!dx.isFinite() || !density.isFinite() || density <= 0f) 0f else (-dx / density).coerceAtLeast(0f)

    /** 向右累计的撤销距离（dp）。 */
    fun restoreTravelDp(dx: Float, density: Float): Float =
        if (!dx.isFinite() || !density.isFinite() || density <= 0f) 0f else (dx / density).coerceAtLeast(0f)

    /**
     * 当前右移距离允许的回填段数：不足 [RESTORE_THRESHOLD_DP] 为 0，之后每 [RESTORE_STEP_DP] 加一段。
     * 手指退回左半边时返回值同步变小，再次右移才会重新计数。
     */
    fun restoreSteps(travelDp: Float): Int {
        if (!travelDp.isFinite() || travelDp < RESTORE_THRESHOLD_DP) return 0
        return 1 + ((travelDp - RESTORE_THRESHOLD_DP) / RESTORE_STEP_DP).toInt()
    }

    /**
     * 灵敏度百分比换算成「滑多远算满速」：越大越容易加速。
     * 100 → 96 dp，200 → 48 dp，50 → 192 dp。
     */
    fun fullTravelDp(sensitivityPercent: Int): Float {
        val percent = sensitivityPercent.coerceIn(SENSITIVITY_RANGE)
        return BackspaceRepeat.FULL_TRAVEL_DP * 100f / percent
    }

    /**
     * 长按连删的节拍：先按按住时长缓入到用户配置的间隔（原有行为），再按左移距离压缩。
     * `travelDp = 0`、`sensitivityPercent <= 0`（总开关或加速开关关闭）时与
     * [BackspaceRepeat.intervalMillis] 完全一致，不改变原有手感。
     */
    fun intervalMillis(
        baseInterval: Int,
        repeatingForMillis: Long,
        travelDp: Float,
        sensitivityPercent: Int = DEFAULT_SENSITIVITY,
    ): Long {
        if (sensitivityPercent <= 0 || travelDp <= 0f || !travelDp.isFinite()) {
            return BackspaceRepeat.intervalMillis(baseInterval, repeatingForMillis)
        }
        return BackspaceRepeat.distanceInterval(
            baseInterval,
            repeatingForMillis,
            travelDp,
            fullTravelDp(sensitivityPercent),
        )
    }
}
