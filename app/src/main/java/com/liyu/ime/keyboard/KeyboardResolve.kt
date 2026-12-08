// SPDX-FileCopyrightText: 2015 - 2026 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.liyu.ime.keyboard

/**
 * Pure resolvers for the keyboard geometry cascade (key -> keyboard config ->
 * theme style). The three legacy merge conventions are kept explicit so the
 * semantics stay testable without Android dependencies.
 *
 * Convention A: positive-wins for gaps and heights. A value > 0 overrides the
 * style default; 0 or null means "unset" and falls through to the style value
 * (which may itself be 0). [unit] converts the selected raw value exactly once.
 */
internal fun resolvePositive(
    config: Int?,
    style: Int,
    unit: (Int) -> Int = { it },
): Int = if (config != null && config > 0) unit(config) else unit(style)

/**
 * Convention B: non-negative-wins for corners and borders. The config uses -1
 * as the "absent" sentinel, while 0 is a legal value that overrides the style.
 */
internal fun resolveNonNegative(
    config: Float?,
    style: Float,
): Float = if (config != null && config >= 0f) config else style

/** Int overload of [resolveNonNegative]. */
internal fun resolveNonNegative(
    config: Int?,
    style: Int,
): Int = if (config != null && config >= 0) config else style

/**
 * Convention C: non-zero-wins for the text/hint/press offsets, cascading
 * key -> keyboard -> style. Negative values are legal and kept.
 */
internal fun resolveOffset(
    key: Float,
    keyboard: Float,
    style: Float,
): Float = if (key != 0f) {
    key
} else if (keyboard != 0f) {
    keyboard
} else {
    style
}

/**
 * 分割缝的参考比例（%）。
 *
 * 形态按钮本身就是「我要分割」的意图：主题没写 `landscape_split_percent`、用户也没调过
 * 比例时按这一档算，否则 `default_land`（未声明分割）点了分割按钮会没有任何变化。
 */
internal const val DEFAULT_SPLIT_PERCENT = 100

/**
 * 分割形态的缝比例（0–[DEFAULT_SPLIT_PERCENT] 以上，真正夹取在
 * [LandscapeShapeGeometry.splitGeometry] 里）。
 *
 * 顺序：主题写了正值就用主题 → 用户设置 → 参考档。**不看主题是否声明分割布局**，
 * 所以任何 26 键页在 SPLIT 形态下都能算出缝宽。
 */
internal fun resolveSplitPercent(
    themed: Int,
    preferred: Int,
): Int = when {
    themed > 0 -> themed
    preferred > 0 -> preferred
    else -> DEFAULT_SPLIT_PERCENT
}

/**
 * Picks the landscape value when the keyboard is in landscape mode and the
 * theme provides one; the portrait value is the fallback in every other case.
 */
internal fun pickLandscape(
    value: Int,
    landscapeValue: Int,
    landscape: Boolean,
): Int = if (landscape && landscapeValue > 0) landscapeValue else value
