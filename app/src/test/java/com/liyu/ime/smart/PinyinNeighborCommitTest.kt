// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.view.KeyEvent
import io.kotest.core.spec.style.FunSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * 邻键二次裁定（P0-A）的门槛矩阵。
 *
 * 真机证据（phone-badcases.jsonl 里唯一 5 个算出过 alternate 的回合，逐条对照成文）：
 * ```
 * 键 | dx    | 用户成文       | 实际意图
 * b  | +0.50 | （abandoned）  | n   ← 邻键
 * k  | +0.49 | 你厉不厉害     | l   ← 邻键
 * e  | -0.48 | 怎么能知道     | e   ← 原键（改判就是误伤）
 * a  | +0.48 | 丁香花         | a   ← 原键
 * n  | -0.47 | 你说是不是     | n   ← 原键
 * ```
 * 所以「几何强偏好」的门槛必须贴着键边界（0.485），不能取 0.40。
 *
 * 本仓库的 `:app:testDebugUnitTest` 用 `useJUnitPlatform()` 且没有 junit-vintage-engine，
 * 所以 `org.junit.Test` 风格的类会被静默跳过；断言沿用 `org.junit.Assert`，但用例必须是 Kotest。
 */
class PinyinNeighborCommitTest : FunSpec({
    val k = KeyEvent.KEYCODE_K
    val l = KeyEvent.KEYCODE_L
    val n = KeyEvent.KEYCODE_N
    val b = KeyEvent.KEYCODE_B
    val a = KeyEvent.KEYCODE_A
    val s = KeyEvent.KEYCODE_S
    val v = KeyEvent.KEYCODE_V

    fun commits(
        primary: Int = k,
        alternate: Int? = l,
        dx: Float = 0.49f,
        dy: Float = -0.14f,
        settled: Boolean = false,
        pendingFlick: KeyFlickGesture.Action = KeyFlickGesture.Action.NONE,
        glideAllowed: Boolean = false,
        calibrationEnabled: Boolean = true,
        calibrationEditor: Boolean = false,
    ) = PinyinNeighborCommit.commits(
        primary = primary,
        alternate = alternate,
        dxRatio = dx,
        dyRatio = dy,
        settled = settled,
        pendingFlick = pendingFlick,
        glideAllowed = glideAllowed,
        calibrationEnabled = calibrationEnabled,
        calibrationEditor = calibrationEditor,
    )

    test("a tick on the shared key boundary commits the neighbour") {
        // k → l（nikibulihai）：触点落在 k 的右边界。
        assertTrue(commits(primary = k, alternate = l, dx = 0.49f))
        // b → n（bizhe）：触点落在 b 的右边界，右邻是 n。
        assertTrue(commits(primary = b, alternate = n, dx = 0.50f))
        // 竖排邻键方向的门槛与横排一致。
        assertTrue(commits(primary = a, alternate = s, dx = 0.0f, dy = -0.49f))
        assertTrue(PinyinNeighborCommit.reachesNeighbor(0.0f, 0.49f))
        assertTrue(PinyinNeighborCommit.reachesNeighbor(-0.49f, 0.0f))
    }

    test("a tick inside the key face does not commit the neighbour") {
        // 0.40 是任务书给的下限建议，但真机 0.47~0.48 的 3 次用户按的都是原键。
        assertFalse(PinyinNeighborCommit.reachesNeighbor(0.40f, 0.0f))
        assertFalse(PinyinNeighborCommit.reachesNeighbor(0.47f, 0.0f))
        assertFalse(PinyinNeighborCommit.reachesNeighbor(0.48f, -0.13f))
        assertFalse(commits(primary = a, alternate = s, dx = 0.48f, dy = 0.22f))
        assertFalse(commits(primary = k, alternate = l, dx = 0.48f))
        val epsilon = PinyinNeighborCommit.EDGE_RATIO - 0.001f
        assertFalse(PinyinNeighborCommit.reachesNeighbor(epsilon, epsilon))
        assertTrue(PinyinNeighborCommit.reachesNeighbor(PinyinNeighborCommit.EDGE_RATIO, 0f))
        assertFalse(PinyinNeighborCommit.reachesNeighbor(Float.NaN, 0.49f))
    }

    test("a tap without an adjacent letter never commits") {
        // 邻键没有算出 alternate（非邻键 / 概率间隙不够）时只发原键。
        assertFalse(commits(alternate = null, dx = 0.49f))
        // 保留键 v（wanxiang 的识别器前缀）两个方向都不参与改判。
        assertFalse(commits(primary = v, alternate = b, dx = 0.49f))
        assertFalse(commits(primary = b, alternate = v, dx = 0.49f))
        // 非字母键不参与。
        assertFalse(commits(primary = KeyEvent.KEYCODE_DEL, alternate = l, dx = 0.49f))
        assertFalse(commits(primary = k, alternate = KeyEvent.KEYCODE_COMMA, dx = 0.49f))
    }

    test("a flick, long press or glide path never commits") {
        for (action in listOf(
            KeyFlickGesture.Action.FLICK_UP,
            KeyFlickGesture.Action.FLICK_DOWN,
            KeyFlickGesture.Action.LOCK_FLICK_UP,
            KeyFlickGesture.Action.LOCK_FLICK_DOWN,
            KeyFlickGesture.Action.LONG_PRESS,
        )) {
            assertFalse(commits(pendingFlick = action))
        }
        assertFalse(commits(glideAllowed = true))
    }

    test("the two thumb settle path never commits") {
        // settle 走 settleOverlappingTap()，历史 68/68 成功，不能被改判逻辑介入。
        assertFalse(commits(settled = true))
    }

    test("calibration and editor state gate the replacement") {
        // 校准未启用时保持既有行为：只发提示，不改字母。
        assertFalse(commits(calibrationEnabled = false))
        // 校准编辑器里的点击只用于采集样本。
        assertFalse(commits(calibrationEditor = true))
    }

    test("the switch is off by default and the primary letter is still typed") {
        // 出厂默认（SmartInputPrefs.neighborCommitEnabled = false）：即使几何裁定命中，
        // 实际发出的仍是原键字母，邻键只作为纠错提示。
        assertEquals('k', PinyinNeighborCommit.typedLetter('k', 'l', substitute = true))
        assertEquals('k', PinyinNeighborCommit.typedLetter('k', 'l', substitute = true, enabled = false))
        // 决策本身照常计算，供 TypingBlackBox 的 sub:true 统计误伤率。
        assertTrue(commits(primary = k, alternate = l, dx = 0.49f))
    }

    test("the replacement swaps the typed letter and the correction hint when enabled") {
        // 开关打开时正常触发：实际发出 l，k 退居纠错提示。
        assertEquals('l', PinyinNeighborCommit.typedLetter('k', 'l', substitute = true, enabled = true))
        // 没有裁定命中时原样发出。
        assertEquals('k', PinyinNeighborCommit.typedLetter('k', 'l', substitute = false, enabled = true))
        // 没有邻键时不改。
        assertEquals('k', PinyinNeighborCommit.typedLetter('k', null, substitute = true, enabled = true))
        assertEquals('k', PinyinNeighborCommit.typedLetter('k', 'k', substitute = true, enabled = true))
        // v 是识别器前缀，两个方向都保持原键。
        assertEquals('v', PinyinNeighborCommit.typedLetter('v', 'b', substitute = true, enabled = true))
        assertEquals('b', PinyinNeighborCommit.typedLetter('b', 'v', substitute = true, enabled = true))
    }

    test("only an orthogonally adjacent key shares the tap edge") {
        // 复现 edgeAlternate() 用的几何判据：左右同一行、上下同一列才算邻键。
        val primary = PinyinEdgeTap(0, 0, 100, 80)
        val right = PinyinEdgeTap(100, 0, 200, 80)
        val left = PinyinEdgeTap(-100, 0, 0, 80)
        val below = PinyinEdgeTap(0, 80, 100, 160)
        val above = PinyinEdgeTap(0, -80, 100, 0)
        val diagonal = PinyinEdgeTap(100, 80, 200, 160)

        assertTrue(primary.sharesTapEdge(right, 96f, 40f, 97f, 41f, 8f))
        assertTrue(primary.sharesTapEdge(left, 4f, 40f, 3f, 39f, 8f))
        assertTrue(primary.sharesTapEdge(below, 50f, 76f, 51f, 77f, 8f))
        assertTrue(primary.sharesTapEdge(above, 50f, 4f, 49f, 3f, 8f))
        // 对角键、隔一个键、以及触点离开键面都不算共享边界。
        assertFalse(primary.sharesTapEdge(diagonal, 96f, 76f, 97f, 77f, 8f))
        assertFalse(primary.sharesTapEdge(PinyinEdgeTap(200, 0, 300, 80), 96f, 40f, 97f, 41f, 8f))
        assertFalse(primary.sharesTapEdge(right, 50f, 40f, 51f, 41f, 8f))
        assertFalse(primary.sharesTapEdge(right, 96f, 40f, 120f, 41f, 8f))
    }
})
