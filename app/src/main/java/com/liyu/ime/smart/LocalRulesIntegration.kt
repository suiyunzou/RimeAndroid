// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.system.Os
import com.liyu.core.SchemaPatchTransactions
import com.liyu.core.data.DataManager
import com.liyu.daemon.RimeDaemon
import java.io.File
import java.util.UUID

/**
 * 把「本地规则」接到当前输入方案上。
 *
 * 三件原生组件必须成对出现，缺一个都拿不到候选：
 * - `liyu_local_rules_processor` 让 `@` / 符号触发词进入组合区（speller 会拒掉它们）；
 * - `liyu_local_rules_segmentor` 把 `@domain` 保持成一整段（否则 `@` 与域名会被切成两段，
 *   跨段候选无法按前缀过滤）；
 * - `liyu_local_rules` 产出候选。
 *
 * 插入位置：processor 和 segmentor 必须排在其它同名链之前（`@before 0`），translator 追加到
 * 列表末尾，排序交给候选 quality。整段逻辑幂等：三项都在时直接返回原文，不写文件也不重新
 * 部署；规则内容本身由原生侧按文件时间戳重载，改规则不需要再部署。
 */
object LocalRulesIntegration {
    private const val PROCESSOR = "liyu_local_rules_processor"
    private const val SEGMENTOR = "liyu_local_rules_segmentor"
    private const val TRANSLATOR = "liyu_local_rules"

    suspend fun ensureInstalled() {
        val sessionName = "local-rules-installer-" + UUID.randomUUID()
        val session = RimeDaemon.createSession(sessionName)
        try {
            val schema = session.runOnReady { selectedSchemaId() }
            SchemaPatchTransactions.withSchema(schema) {
                check(session.runOnReady { selectedSchemaId() } == schema) { "当前输入方案已切换" }
                val root = DataManager.userDataDir
                val custom = File(root, "$schema.custom.yaml")
                val original = SchemaPatchTransactions.read(custom)
                val previous = original?.decodeToString() ?: "patch:\n"
                val updated = addComponents(previous)
                if (original != null && updated == previous) return@withSchema
                val staged = updated.encodeToByteArray()
                val backup = File(root, "$schema.custom.before-local-rules.yaml")
                if (original != null && !backup.exists()) atomicWrite(backup, original)
                SchemaPatchTransactions.replace(custom, original, staged)
                try {
                    session.runOnReady { deploy() }
                } catch (error: Exception) {
                    try {
                        SchemaPatchTransactions.replace(custom, staged, original)
                    } catch (rollback: Exception) {
                        error.addSuppressed(rollback)
                    }
                    throw error
                }
            }
        } finally {
            RimeDaemon.destroySession(sessionName)
        }
    }

    /** 纯文本变换，便于单测：把三项组件补进 `patch:`，已有的不重复加。 */
    internal fun addComponents(original: String): String {
        var config = original.replace("\r\n", "\n")
        if (!hasEntry(config, PROCESSOR)) {
            config = insertPatchEntry(config, "engine/processors/@before 0", PROCESSOR)
        }
        if (!hasEntry(config, SEGMENTOR)) {
            config = insertPatchEntry(config, "engine/segmentors/@before 0", SEGMENTOR)
        }
        if (!hasEntry(config, TRANSLATOR)) {
            config = appendTranslator(config, TRANSLATOR)
        }
        return config
    }

    /** 组件名必须整行相等；`liyu_local_rules` 是 `liyu_local_rules_processor` 的前缀。 */
    private fun hasEntry(config: String, name: String): Boolean =
        config.lineSequence().any { line ->
            val trimmed = line.trim()
            trimmed == name || trimmed == "- $name" || trimmed.endsWith(": $name")
        }

    private fun insertPatchEntry(config: String, key: String, value: String): String {
        val patch = Regex("(?m)^patch:[ \t]*$").find(config)
            ?: error("自定义方案格式不支持自动接入；原配置未修改")
        val rest = config.substring(patch.range.last + 1)
        return config.substring(0, patch.range.last + 1) + "\n  $key: $value" + rest
    }

    private fun appendTranslator(config: String, value: String): String {
        val list = Regex("(?m)^( +)engine/translators(?:/\\+)?[ \\t]*:[ \\t]*$").find(config)
        if (list != null) {
            val following = config.substring(list.range.last + 1).trimStart('\r', '\n')
            val indent = Regex("^( +)-").find(following)?.groupValues?.get(1) ?: (list.groupValues[1] + "  ")
            return config.replaceRange(list.range, "${list.value}\n${indent}- $value")
        }
        require(Regex("(?m)^patch:[ \\t]*$").containsMatchIn(config)) {
            "自定义方案格式不支持自动接入；原配置未修改"
        }
        require(!config.contains("engine/translators")) {
            "自定义翻译器格式不支持自动接入；原配置未修改"
        }
        return config.replaceFirst(
            Regex("(?m)^patch:[ \\t]*$"),
            "patch:\n  engine/translators/+:\n    - $value",
        )
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        require(target.canonicalFile.parentFile == target.parentFile.canonicalFile)
        val temporary = File(target.parentFile, "rules-install-${UUID.randomUUID()}.tmp")
        try {
            temporary.outputStream().use { it.write(bytes); it.fd.sync() }
            Os.rename(temporary.absolutePath, target.absolutePath)
        } finally {
            temporary.delete()
        }
    }
}
