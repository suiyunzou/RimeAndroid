// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.res.AssetManager
import android.system.Os
import com.liyu.core.SchemaPatchTransactions
import com.liyu.core.data.DataManager
import com.liyu.daemon.RimeDaemon
import java.io.File
import java.util.UUID

/** Adds one translator to the active schema, preserving all existing user settings. */
object LocalDictionaryIntegration {
    suspend fun ensureInstalled(assets: AssetManager) {
        val sessionName = "local-dictionary-installer-" + UUID.randomUUID()
        val session = RimeDaemon.createSession(sessionName)
        try {
            val schema = session.runOnReady { selectedSchemaId() }
            SchemaPatchTransactions.withSchema(schema) {
                check(session.runOnReady { selectedSchemaId() } == schema) { "当前输入方案已切换" }
                val root = DataManager.userDataDir
                val luaDir = File(root, "lua").apply { check(isDirectory || mkdirs()) }
                val lua = File(luaDir, "clean_local_dictionary.lua")
                val needsLua = !lua.exists()
                if (needsLua) {
                    atomicWrite(lua, assets.open("local-dictionary/clean_local_dictionary.lua").use { it.readBytes() })
                }
                val custom = File(root, "$schema.custom.yaml")
                val original = SchemaPatchTransactions.read(custom)
                val previous = original?.decodeToString() ?: "patch:\n"
                val updated = addTranslator(previous)
                val changed = updated != previous || original == null
                val staged = updated.encodeToByteArray()
                if (changed) {
                    val backup = File(root, "$schema.custom.before-local-dictionary.yaml")
                    if (original != null && !backup.exists()) atomicWrite(backup, original)
                    SchemaPatchTransactions.replace(custom, original, staged)
                }
                if (needsLua || changed) {
                    try {
                        session.runOnReady { deploy() }
                    } catch (error: Exception) {
                        if (changed) {
                            try {
                                SchemaPatchTransactions.replace(custom, staged, original)
                            } catch (rollback: Exception) {
                                error.addSuppressed(rollback)
                            }
                        }
                        throw error
                    }
                }
            }
        } finally {
            RimeDaemon.destroySession(sessionName)
        }
    }

    internal fun addTranslator(original: String): String {
        val config = original.replace("\r\n", "\n")
        if (config.contains("liyu_local_dictionary") || config.contains("lua_translator@*clean_local_dictionary")) {
            return config
        }
        val list = Regex("(?m)^( +)engine/translators(?:/\\+)?[ \\t]*:[ \\t]*$").find(config)
        if (list != null) {
            val following = config.substring(list.range.last + 1).trimStart('\r', '\n')
            val indent = Regex("^( +)-").find(following)?.groupValues?.get(1) ?: (list.groupValues[1] + "  ")
            return config.replaceRange(list.range, "${list.value}\n${indent}- liyu_local_dictionary")
        }
        require(Regex("(?m)^patch:[ \\t]*$").containsMatchIn(config)) { "自定义方案格式不支持自动接入；原配置未修改" }
        require(!config.contains("engine/translators")) { "自定义翻译器格式不支持自动接入；原配置未修改" }
        return config.replaceFirst(Regex("(?m)^patch:[ \\t]*$"), "patch:\n  engine/translators/+:\n    - liyu_local_dictionary")
    }
    private fun atomicWrite(target: File, bytes: ByteArray) {
        require(target.canonicalFile.parentFile == target.parentFile.canonicalFile)
        val temporary = File(target.parentFile, "dictionary-install-${UUID.randomUUID()}.tmp")
        try { temporary.outputStream().use { it.write(bytes); it.fd.sync() }; Os.rename(temporary.absolutePath, target.absolutePath) }
        finally { temporary.delete() }
    }
}
