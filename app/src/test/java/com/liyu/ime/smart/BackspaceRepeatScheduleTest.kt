// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.ime.keyboard.BackspaceRepeat
import io.kotest.core.spec.style.FunSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * 连删节拍（P0-B）。
 *
 * 旧实现每拍 `delay(interval)`，从「协程醒来」重新计时：主线程晚醒 100ms，这一拍就被拉长
 * 100ms，用户按住 ⌫ 看到的是「删到一半不动了」。改成锚定计划时刻后，晚醒的那一拍当天补发，
 * 但最多只补 [BackspaceRepeat.MAX_CATCH_UP] 拍，避免长卡顿后一次性删掉一大片。
 */
class BackspaceRepeatScheduleTest : FunSpec({
    test("the ease in still ends at the configured interval") {
        assertEquals(100L, BackspaceRepeat.intervalMillis(30, 0))
        assertEquals(65L, BackspaceRepeat.intervalMillis(30, 600))
        assertEquals(30L, BackspaceRepeat.intervalMillis(30, 1200))
        // 配置值钳在 10..100，避免 0 间隔变成忙等。
        assertEquals(10L, BackspaceRepeat.intervalMillis(0, 1200))
        assertEquals(100L, BackspaceRepeat.intervalMillis(500, 2400))
    }

    test("an on time wake keeps the planned cadence") {
        val target = BackspaceRepeat.nextTarget(targetMs = 100L, nowMs = 101L, intervalMs = 30L)
        assertEquals(130L, target)
        assertEquals(29L, BackspaceRepeat.waitMillis(target, 101L))
    }

    test("a late wake up fires at once instead of stretching the interval") {
        // 上一拍计划在 100ms，主线程到 230ms 才醒：旧实现会再等 30ms，
        // 新实现 wait<=0，立刻补发这一拍。
        val target = BackspaceRepeat.nextTarget(targetMs = 100L, nowMs = 230L, intervalMs = 30L)
        assertTrue(BackspaceRepeat.waitMillis(target, 230L) <= 0L)
    }

    test("a long stall catches up at most MAX_CATCH_UP beats") {
        val interval = 30L
        var target = 0L
        var now = 1000L // 主线程卡了 1s
        var immediate = 0
        // 模拟循环：到期就立刻补发，否则按 wait 推进到计划时刻。
        repeat(BackspaceRepeat.MAX_CATCH_UP + 3) {
            target = BackspaceRepeat.nextTarget(target, now, interval)
            val wait = BackspaceRepeat.waitMillis(target, now)
            if (wait <= 0L) {
                immediate++
                now += 1L
            } else {
                now += wait
            }
        }
        assertTrue(immediate <= BackspaceRepeat.MAX_CATCH_UP)
        // 恰好补满 MAX_CATCH_UP 拍就重新对齐，不会无限补发。
        assertEquals(BackspaceRepeat.MAX_CATCH_UP, immediate)
        // 补发完成后重新对齐到当前时间附近，而不是永远落后。
        assertTrue(target >= now - interval)
    }

    test("the backlog never moves backwards") {
        // 「计划时刻」单调不减，晚醒/提前醒都不会让节拍倒退。
        val target = BackspaceRepeat.nextTarget(targetMs = 500L, nowMs = 0L, intervalMs = 30L)
        assertTrue(target >= 500L)
        assertEquals(0L, BackspaceRepeat.waitMillis(500L, 500L))
        // 非正的间隔被钳到 1ms，不会出现 0 间隔的死循环。
        assertEquals(501L, BackspaceRepeat.nextTarget(500L, 0L, 0L))
        assertEquals(501L, BackspaceRepeat.nextTarget(500L, -10_000L, -40L))
    }
})
