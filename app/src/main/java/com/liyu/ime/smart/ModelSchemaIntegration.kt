package com.liyu.ime.smart

import com.liyu.core.SchemaPatchTransactions
import com.liyu.core.data.DataManager
import com.liyu.daemon.RimeDaemon
import java.io.File
import java.util.UUID

object ModelSchemaIntegration {
    suspend fun ensureConfigured() {
        val name = "model-schema-installer-" + UUID.randomUUID()
        val session = RimeDaemon.createSession(name)
        try {
            val schema = session.runOnReady { selectedSchemaId() }
            SchemaPatchTransactions.withSchema(schema) {
                check(session.runOnReady { selectedSchemaId() } == schema) { "当前输入方案已切换" }
                val root = DataManager.userDataDir
                val custom = File(root, "$schema.custom.yaml")
                val original = SchemaPatchTransactions.read(custom)
                val before = original?.decodeToString()?.replace("\r\n", "\n") ?: "patch:\n"
                if (before.contains("wanxiang-lts-zh-hans")) return@withSchema
                require(Regex("(?m)^patch:[ \\t]*$").containsMatchIn(before)) { "当前方案不支持自动接入模型，原配置未改动" }
                require(!before.contains("grammar/language:")) { "当前方案已配置其他模型，请先移除原模型配置" }
                val after = before.replaceFirst(
                    Regex("(?m)^patch:[ \\t]*$"),
                    "patch:\n  grammar/language: wanxiang-lts-zh-hans" +
                        if (before.contains("translator/contextual_suggestions:")) "" else "\n  translator/contextual_suggestions: true",
                ).encodeToByteArray()
                val backup = File(root, "$schema.custom.before-model-manager.yaml")
                if (original != null && !backup.exists()) custom.copyTo(backup)
                SchemaPatchTransactions.replace(custom, original, after)
                try {
                    session.runOnReady { deploy() }
                } catch (error: Exception) {
                    try {
                        SchemaPatchTransactions.replace(custom, after, original)
                    } catch (rollback: Exception) {
                        error.addSuppressed(rollback)
                    }
                    throw error
                }
            }
        } finally {
            RimeDaemon.destroySession(name)
        }
    }
}
