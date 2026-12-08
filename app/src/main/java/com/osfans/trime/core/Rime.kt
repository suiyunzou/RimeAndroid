/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

import com.liyu.core.Rime as RimeRuntime
import java.nio.ByteBuffer

/** JNI entry points for the bundled librime_jni binary. The class and method names are its ABI. */
internal object Rime {
    init {
        System.loadLibrary("rime_jni")
    }

    fun ensureLoaded() = Unit

    @JvmStatic
    external fun startupRime(
        sharedDir: String,
        userDir: String,
        versionName: String,
        fullCheck: Boolean,
    )

    @JvmStatic
    external fun exitRime()

    @JvmStatic
    external fun deployRimeSchemaFile(schemaFile: String): Boolean

    @JvmStatic
    external fun deployRimeConfigFile(
        fileName: String,
        versionKey: String,
    ): Boolean

    @JvmStatic
    external fun syncRimeUserData(): Boolean

    @JvmStatic
    external fun processRimeKey(
        keycode: Int,
        mask: Int,
    ): Boolean

    @JvmStatic
    external fun commitRimeComposition(): Boolean

    @JvmStatic
    external fun clearRimeComposition()

    @JvmStatic
    external fun getRimeCommit(): CommitProto

    @JvmStatic
    external fun getRimeContext(): ContextProto

    @JvmStatic
    external fun getRimeStatus(): StatusProto

    @JvmStatic
    external fun setRimeOption(
        option: String,
        value: Boolean,
    )

    @JvmStatic
    external fun getRimeOption(option: String): Boolean

    @JvmStatic
    external fun getRimeSchemaList(): Array<SchemaItem>

    @JvmStatic
    external fun getCurrentRimeSchema(): String

    @JvmStatic
    external fun selectRimeSchema(schemaId: String): Boolean

    @JvmStatic
    external fun simulateRimeKeySequence(keySequence: String): Boolean

    @JvmStatic
    external fun getRimeRawInput(): String

    @JvmStatic
    external fun getRimeCaretPos(): Int

    @JvmStatic
    external fun setRimeCaretPos(caretPos: Int)

    @JvmStatic
    external fun selectRimeCandidate(index: Int, global: Boolean): Boolean

    @JvmStatic
    external fun deleteRimeCandidate(index: Int, global: Boolean): Boolean

    @JvmStatic
    external fun changeRimeCandidatePage(backward: Boolean): Boolean

    @JvmStatic
    external fun getAvailableRimeSchemaList(): Array<SchemaItem>

    @JvmStatic
    external fun getSelectedRimeSchemaList(): Array<SchemaItem>

    @JvmStatic
    external fun selectRimeSchemas(schemaIds: Array<String>): Boolean

    @Deprecated("批量候选改走 getRimeCandidateStream 的零拷贝 ByteBuffer")
    @JvmStatic
    external fun getRimeCandidates(
        startIndex: Int,
        limit: Int,
    ): Array<CandidateProto>

    /**
     * Bulk candidates as a read-only direct [ByteBuffer]: one 40-byte header,
     * `record_count` 40-byte records, then the UTF-8 text blob. All little
     * endian.
     *
     * The buffer points into a native arena that the next call overwrites, so
     * it must be read within the same key cycle and never kept across keys.
     * Never null: an empty result yields a valid header with `record_count` 0.
     */
    @JvmStatic
    external fun getRimeCandidateStream(
        startIndex: Int,
        limit: Int,
    ): ByteBuffer

    /**
     * Commit, composition and status for the bulk path; carries no candidates.
     */
    @JvmStatic
    external fun getRimeSnapshot(): RimeSnapshotProto

    @JvmStatic
    external fun getRimeResponse(pagingMode: Boolean): RimeResponse

    // number memory
    @JvmStatic
    external fun setNumberMemoryDirectory(directory: String)

    @JvmStatic
    external fun configureNumberMemory(
        maxEntries: Int,
        expireDays: Int,
        halfLifeDays: Int,
        minLength: Int,
    )

    @JvmStatic
    external fun upsertNumberMemory(text: String, source: Int): Boolean

    @JvmStatic
    external fun listNumberMemory(): Array<String>

    @JvmStatic
    external fun deleteNumberMemory(key: String): Boolean

    @JvmStatic
    external fun clearNumberMemory()

    @JvmStatic
    fun handleRimeMessage(type: Int, params: Array<Any>) = RimeRuntime.handleRimeMessage(type, params)
}
