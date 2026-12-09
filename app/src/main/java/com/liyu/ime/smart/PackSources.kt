// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.content.SharedPreferences
import java.net.URI

/**
 * 公开词包清单的来源：官方 GitHub 清单 + 用户自定义的若干 https 清单，按顺序尝试。
 *
 * 官方地址只有这一处真相，[packs/manifest.json] 随仓库发布，格式与
 * `assets/local-dictionary/manifest.json` 相同（[PackManifest]）。自定义源必须与官方同格式，
 * 校验仍由 [PackManifest.parse] 负责：地址只决定"去哪里取"，不改变任何校验规则。
 *
 * 存储是一份**有序列表**（[KEY_CUSTOM_LIST] 里的 JSON 字符串数组），列表顺序就是检查更新与
 * 后台自动更新的尝试顺序，官方源永远是最后一个兜底。每条来源可以单独关掉（[KEY_DISABLED]
 * 里存被关掉的地址），关掉的项保留在列表里但不再参与尝试。旧版只有一个自定义源
 * （[KEY_CUSTOM]），首次读取时会把它迁移成列表第一项。
 */
object PackSources {
    /** 官方清单：`main` 分支仓库根的 `packs/manifest.json`。 */
    const val OFFICIAL: String =
        "https://raw.githubusercontent.com/suiyunzou/RimeAndroid/main/packs/manifest.json"

    /** 自定义清单地址上限，与 [PackManifest.PackEntry.url] 的长度上限一致。 */
    const val MAX_URL = 512

    /**
     * 自定义源数量上限。
     *
     * 每个源都要完整取一次清单才轮得到下一个，源越多「检查更新」等待越久；8 个足够覆盖
     * 「自己的镜像 + 两三个备用」这种真实用法，再多的收益不如手动调整顺序。
     */
    const val MAX_SOURCES = 8

    /** 与 `WordLibraryActivity` / `PackAutoUpdateWork` 共用同一份偏好文件。 */
    const val PREFS_NAME = "smart_input"

    /** 旧版单源键：只在迁移时读，迁移成功后删除。 */
    const val KEY_CUSTOM = "word_library_custom_manifest"

    /** 新版有序列表键：JSON 字符串数组，元素顺序即尝试顺序。 */
    const val KEY_CUSTOM_LIST = "word_library_custom_manifests"

    /** 被关掉的来源：JSON 字符串数组，元素必须同时在 [KEY_CUSTOM_LIST] 里。 */
    const val KEY_DISABLED = "word_library_custom_disabled"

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
    fun candidates(custom: String?): List<String> = candidates(listOfNotNull(custom))

    /** 同 [candidates]，但接受整份有序列表；非法项与重复项不会进入结果。 */
    fun candidates(custom: List<String>): List<String> =
        (custom.mapNotNull { normalize(it)?.takeIf { url -> url.isNotEmpty() } } + OFFICIAL).distinct()

    /** 一条清单来源：地址 + 是否参与检查更新。 */
    data class Source(
        val url: String,
        val enabled: Boolean = true,
    )

    /**
     * 检查更新与后台自动更新真正使用的顺序：启用的自定义源按用户顺序在前，官方源兜底，去重。
     *
     * 前一个源取不到清单（连不上、HTTP 非 200、清单格式无效）才换下一个，全部失败才报错。
     */
    fun candidatesOf(context: Context): List<String> =
        candidates(readSources(context).filter { it.enabled }.map { it.url })

    /**
     * 读取全部自定义来源（含被关掉的），按用户保存的顺序。
     *
     * 去重并丢弃不合法的项：历史遗留值或被人为改坏的存储只会少几个源，不会让检查更新失败。
     * 正常写入路径 [writeSources] 已保证不超过 [MAX_SOURCES]，这里仍然截断一次。
     */
    fun readSources(context: Context): List<Source> {
        val all = readAllRaw(context)
        if (all.isEmpty()) return emptyList()
        val disabled = readDisabled(context).toSet()
        return all.map { Source(it, it !in disabled) }
    }

