// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * 键盘右边缘手势排除区（P0-B）的纯几何。
 *
 * 真机 ⌫ 键面（phone-pid26569-logcat.txt 的 `geo` 行）：`key.x=901 key.w=163 key.y=345 key.h=172`，
 * 屏幕宽 1080，DOWN 的 `ev.x∈[1010,1027]`——键面右沿 1064 距屏幕右沿只有 16px。
 */
class KeyboardEdgeExclusionTest : FunSpec({
    val density = 2.75f

    test("the delete key band reaches the container right edge") {
        val areas = KeyboardEdgeExclusion.rightEdgeAreas(
            hostWidth = 1080,
            hostHeight = 780,
            density = density,
            deleteKeys = listOf(KeyboardEdgeExclusion.Target(897, 345, 1064, 517)),
        )
        assertEquals(1, areas.size)
        val area = areas.single()
        assertEquals(897, area.left)
        assertEquals(345, area.top)
        assertEquals(1080, area.right)
        assertEquals(517, area.bottom)
    }

    test("a narrow delete key still gets the minimum right strip") {
        val areas = KeyboardEdgeExclusion.rightEdgeAreas(
            hostWidth = 1080,
            hostHeight = 780,
            density = density,
            deleteKeys = listOf(KeyboardEdgeExclusion.Target(1040, 600, 1060, 700)),
        )
        val area = areas.single()
        // 24dp × 2.75 = 66px 的条带必须被保证，否则排除区不贴边。
        assertEquals(1080 - 66, area.left)
        assertEquals(1080, area.right)
    }

    test("without a delete key the bottom right band is covered") {
        val areas = KeyboardEdgeExclusion.rightEdgeAreas(1080, 780, density, emptyList())
        val area = areas.single()
        assertEquals(1080 - 66, area.left)
        assertEquals(780 - 132, area.top)
        assertEquals(1080, area.right)
        assertEquals(780, area.bottom)
    }

    test("the system wide edge budget is never exceeded") {
        // 系统对单条边的排除总量上限是 200dp；超出的部分会被静默丢弃。
        val areas = KeyboardEdgeExclusion.rightEdgeAreas(
            hostWidth = 1080,
            hostHeight = 1080,
            density = density,
            deleteKeys = listOf(
                KeyboardEdgeExclusion.Target(900, 100, 1060, 400),
                KeyboardEdgeExclusion.Target(900, 500, 1060, 800),
            ),
        )
        val budget = (KeyboardEdgeExclusion.MAX_EDGE_HEIGHT_DP * density).toInt()
        assertTrue(areas.sumOf { it.bottom - it.top } <= budget)
        assertEquals(2, areas.size)
        // 底部优先：靠屏幕底边的条带完整保留，上面那条被裁到剩余预算。
        assertEquals(800, areas[0].bottom)
        assertEquals(800 - 300, areas[0].top)
        assertEquals(350, areas[1].bottom)
        assertEquals(budget - 300, areas[1].bottom - areas[1].top)
    }

    test("invalid containers and targets produce no exclusion") {
        assertTrue(KeyboardEdgeExclusion.rightEdgeAreas(0, 780, density, emptyList()).isEmpty())
        assertTrue(KeyboardEdgeExclusion.rightEdgeAreas(1080, -1, density, emptyList()).isEmpty())
        assertTrue(KeyboardEdgeExclusion.rightEdgeAreas(1080, 780, 0f, emptyList()).isEmpty())
        assertTrue(KeyboardEdgeExclusion.rightEdgeAreas(1080, 780, Float.NaN, emptyList()).isEmpty())
        // 退化键面被忽略，最终回到底部条带。
        val areas = KeyboardEdgeExclusion.rightEdgeAreas(
            1080, 780, density, listOf(KeyboardEdgeExclusion.Target(900, 400, 900, 500)),
        )
        assertEquals(1080, areas.single().right)
        assertEquals(780, areas.single().bottom)
    }

    test("an out of bounds key is clamped into the container") {
        val areas = KeyboardEdgeExclusion.rightEdgeAreas(
            hostWidth = 1080,
            hostHeight = 600,
            density = density,
            deleteKeys = listOf(KeyboardEdgeExclusion.Target(-40, -30, 1200, 900)),
        )
        val area = areas.single()
        assertEquals(0, area.left)
        assertEquals(0, area.top)
        assertEquals(1080, area.right)
        // 容器高 600px 已经超过 200dp 预算（550px），所以底部被预算裁掉。
        assertEquals((KeyboardEdgeExclusion.MAX_EDGE_HEIGHT_DP * density).toInt(), area.bottom)
    }
})
