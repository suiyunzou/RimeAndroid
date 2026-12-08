// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 键盘右下边缘的手势排除区（P0-B）。
 *
 * 真机 610 次 DOWN 里 lag>20ms 的 33 次全部是 `label=⌫`，`ev.x∈[1010,1027]`（屏宽 1080），
 * lag P95=106ms、max=156ms，而字母键恒 3~5ms——这是屏幕右边缘的系统防误触在扣住 DOWN，
 * 不是 UI 线程慢。系统的边缘手势判定可以按 `View.setSystemGestureExclusionRects` 申报排除，
 * 所以把 ⌫ 键所在的右侧条带报上去。
 *
 * 本对象只做纯几何，Android 侧的下发在 `KeyboardView.applyEdgeGestureExclusions()`。
 * 注意系统对「每条边」的排除总量有 200dp 上限，超出的部分会被静默丢弃，所以这里自己先按
 * 预算裁剪，并把最靠屏幕底部的条带排在前面（底部才是手势导航条所在的一侧）。
 */
internal object KeyboardEdgeExclusion {
    /** 系统对单条边的排除区高度上限。 */
    const val MAX_EDGE_HEIGHT_DP = 200f

    /** 没有 ⌫ 键时保底覆盖的右边缘条带宽。 */
    const val MIN_STRIP_WIDTH_DP = 24f

    /** 没有 ⌫ 键时保底覆盖的底部行高度。 */
    const val FALLBACK_BAND_HEIGHT_DP = 48f

    /** 视图坐标下的一个矩形（不依赖 android.graphics.Rect，便于 JVM 单测）。 */
    data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** 需要排除的键面，坐标与键盘容器一致。 */
    data class Target(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /**
     * 键盘容器周长 [hostWidth]×[hostHeight] 下，右边缘需要申报的排除区。
     *
     * @param deleteKeys 所有 CLICK 为退格的键面（正常布局只有一个）
     */
    fun rightEdgeAreas(
        hostWidth: Int,
        hostHeight: Int,
        density: Float,
        deleteKeys: List<Target>,
    ): List<Area> {
        if (hostWidth <= 0 || hostHeight <= 0 || !density.isFinite() || density <= 0f) return emptyList()
        val stripWidth = (MIN_STRIP_WIDTH_DP * density).toInt().coerceAtLeast(1)
        val maxHeight = (MAX_EDGE_HEIGHT_DP * density).toInt().coerceAtLeast(1)

        val candidates = ArrayList<Area>(deleteKeys.size.coerceAtLeast(1))
        for (key in deleteKeys) {
            if (key.right <= key.left || key.bottom <= key.top) continue
            // 右边界必须贴到容器外沿，否则系统不会把它当成边缘排除区。
            val left = minOf(key.left, hostWidth - stripWidth).coerceAtLeast(0)
            val top = key.top.coerceIn(0, hostHeight - 1)
            val bottom = key.bottom.coerceIn(top + 1, hostHeight)
            candidates.add(Area(left, top, hostWidth, bottom))
        }
        if (candidates.isEmpty()) {
            val bandHeight = (FALLBACK_BAND_HEIGHT_DP * density).toInt().coerceAtLeast(1)
            candidates.add(
                Area(
                    (hostWidth - stripWidth).coerceAtLeast(0),
                    (hostHeight - bandHeight).coerceAtLeast(0),
                    hostWidth,
                    hostHeight,
                ),
            )
        }
        // 底部优先：手势导航条从屏幕底边上滑，越靠近底部的条带越先占预算。
        candidates.sortByDescending { it.bottom }

        var budget = maxHeight
        val areas = ArrayList<Area>(candidates.size)
        for (area in candidates) {
            if (budget <= 0) break
            val height = minOf(area.bottom - area.top, budget)
            if (height <= 0) continue
            areas.add(Area(area.left, area.top, area.right, area.top + height))
            budget -= height
        }
        return areas
    }
}
