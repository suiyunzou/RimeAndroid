// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import java.net.URI

/**
 * 公开词包清单的来源：官方 GitHub 清单 + 用户自定义的 https 清单。
 *
 * 官方地址只有这一处真相，[packs/manifest.json] 随仓库发布，格式与
 * `assets/local-dictionary/manifest.json` 相同（[PackManifest]）。自定义源必须与官方同格式，
 * 校验仍由 [PackManifest.parse] 负责：地址只决定"去哪里取"，不改变任何校验规则。
 */
object PackSources {
    /** 官方清单：`main` 分支仓库根的 `packs/manifest.json`。 */
    const val OFFICIAL: String =
        "https://raw.githubusercontent.com/suiyunzou/RimeAndroid/main/packs/manifest.json"

    /** 自定义清单地址上限，与 [PackManifest.PackEntry.url] 的长度上限一致。 */
    const val MAX_URL = 512

    /** 与 `WordLibraryActivity` / `PackAutoUpdateWork` 共用同一份偏好文件。 */
    const val PREFS_NAME = "smart_input"
    const val KEY_CUSTOM = "word_library_custom_manifest"

    /**
     * 规范化用户输入的清单地址。
     *
     * @return 空串表示"清除自定义源"；`null` 表示格式不合法（调用方必须提示，不能静默保存）。
     */
    fun normalize(raw: String?): String? {
        val url = raw?.trim().orEmpty()
        if (url.isEmpty()) return ""
        if (url.length > MAX_URL) return null
        if (url.any { it.isWhitespace() || it.code < 32 || it.code == 127 }) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.host.isNullOrEmpty()) return null
        // 带用户名的地址会把凭据留在清单里，也让回显/日志出现敏感串。
        if (uri.userInfo != null) return null
        return url
    }

    /** 依次尝试的清单地址：自定义优先，随后官方；没有自定义时只有官方。 */
    fun candidates(custom: String?): List<String> = listOfNotNull(normalize(custom)?.takeIf { it.isNotEmpty() }, OFFICIAL).distinct()

    /** 读取已保存的自定义源；损坏或不合法的旧值按"未设置"处理，不阻断检查更新。 */
    fun readCustom(context: Context): String? {
        val stored = runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_CUSTOM, "").orEmpty()
        }.getOrDefault("")
        return normalize(stored)?.takeIf { it.isNotEmpty() }
    }

    /** 保存自定义源；`null` 或空串表示恢复官方默认。 */
    fun writeCustom(
        context: Context,
        raw: String?,
    ): Boolean {
        val url = normalize(raw) ?: return false
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_CUSTOM, url).apply()
        }.getOrThrow()
        return true
    }
}
