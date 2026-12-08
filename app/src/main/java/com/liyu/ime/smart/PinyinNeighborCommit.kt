// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.view.KeyEvent
import kotlin.math.abs

/**
 * 邻键二次裁定（P0-A）：决定这一次抬手是否直接发出邻键的字母。
 *
 * 旧链路的真实行为（已逐行核对）：`SmartKeyboardTouchController.edgeAlternate()` 会算出
 * `alternate`，`dispatchTap()` 把它交给 `KeyView.smartTap(scored)` → `processKeyAction` →
 * `KeyboardActionListener.onEdgeTap` → `CommonKeyboardActionListener.dispatchKey`，最终只走
 * `service.postPinyinLetter(letter, alternate)`。这条通道对原生侧而言只是「纠错提示」：
 * `Rime.processPinyinLetterWithEdge()` 先发一个 `PINYIN_EDGE_BASE + typed*26 + alternate`
 * 的伪键，`LiyuPinyinBatchProcessor::RepairProcess()` 只把它记成
 * `RepairHint{pos, typed, alternate}` 供翻译器参考，随后仍然发原键的 `letter`。
 * 所以字母永远是原键字母——这正是真机上「k 键落在右边缘却发出 k」的机制。
 *
 * 本对象只回答「是否改判」，不碰任何 UI 或引擎状态，便于 JVM 单测覆盖全部门槛。
 *
 * 出厂状态：**只观测，不改字**。`commits()` 的结论照常算并写进 `TypingBlackBox`
 * 的 `sub:true`，但真正改发邻键要 `SmartInputPrefs.neighborCommitEnabled` 打开；
 * 默认关闭的理由见 [typedLetter]。
 */
internal object PinyinNeighborCommit {
    /**
     * 触点相对键心的偏移比例达到多少才算「几何强偏好」。
     *
     * 0.5 就是键边界（`dx = (startX - centerX) / width`，键内取值 −0.5..+0.5）。
     * 真机 31 回合里只有 5 次真正算出过 alternate，逐条对照用户最后的成文：
     * 0.49/0.50 的 2 次确实是邻键（bizhe→nizhe、nikibulihai 的 k→l 重打），
     * 而 0.47~0.48 的 3 次用户按的就是原键（zenmenengzhidao 的 e、dingxianghua 的 a、
     * nishuoshibushi 的 n，成文分别是 怎么能知道 / 丁香花 / 你说是不是）。
     * 因此门槛取贴着边界的 0.485，而不是更松的 0.40：0.40 会在上述 3 次正确输入上改判。
     * 任务书给的 0.40 是下限建议，改这一行即可回到该取值（代价见验收报告）。
     */
    const val EDGE_RATIO = 0.485f

    private val LETTERS = KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z

    /** Wanxiang 把 v 当识别器前缀，v 键保持原有通道，不参与改判。 */
    private const val RESERVED_LETTER = KeyEvent.KEYCODE_V
    private const val RESERVED_LETTER_CHAR = 'v'

    /** 触点是否越过「强偏好」线：横向或纵向任意一轴贴到键边界即算。 */
    fun reachesNeighbor(dxRatio: Float, dyRatio: Float): Boolean =
        dxRatio.isFinite() && dyRatio.isFinite() &&
            (abs(dxRatio) >= EDGE_RATIO || abs(dyRatio) >= EDGE_RATIO)

    /**
     * 完整门槛。[alternate] 必须是已经通过 `PinyinTouchModel.allowsAlternate` 的邻键
     * （调用方传 `scored`，为 null 表示没有邻键或概率间隙不够），且
     * [primary]/[alternate] 必须是几何相邻的字母键——几何相邻性由
     * `PinyinEdgeTap.sharesTapEdge` 在 `edgeAlternate()` 里保证，本函数只校验字母与保留键。
     *
     * 不参与改判的四种情形：双指 settle（[settled]）、flick 已成立（[pendingFlick]）、
     * 滑动输入（[glideAllowed]）、校准编辑器（[calibrationEditor]）；校准未启用
     * （[calibrationEnabled] = false）时保持既有行为，只发提示不改字母。
     */
    fun commits(
        primary: Int,
        alternate: Int?,
        dxRatio: Float,
        dyRatio: Float,
        settled: Boolean,
        pendingFlick: KeyFlickGesture.Action,
        glideAllowed: Boolean,
        calibrationEnabled: Boolean,
        calibrationEditor: Boolean,
    ): Boolean {
        if (!calibrationEnabled || settled || calibrationEditor) return false
        if (glideAllowed || pendingFlick != KeyFlickGesture.Action.NONE) return false
        if (alternate == null || primary !in LETTERS || alternate !in LETTERS) return false
        if (primary == RESERVED_LETTER || alternate == RESERVED_LETTER) return false
        return reachesNeighbor(dxRatio, dyRatio)
    }

    /**
     * 改判后真正发出去的字母；不改判时就是原键字母。
     *
     * 调用方用返回值与 [letter] 比较决定走哪条通道：不同则发邻键、把原键作为纠错提示；
     * 相同则维持既有「只发提示」的行为。
     *
     * [enabled] 默认 **false**：几何边界上的点击在原键/邻键之间接近抛硬币，真机 5 个
     * alternate 样本里 3 个用户按的就是原键，所以出厂默认只观测不改字
     * （`SmartInputPrefs.neighborCommitEnabled`）。调用点漏传参数时自动保持关闭。
     */
    fun typedLetter(
        letter: Char,
        alternate: Char?,
        substitute: Boolean,
        enabled: Boolean = false,
    ): Char {
        if (!enabled || !substitute || alternate == null || alternate == letter) return letter
        if (letter == RESERVED_LETTER_CHAR || alternate == RESERVED_LETTER_CHAR) return letter
        return alternate
    }
}
