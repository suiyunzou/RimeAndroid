// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import kotlin.math.abs

/**
 * 抬手时的小位移不再算「滑出键面」（P2 / TAP_DROPPED 放宽）。
 *
 * 旧行为：`flick.up()` 判 `TAP`（总位移小于 16dp）但 `KeyTapSettle.retainEligibility`
 * 认为手指已离开键面，`SmartKeyboardTouchController` 就走 `branch=TAP_DROPPED`，
 * 字母被静默吞掉。真机 `fouze` 首遍的 `o` 键就是这样丢的：横向 28.97px，
 * 键宽 106px（27%），`hold=96ms`，用户以为漏键。
 *
 * 与 T7 的边界：这里放宽的只是「抬手路径」，`KeyTapSettle.canSettle` /
 * `canRetainQuickTap` 的结算判据一个字都没动，所以「拖拽滑出键面即取消字母」的产品语义
 * 不变。能被救回的位移上限只有键面的 30%，横向仍到不了邻键中心，纵向也小于flick距离
 * （16dp）已经成立的前置条件。
 */
internal object ReleasedTapRetention {
    /** 位移上限：键宽/键高的比例。 */
    const val MAX_TRAVEL_RATIO = 0.30f

    /**
     * [flickAction] 必须是 `KeyFlickGesture.Action.TAP`——已成立 flick 的手指不在此列。
     *
     * 横纵两轴都必须小于各自键面尺寸的 30%（与，不是或）：若改成「或」，一次故意横向
     * 划到邻键的动作（横向位移很大、纵向接近 0）会因为纵向达标而被救回，直接破坏 T7。
     */
    fun releases(
        flickAction: KeyFlickGesture.Action,
        travelX: Float,
        travelY: Float,
        keyWidth: Int,
        keyHeight: Int,
    ): Boolean {
        if (flickAction != KeyFlickGesture.Action.TAP) return false
        if (!travelX.isFinite() || !travelY.isFinite()) return false
        if (keyWidth <= 0 || keyHeight <= 0) return false
        return abs(travelX) < MAX_TRAVEL_RATIO * keyWidth && abs(travelY) < MAX_TRAVEL_RATIO * keyHeight
    }
}
