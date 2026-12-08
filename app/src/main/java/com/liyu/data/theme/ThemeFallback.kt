/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.data.theme

/**
 * `selected_theme` 的取值与回落顺序。
 *
 * 偏好里可能留着一个早就不存在的主题 id：旧版本设置页硬编码过的 `wechat-clean.trime`，或者
 * 用户自己删掉的主题副本。那时不能弹错、也不能开出一张空键盘，所以按「请求值 → 内置主题 →
 * 数据目录里现存的其它主题」的顺序逐个尝试，第一个真正读出来的主题生效。
 */
internal object ThemeFallback {
    /** 唯一随包出货的主题（`assets/shared/liyu-reference.trime.yaml`）。 */
    const val BUILT_IN_THEME_ID = "liyu-reference.trime"

    /**
     * 逐个尝试候选 id，返回第一个让 [load] 给出非 null 结果的 id 及其结果；全部失败返回 null。
     *
     * [availableIds] 只在两个固定 id 都失败之后才调用：正常启动读到的就是内置主题，这时不该
     * 为了列一遍主题去读数据目录。
     */
    fun <T : Any> firstAvailable(
        requestedId: String,
        availableIds: () -> List<String>,
        load: (String) -> T?,
    ): Pair<String, T>? {
        val fixed = listOf(requestedId, BUILT_IN_THEME_ID).filter { it.isNotBlank() }.distinct()
        fixed.firstNotNullOfOrNull { id -> load(id)?.let { id to it } }?.let { return it }
        val tried = fixed.toMutableSet()
        for (id in availableIds()) {
            if (!tried.add(id)) continue
            load(id)?.let { return id to it }
        }
        return null
    }
}
