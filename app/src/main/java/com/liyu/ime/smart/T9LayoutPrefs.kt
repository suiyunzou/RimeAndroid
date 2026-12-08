// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import org.json.JSONArray
import kotlin.math.roundToInt

/** Independent values: changing nine-key height never rewrites the full-keyboard preference. */
class T9LayoutPrefs(private val context: Context) {
    private val store = context.getSharedPreferences("smart_input", Context.MODE_PRIVATE)
    var config: T9LayoutConfig
        get() = T9LayoutConfig(
            rowHeight = store.getInt("t9_row_height", 64).coerceIn(44, 110),
            square = store.getBoolean("t9_square_keys", false),
            sideWidth = store.getString("t9_side_width", "follow")?.takeIf { it in listOf("narrow", "follow", "equal") } ?: "follow",
            sideOnRight = store.getBoolean("t9_side_on_right", false),
            symbols = readSymbols(),
            functions = readFunctions(),
            bottomHeights = T9LayoutConfig.normalizeHeights(readInts("t9_bottom_heights")),
        )
        set(value) {
            val normalized = value.normalized()
            store.edit().putInt("t9_row_height", normalized.rowHeight.coerceIn(44, 110))
                .putBoolean("t9_square_keys", normalized.square).putString("t9_side_width", normalized.sideWidth)
                .putBoolean("t9_side_on_right", normalized.sideOnRight)
                .putString("t9_side_symbols", JSONArray(T9LayoutConfig.normalizeSymbols(normalized.symbols)).toString())
                .putString("t9_functions", normalized.functions.joinToString(","))
                .putString("t9_bottom_heights", normalized.bottomHeights.joinToString(","))
                .apply()
        }

    private fun readSymbols(): List<String> {
        val saved = store.getString("t9_side_symbols", null) ?: return T9LayoutConfig.DEFAULT_SYMBOLS
        val values = if (saved.startsWith("[")) runCatching {
            val array = JSONArray(saved)
            List(array.length()) { array.getString(it) }
        }.getOrDefault(T9LayoutConfig.DEFAULT_SYMBOLS) else saved.split('\u001f')
        val symbols = T9LayoutConfig.normalizeSymbols(values)
        // Migrate the early separator format before SharedPreferences next writes its XML.
        if (!saved.startsWith("[")) store.edit().putString("t9_side_symbols", JSONArray(symbols).toString()).apply()
        return symbols
    }

    /**
     * 功能槽读盘。
     *
     * 老版本固定存“七个动作”，且读出来会被强制补全；新版本允许空位，所以空值也是合法状态。
     * 只有键数不等于七个（早期脏数据或更早的格式）才回落到默认排布，不会把老配置的空位
     * 误当成缺键补上别的动作。
     */
    private fun readFunctions(): List<String> {
        val saved = store.getString("t9_functions", null) ?: return T9LayoutConfig.FUNCTIONS
        val values = saved.split(',')
        if (values.size != T9LayoutConfig.SLOT_COUNT) return T9LayoutConfig.FUNCTIONS
        return T9LayoutConfig.normalizeFunctions(values)
    }

    private fun readInts(name: String): List<Int> =
        store.getString(name, null)?.split(',')?.mapNotNull { it.trim().toIntOrNull() } ?: emptyList()

    /**
     * 九宫格板块高度（含底排），单位 px。
     *
     * [maxBodyPx] 是横屏「面板不超过屏高 55%」算出来的预算：给了就按它压，横屏下九宫格
     * 与全键盘的按键区一样高；0 表示不限制（竖屏）。
     */
    fun boardHeight(widthPx: Int, footerHeightPx: Int, maxBodyPx: Int = 0): Int {
        val density = context.resources.displayMetrics.density
        val width = widthPx.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val body = (config.keyHeight(width / density) * 3 + config.actionHeight) * density
        // Leave room for the editor and candidate bar in landscape and large-font configurations.
        val maxBody = (context.resources.displayMetrics.heightPixels * .56f - footerHeightPx).coerceAtLeast(140f * density)
        val capped = if (maxBodyPx > 0) {
            body.coerceAtMost((maxBodyPx - footerHeightPx).toFloat().coerceAtLeast(MIN_BODY_DP * density))
        } else {
            body.coerceAtMost(maxBody)
        }
        return capped.roundToInt() + footerHeightPx
    }

    private companion object {
        /** 预算预算到极端时也留一点高度，避免行高归零。 */
        const val MIN_BODY_DP = 96f
    }

    fun reset() { config = T9LayoutConfig() }
}
