// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.core.CompiledSchemaAlgebra
import com.liyu.core.LocalSchemaDeployment
import com.liyu.core.LocalSchemaFiles
import com.liyu.core.SchemaPatchTransactions
import com.liyu.core.data.UserDataManager
import com.liyu.daemon.RimeDaemon
import com.liyu.daemon.RimeSession
import com.liyu.util.appContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.UUID

/** The selected schema's owned block is the source of truth, including legacy installations. */
object FuzzyPinyinIntegration {
    private val patcher by lazy {
        FuzzyPinyinPatch(appContext.assets.open("fuzzy_profiles.txt").bufferedReader().use { it.readText() })
    }

    /**
     * @param rules 当前方案里真实写着的模糊音规则表；旧版块被读成八对时，它仍是旧规则，
     *   部署时的 algebra 前缀比对必须用它，而不是新语义的规则。
     */
    data class State(
        val schemaId: String,
        val pairs: Set<FuzzyPair>,
        val rules: List<String>,
        val canEdit: Boolean,
    )

    suspend fun read(): State =
        withContext(Dispatchers.IO) {
            withSession {
                val schema = awaitSchema()
                SchemaPatchTransactions.withSchema(schema) {
                    check(awaitSchema() == schema) { "输入方案已切换，请重新打开本页" }
                    val root = LocalSchemaFiles.userRoot()
                    val file = LocalSchemaFiles.custom(schema, root)
                    val block = patcher.readBlock(SchemaPatchTransactions.read(file).asYaml())
                    State(schema, block.pairs, block.rules, !UserDataManager.useExternalSync())
                }
            }
        }

    suspend fun apply(expected: State, pairs: Set<FuzzyPair>): State =
        withContext(Dispatchers.IO + NonCancellable) {
            check(expected.canEdit) { "外部目录模式下只能查看模糊音设置" }
            LocalSchemaFiles.requireAppStorage()
            val root = LocalSchemaFiles.userRoot()
            withSession {
                val schema = awaitSchema()
                check(schema == expected.schemaId) { "输入方案已切换，请重新打开本页" }
                SchemaPatchTransactions.withSchema(schema) {
                    LocalSchemaFiles.requireAppStorage()
                    LocalSchemaFiles.requireSameRoot(root)
                    check(awaitSchema() == schema) { "输入方案已切换，请重新打开本页" }
                    val file = LocalSchemaFiles.custom(schema, root)
                    val before = SchemaPatchTransactions.read(file)
                    val text = before.asYaml()
                    // 以事务里读到的真实块为准：旧版块写成八对语义后，规则表仍是旧的那一份。
                    val applied = patcher.readBlock(text)
                    check(applied.pairs == expected.pairs) { "模糊音配置已更新，请重新打开本页" }
                    val result = patcher.patch(schema, text, pairs, hadFile = before != null)
                    if (result.changed) {
                        val compiled = LocalSchemaFiles.compiled(schema, root)
                        check(LocalSchemaFiles.regularOrAbsent(compiled)) { "当前方案尚未部署" }
                        val beforeAlgebra = CompiledSchemaAlgebra.read(compiled.readText())
                        val afterAlgebra = CompiledSchemaAlgebra.replacing(
                            beforeAlgebra, applied.rules, patcher.algebraFor(result.pairs),
                        )
                        deployFuzzyPatch(
                            previous = before,
                            next = result.customYaml.takeUnless { result.removesCreatedFile }?.encodeToByteArray(),
                            write = { previous, updated, restoring ->
                                SchemaPatchTransactions.replace(file, previous, updated) {
                                    LocalSchemaFiles.requireAppStorage(restoring)
                                    LocalSchemaFiles.requireSameRoot(root)
                                }
                            },
                        ) { bytes, restoring ->
                            val deployment = LocalSchemaDeployment(
                                schemaId = schema,
                                userRoot = root.absolutePath,
                                expectedSpellerAlgebra = if (restoring) beforeAlgebra else afterAlgebra,
                                expectedCustomYaml = bytes,
                                restoringOwnedWrite = restoring,
                            )
                            runOnReady { deployLocalConfig(deployment) }
                            LocalSchemaFiles.requireSameRoot(root)
                            check(SchemaPatchTransactions.read(file).matches(bytes)) {
                                "部署后自定义配置与待应用的配置不一致"
                            }
                        }
                    }
                    State(schema, result.pairs, result.rules, canEdit = true)
                }
            }
        }

    private suspend fun <T> withSession(action: suspend RimeSession.() -> T): T {
        val name = "fuzzy-pinyin-config-" + UUID.randomUUID()
        val session = RimeDaemon.createSession(name)
        return try {
            session.action()
        } finally {
            RimeDaemon.destroySession(name)
        }
    }

    private suspend fun RimeSession.awaitSchema(): String =
        withTimeout(60_000) {
            var schema = runOnReady { selectedSchemaId() }
            while (schema.isEmpty()) {
                delay(50)
                schema = runOnReady { selectedSchemaId() }
            }
            schema
        }

    private fun ByteArray?.asYaml(): String = this?.decodeToString(throwOnInvalidSequence = true).orEmpty()

    private fun ByteArray?.matches(other: ByteArray?): Boolean =
        if (other == null) this == null else this?.contentEquals(other) == true
}