    /** 只读启用的来源；检查更新按这个顺序尝试。 */
    fun readAll(context: Context): List<String> = readSources(context).filter { it.enabled }.map { it.url }

    /** 被关掉的来源，供管理页显示开关状态。 */
    fun readDisabled(context: Context): List<String> {
        val prefs = runCatching { preferences(context) }.getOrNull() ?: return emptyList()
        val stored = runCatching { prefs.getString(KEY_DISABLED, "") }.getOrNull().orEmpty()
        if (stored.isBlank()) return emptyList()
        return sanitize(decode(stored) ?: emptyList())
    }

    /** 读取列表第一项，供只认识单源的旧调用方使用。 */
    fun readCustom(context: Context): String? = readAll(context).firstOrNull()

    /**
     * 整表写入全部来源（含开关状态），顺序即尝试顺序。
     *
     * 先算出完整列表再一次性 `commit()`：要么全部写成功，要么磁盘上什么都没变，不会留下
     * "写了一半"的列表。
     *
     * @return false = 有非法项 / 去重后仍超过 [MAX_SOURCES] / 写盘失败；已保存的内容保持不变。
     */
    fun writeSources(
        context: Context,
        sources: List<Source>,
    ): Boolean {
        val ordered = mutableListOf<Source>()
        for (source in sources) {
            val url = normalize(source.url) ?: return false
            if (url.isEmpty()) return false
            if (ordered.none { it.url == url }) ordered += Source(url, source.enabled)
        }
        if (ordered.size > MAX_SOURCES) return false
        val disabled = ordered.filter { !it.enabled }.map { it.url }
        return runCatching {
            preferences(context).edit()
                .putString(KEY_CUSTOM_LIST, encode(ordered.map { it.url }))
                .putString(KEY_DISABLED, encode(disabled))
                // 新键已经完整表达列表，旧键留着会在下次迁移时"复活"一个已删掉的源。
                .remove(KEY_CUSTOM)
                .commit()
        }.getOrDefault(false)
    }

    /** 只切换一条来源的开关；来源不存在时返回 false。 */
    fun setEnabled(
        context: Context,
        url: String,
        enabled: Boolean,
    ): Boolean {
        val current = readSources(context)
        if (current.none { it.url == url }) return false
        return writeSources(context, current.map { if (it.url == url) it.copy(enabled = enabled) else it })
    }

    /** 整表写入自定义来源，全部视为启用；供旧调用方使用。 */
    fun writeAll(
        context: Context,
        urls: List<String>,
    ): Boolean = writeSources(context, urls.map { Source(it, true) })

    /**
     * 旧调用方的单源写入：语义是「追加一项」或「清空列表」。
     *
     * - [raw] 为 `null`、空白或规范化后为空：**清空整个自定义列表**，恢复只用官方源；
     * - 否则把这一项**追加到列表末尾**（已经在列表里则视为成功，不产生重复项）。
     *
     * 地址非法、列表已满 [MAX_SOURCES]、写盘失败都返回 false，已保存的列表保持不变。
     */
    fun writeCustom(
        context: Context,
        raw: String?,
    ): Boolean {
        val url = normalize(raw) ?: return false
        if (url.isEmpty()) return writeSources(context, emptyList())
        val current = readSources(context)
        if (current.any { it.url == url }) return true
        return writeSources(context, current + Source(url, true))
    }

