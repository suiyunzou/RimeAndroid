// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.core.RimeApi
import com.liyu.data.prefs.AppPrefs

/**
 * Host side of the native number-memory store: pushes the user's settings into
 * the engine and decides what may be remembered.
 *
 * The engine component (`liyu_number_memory_processor` + translator) reads the
 * same store through its own singleton; nothing here runs on the key path.
 */
object NumberMemoryBridge {
    /** Schema switch name; must match `switches:` in wanxiang.schema.yaml. */
    const val OPTION = "number_memory"

    private val prefs by lazy { AppPrefs.defaultInstance().numberMemory }

    fun enabled(): Boolean = runCatching { prefs.numberMemoryEnabled.getValue() }.getOrDefault(false)

    private fun maxEntries(): Int = runCatching { prefs.numberMemoryLimit.getValue() }.getOrDefault(2000)

    private fun expireDays(): Int = runCatching { prefs.numberMemoryExpireDays.getValue() }.getOrDefault(7)

    /**
     * 最短可记住位数。
     *
     * 宿主侧的数字联想也用它（[NumberAssociationController]）：太短的串补全没有意义，
     * 两边必须同一个门槛，否则会出现「候选出得来、记忆却写不进去」的死角。
     */
    fun minLength(): Int = runCatching { prefs.numberMemoryMinLength.getValue() }.getOrDefault(6)

    /**
     * Pushes the switch and the store limits. Call after startup and whenever a
     * preference changes; both are cheap and idempotent.
     */
    suspend fun configure(api: RimeApi) {
        val on = enabled()
        runCatching {
            api.configureNumberMemory(maxEntries(), expireDays(), expireDays() / 2 + 1, minLength())
        }
        api.setRuntimeOption(OPTION, on)
    }

    /**
     * Records `text` when it is worth remembering. The native side owns the
     * digit normalization, the length floor and the expiry, so this only
     * applies the two host-side gates: the switch, and a sensitive editor.
     */
    suspend fun remember(api: RimeApi, text: String, fromClipboard: Boolean) {
        if (text.isEmpty() || !enabled()) return
        if (OfflinePrivacyPolicy.sensitiveEditor) return
        runCatching { api.upsertNumberMemory(text, fromClipboard) }
    }

    /**
     * 数字联想的上屏收尾：需要时写库、需要时重读缓存。
     *
     * [ended] 是 [NumberAssociationController.onCommittedText] 交回的「本轮数字串」，
     * 不是本次上屏的文本——数字是一位一位直提的，单次上屏永远够不到最短长度。
     * 数字串开始时要先把记忆库读进宿主缓存，否则第一条数字上屏时手里没有可匹配的条目。
     */
    suspend fun settle(api: RimeApi, ended: String?) {
        if (ended != null) remember(api, ended, false)
        val controller = NumberAssociationController.shared
        if (controller.needsEntries()) cacheNumberMemory(api)
    }

    /** 把记忆库读进宿主缓存；`List()` 是全表返回，所以只在需要时读一次。 */
    suspend fun cacheNumberMemory(api: RimeApi) {
        val items = runCatching { api.listNumberMemory() }.getOrElse { return }
        NumberAssociationController.shared.updateEntries(
            items.map {
                NumberAssociationController.Entry(
                    key = it.key,
                    raw = it.raw,
                    useCount = it.useCount,
                    lastUsed = it.lastUsed,
                )
            },
        )
    }
}
