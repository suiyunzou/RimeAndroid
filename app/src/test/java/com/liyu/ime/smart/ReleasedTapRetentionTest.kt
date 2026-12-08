// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * TAP_DROPPED 放宽（P2）的边界。
 *
 * 真机 `fouze` 首遍的 `o` 键：`up seq=118 dx=-28.97 dy=-5.81 hold=96ms`，
 * 键宽 106px、键高 172px，横向 28.97px = 27%。旧判据（`KeyTapSettle.retainEligibility`）
 * 认为手指已经离开键面，于是整颗字母被吞掉；用户以为漏键，退格 3 次重打。
 */
class ReleasedTapRetentionTest : FunSpec({
    fun releases(
        flickAction: KeyFlickGesture.Action = KeyFlickGesture.Action.TAP,
        travelX: Float = -28.97f,
        travelY: Float = -5.81f,
        keyWidth: Int = 106,
        keyHeight: Int = 172,
    ) = ReleasedTapRetention.releases(flickAction, travelX, travelY, keyWidth, keyHeight)

    test("the recorded fouze slide is still that keys letter") {
        assertTrue(releases())
        // 另一个真实键宽（104px，`o` 在参考布局里）同样成立。
        assertTrue(releases(travelX = 29f, travelY = 0f, keyWidth = 104, keyHeight = 172))
    }

    test("the thirty percent boundary is exclusive and per axis") {
        // 横向 30% 及以上不救；纵向同理，两轴都必须达标。
        assertFalse(releases(travelX = 32f, travelY = 0f, keyWidth = 106, keyHeight = 172))
        assertFalse(releases(travelX = 0f, travelY = 52f, keyWidth = 106, keyHeight = 172))
        assertTrue(releases(travelX = 31.5f, travelY = 51.5f, keyWidth = 106, keyHeight = 172))
        // 横向大、纵向小：若判据写成「或」，一次故意横向划开就会被救回并破坏 T7。
        assertFalse(releases(travelX = 100f, travelY = 0f, keyWidth = 106, keyHeight = 172))
        // 纵向大、横向小同样不救。
        assertFalse(releases(travelX = 0f, travelY = 100f, keyWidth = 106, keyHeight = 172))
    }

    test("a detected flick is never released as a tap") {
        for (action in listOf(
            KeyFlickGesture.Action.FLICK_UP,
            KeyFlickGesture.Action.FLICK_DOWN,
            KeyFlickGesture.Action.LOCK_FLICK_UP,
            KeyFlickGesture.Action.LOCK_FLICK_DOWN,
            KeyFlickGesture.Action.LONG_PRESS,
            KeyFlickGesture.Action.CANCEL,
            KeyFlickGesture.Action.NONE,
        )) {
            assertFalse(releases(flickAction = action, travelX = 1f, travelY = 1f))
        }
    }

    test("invalid geometry never produces a rescue") {
        assertFalse(releases(travelX = Float.NaN))
        assertFalse(releases(travelY = Float.POSITIVE_INFINITY))
        assertFalse(releases(keyWidth = 0))
        assertFalse(releases(keyHeight = -1))
    }

    test("the settle gate itself is unchanged") {
        // 同一组几何（抬手时手指已经落到键面左侧之外）：抬手路径会被救回，
        // 但结算判据（KeyTapSettle）仍然拒绝收口，
        // 这样「滑出键面即取消字母」只放宽了抬手这一次，不会被结算路径复用。
        val eligible = KeyTapSettle.retainEligibility(
            previouslyEligible = true, durationMs = 96L, x = -25f, y = 74f,
            left = 0f, right = 106f, top = 0f, bottom = 172f, slop = 22f,
        )
        assertFalse(eligible)
        assertTrue(releases(travelX = -28.97f, travelY = -5.81f))
    }
})