    /**
     * 有序地址列表（含被关掉的项），负责旧键迁移。
     *
     * 迁移：新键为空而旧键 [KEY_CUSTOM] 有值时，把它作为**第一项**写入新键，并在**同一次
     * commit** 里删掉旧键。commit 失败时旧键原样保留（下次读取再迁），本次仍按迁移后的列表
     * 返回，用户填过的地址不会丢。
     */
    private fun readAllRaw(context: Context): List<String> {
        val sourcePrefs = runCatching { preferences(context) }.getOrNull() ?: return emptyList()
        val stored = runCatching { sourcePrefs.getString(KEY_CUSTOM_LIST, "") }.getOrNull().orEmpty()
        if (stored.isNotBlank()) {
            // 新键不是 JSON 数组时（例如某个版本写入了裸地址）按单条地址兜底，仍然可解析。
            return sanitize(decode(stored) ?: listOf(stored))
        }
        val legacy = runCatching { sourcePrefs.getString(KEY_CUSTOM, "") }.getOrNull().orEmpty()
        if (legacy.isBlank()) return emptyList()
        val migrated = normalize(legacy)?.takeIf { it.isNotEmpty() }
        if (migrated == null) {
            // 旧值本来就不合法：旧行为把它当"未设置"，顺手清掉，免得每次读取都重试迁移。
            runCatching { sourcePrefs.edit().remove(KEY_CUSTOM).commit() }
            return emptyList()
        }
        runCatching {
            sourcePrefs.edit()
                .putString(KEY_CUSTOM_LIST, encode(listOf(migrated)))
                .remove(KEY_CUSTOM)
                .commit()
        }
        return listOf(migrated)
    }

    private fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 规范化 → 丢弃非法/空项 → 去重 → 截断到上限。 */
    private fun sanitize(values: List<String>): List<String> {
        val result = mutableListOf<String>()
        for (value in values) {
            val url = normalize(value) ?: continue
            if (url.isEmpty()) continue
            if (result.none { it == url }) result += url
        }
        return if (result.size > MAX_SOURCES) result.subList(0, MAX_SOURCES).toList() else result
    }

    /**
     * 有序列表 → JSON 字符串数组。
     *
     * 手写而不是用 `org.json`：本文件有纯 JVM 单测（`PackSourcesTest`），而 `org.json` 在本地
     * 单测里只有桩实现，一调用就抛异常。这里只需要字符串数组，几十行换来"纯函数可测"更值。
     */
    internal fun encode(urls: List<String>): String =
        urls.joinToString(separator = ",", prefix = "[", postfix = "]") { quote(it) }

    /** JSON 字符串数组 → 有序列表；不是合法字符串数组时返回 `null`，由调用方决定怎么兜底。 */
    internal fun decode(raw: String): List<String>? {
        val text = raw.trim()
        if (text.length < 2 || text.first() != '[' || text.last() != ']') return null
        val values = mutableListOf<String>()
        var index = 1
        val end = text.length - 1
        while (index < end) {
            val ch = text[index]
            if (ch == ' ' || ch == ',' || ch == '\t' || ch == '\n' || ch == '\r') {
                index++
                continue
            }
            if (ch != '"') return null
            val read = readString(text, index) ?: return null
            values += read.first
            index = read.second
        }
        return values
    }

    /** 读取 [start] 处的 JSON 字符串，返回"内容 to 结束位置之后"；未闭合或转义非法时返回 null。 */
    private fun readString(
        text: String,
        start: Int,
    ): Pair<String, Int>? {
        val builder = StringBuilder()
        var index = start + 1
        while (index < text.length) {
            val ch = text[index]
            if (ch == '"') return builder.toString() to index + 1
            if (ch != '\\') {
                builder.append(ch)
                index++
                continue
            }
            if (index + 1 >= text.length) return null
            when (text[index + 1]) {
                '"' -> builder.append('"')
                '\\' -> builder.append('\\')
                '/' -> builder.append('/')
                'b' -> builder.append('\b')
                'f' -> builder.append('\u000C')
                'n' -> builder.append('\n')
                'r' -> builder.append('\r')
                't' -> builder.append('\t')
                'u' -> {
                    if (index + 6 > text.length) return null
                    val code = text.substring(index + 2, index + 6).toIntOrNull(16) ?: return null
                    builder.append(code.toChar())
                    index += 4
                }
                else -> return null
            }
            index += 2
        }
        return null
    }

    /** 写成 JSON 字符串；地址里理论上不会有引号/控制字符，这里仍然按规范转义。 */
    private fun quote(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when {
                ch == '"' -> append("\\\"")
                ch == '\\' -> append("\\\\")
                ch == '\n' -> append("\\n")
                ch == '\r' -> append("\\r")
                ch == '\t' -> append("\\t")
                ch < ' ' -> append("\\u%04x".format(ch.code))
                else -> append(ch)
            }
        }
        append('"')
    }
}
