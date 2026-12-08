// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * 「长按回车换行」的接管判定。
 *
 * 只有同时满足下面四条才接管，否则回车保持原样（点按＝编辑器动作、长按＝主题配的动作）：
 * 1. 开关打开（默认打开）；
 * 2. 智能键盘特性可用；
 * 3. 这个键就是回车；
 * 4. 主题没有给回车单独配长按动作——配了就让给主题，避免两套语义打架。
 *
 * 纯函数，便于单测；运行时由 `KeyView` 在按下那刻实时求值。
 */
object HoldReturnPolicy {
    fun takesOver(
        holdReturnEnabled: Boolean,
        smartFeaturesEnabled: Boolean,
        isReturnKey: Boolean,
        hasThemeLongPress: Boolean,
    ): Boolean = holdReturnEnabled && smartFeaturesEnabled && isReturnKey && !hasThemeLongPress
}
