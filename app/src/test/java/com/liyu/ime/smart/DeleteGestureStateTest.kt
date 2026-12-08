// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.ime.keyboard.BackspaceRepeat
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** ⌫ 手势的纯逻辑：拨动方向映射、位移换算、距离→节拍。 */
class DeleteGestureStateTest : FunSpec({

    test("拨动关闭或用户自己绑了内容时不接管删除语义") {
        DeleteGestureState.modeFor(FlickDirection.OFF, null, null) shouldBe DeleteGestureState.FlickMode.HORIZONTAL
        // 用户给下拨绑了短语/指令：尊重配置，交回通用拨动路径。
        DeleteGestureState.modeFor(FlickDirection.DOWN, "text:下午好", null) shouldBe
            DeleteGestureState.FlickMode.HORIZONTAL
        val horizontal = DeleteGestureState.modeFor(FlickDirection.OFF, null, null)
        DeleteGestureState.swipeAction(up = true, mode = horizontal) shouldBe null
        DeleteGestureState.swipeAction(up = false, mode = horizontal) shouldBe null
    }

    test("下拨方向：下拨清空、上拨恢复") {
        val mode = DeleteGestureState.modeFor(FlickDirection.DOWN, null, null)
        mode shouldBe DeleteGestureState.FlickMode.DOWN_CLEARS
        DeleteGestureState.swipeAction(up = false, mode = mode) shouldBe DeleteGestureState.SwipeAction.CLEAR
        DeleteGestureState.swipeAction(up = true, mode = mode) shouldBe DeleteGestureState.SwipeAction.RESTORE
    }

    test("上拨方向对称：上拨清空、下拨恢复") {
        val mode = DeleteGestureState.modeFor(FlickDirection.UP, null, null)
        mode shouldBe DeleteGestureState.FlickMode.UP_CLEARS
        DeleteGestureState.swipeAction(up = true, mode = mode) shouldBe DeleteGestureState.SwipeAction.CLEAR
        DeleteGestureState.swipeAction(up = false, mode = mode) shouldBe DeleteGestureState.SwipeAction.RESTORE
    }

    test("位移换算：只有沿语义方向的位移才计数") {
        DeleteGestureState.deleteTravelDp(-48f, 2f) shouldBe 24f
        DeleteGestureState.deleteTravelDp(48f, 2f) shouldBe 0f
        DeleteGestureState.restoreTravelDp(48f, 2f) shouldBe 24f
        DeleteGestureState.restoreTravelDp(-48f, 2f) shouldBe 0f
        // 非法输入不能算出负数距离或崩溃。
        DeleteGestureState.deleteTravelDp(Float.NaN, 2f) shouldBe 0f
        DeleteGestureState.deleteTravelDp(-48f, 0f) shouldBe 0f
        DeleteGestureState.restoreSteps(Float.NaN) shouldBe 0
    }

    test("右移距离换算回填段数：阈值前为 0，之后单调不减") {
        DeleteGestureState.restoreSteps(0f) shouldBe 0
        DeleteGestureState.restoreSteps(DeleteGestureState.RESTORE_THRESHOLD_DP - 0.1f) shouldBe 0
        DeleteGestureState.restoreSteps(DeleteGestureState.RESTORE_THRESHOLD_DP) shouldBe 1
        DeleteGestureState.restoreSteps(DeleteGestureState.RESTORE_THRESHOLD_DP + DeleteGestureState.RESTORE_STEP_DP) shouldBe 2
        val steps = (0..200).map { DeleteGestureState.restoreSteps(it.toFloat()) }
        steps.zipWithNext().all { (a, b) -> b >= a } shouldBe true
        steps.last() shouldBe 1 + ((200f - DeleteGestureState.RESTORE_THRESHOLD_DP) / DeleteGestureState.RESTORE_STEP_DP).toInt()
    }

    test("越远删得越快，但没有位移时与原有节拍完全一致") {
        val bases = listOf(10, 30, 100)
        val elapsed = listOf(0L, 400L, 1200L, 3000L)
        bases.forEach { base ->
            elapsed.forEach { held ->
                DeleteGestureState.intervalMillis(base, held, 0f) shouldBe
                    BackspaceRepeat.intervalMillis(base, held)
                val intervals = (0..160).map { DeleteGestureState.intervalMillis(base, held, it.toFloat()) }
                intervals.zipWithNext().all { (a, b) -> b <= a } shouldBe true
                intervals.minOrNull() shouldBe DeleteGestureState.intervalMillis(base, held, BackspaceRepeat.FULL_TRAVEL_DP)
                (intervals.minOrNull()!! >= BackspaceRepeat.MIN_INTERVAL_MS) shouldBe true
            }
        }
        // 默认 30ms 间隔滑到最远：落在节拍下限。
        DeleteGestureState.intervalMillis(30, 0, BackspaceRepeat.FULL_TRAVEL_DP) shouldBe
            BackspaceRepeat.MIN_INTERVAL_MS
    }

    test("总开关或加速开关关闭时退回固定节拍") {
        // 灵敏度 0 是「关闭加速」的编码：无论滑多远都与缓入值一致。
        listOf(0, -1).forEach { off ->
            (0..160 step 16).forEach { travel ->
                DeleteGestureState.intervalMillis(30, 0, travel.toFloat(), off) shouldBe
                    BackspaceRepeat.intervalMillis(30, 0)
            }
        }
    }

    test("灵敏度越高需要的距离越短，同一距离删得更快") {
        DeleteGestureState.fullTravelDp(DeleteGestureState.DEFAULT_SENSITIVITY) shouldBe
            BackspaceRepeat.FULL_TRAVEL_DP
        DeleteGestureState.fullTravelDp(200) shouldBe BackspaceRepeat.FULL_TRAVEL_DP / 2
        DeleteGestureState.fullTravelDp(50) shouldBe BackspaceRepeat.FULL_TRAVEL_DP * 2
        // 脏数据夹到范围内，不会算出 0 或负数距离。
        (DeleteGestureState.fullTravelDp(0) > 0f) shouldBe true
        (DeleteGestureState.fullTravelDp(9999) > 0f) shouldBe true

        val travel = 48f
        val conservative = DeleteGestureState.intervalMillis(30, 0, travel, 50)
        val standard = DeleteGestureState.intervalMillis(30, 0, travel, 100)
        val sensitive = DeleteGestureState.intervalMillis(30, 0, travel, 200)
        (conservative > standard) shouldBe true
        (standard > sensitive) shouldBe true
        // 灵敏度 200 时 48 dp 就是满速。
        sensitive shouldBe BackspaceRepeat.MIN_INTERVAL_MS
    }
})
