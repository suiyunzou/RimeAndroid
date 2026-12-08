/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.core

import com.liyu.ime.smart.TailCompletion
import com.liyu.ime.smart.T9InputEdit
import com.liyu.ime.smart.T9InputState
import com.liyu.ime.smart.T9EditResult
import kotlinx.coroutines.flow.SharedFlow
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.CompositionProto
import com.osfans.trime.core.SchemaItem
import com.osfans.trime.core.StatusProto
import com.liyu.ime.core.ConfirmedInput

data class TypingInputSnapshot(val input: ConfirmedInput?, val composition: CompositionProto)

interface RimeApi {
    val messageFlow: SharedFlow<RimeMessage<*>>

    val isReady: Boolean

    val schemaCached: RimeSchema

    val statusCached: StatusProto

    val compositionCached: CompositionProto

    val hasMenu: Boolean

    val paging: Boolean

    suspend fun isEmpty(): Boolean

    /** Capture raw input, byte caret, mode and composition identity in one native dispatcher task. */
    suspend fun typingInputSnapshot(afterKey: suspend RimeApi.() -> Unit = {}): TypingInputSnapshot?

    /** Process a consecutive run of unmodified lower-case soft keys. */
    suspend fun processPinyinLetters(letters: String): TypingInputSnapshot? = typingInputSnapshot {
        letters.forEach { processKey(it.code) }
    }

    /** Process the actual letter, with optional evidence of a neighboring key's edge. */
    suspend fun processPinyinLetterWithEdge(letter: Char, alternate: Char): TypingInputSnapshot? =
        processPinyinLetters(letter.toString())

    /**
     * Same as [processPinyinLetterWithEdge], plus how suspicious that pair is.
     *
     * [cost] is hundredths of one repair point (1..100), 0 = no evidence; an
     * implementation that predates the cost ignores it, which is the intended
     * degradation.
     */
    suspend fun processPinyinLetterWithEdgeCost(
        letter: Char,
        alternate: Char,
        cost: Int,
    ): TypingInputSnapshot? = processPinyinLetterWithEdge(letter, alternate)

    /** Break the append-only lineage before any queued operation other than typing. */
    suspend fun invalidatePinyinCandidateFrame() = Unit

    suspend fun deploy()
    suspend fun deployLocalConfig(request: LocalSchemaDeployment)

    suspend fun updateConfig()

    suspend fun syncUserData(): Boolean

    suspend fun processKey(
        value: Int,
        modifiers: UInt = 0u,
        isVirtual: Boolean = true,
    ): Boolean

    suspend fun processKey(
        value: KeyValue,
        modifiers: KeyModifiers,
        isVirtual: Boolean = true,
    ): Boolean

    suspend fun simulateKeySequence(
        sequence: String,
    ): Boolean

    /** Send one protected uppercase letter to a compatible Chinese schema. */
    suspend fun processVerbatimLetter(letter: Char): Boolean

    suspend fun selectCandidate(idx: Int, global: Boolean): Boolean

    suspend fun deleteCandidate(idx: Int, global: Boolean): Boolean

    suspend fun selectCandidateIfCurrent(idx: Int, expected: CandidateContext): Boolean =
        if (expected.matches(compositionCached, schemaCached.schemaId)) selectCandidate(idx, true) else false

    /** A configured explicit index action uses the currently displayed native page. */
    suspend fun selectCandidateOnCurrentPageIfCurrent(idx: Int, expected: CandidateContext): Boolean

    suspend fun selectCandidateIfCurrent(selection: CandidateSelection): Boolean {
        // Only the native implementation can verify a page-local index atomically.
        if (selection.index < 0 || selection.page != null) return false
        val candidate = getCandidatesIfCurrent(selection.index, 1, selection.context)?.firstOrNull()
        return selection.matches(compositionCached, schemaCached.schemaId, candidate) &&
            selectCandidateIfCurrent(selection.index, selection.context)
    }

    /** Resolve the tapped frame through any ordinary letters appended since it was rendered. */
    suspend fun selectDisplayedCandidate(selection: CandidateSelection): Boolean = selectCandidateIfCurrent(selection)

    suspend fun pageDisplayedCandidates(backward: Boolean, expected: CandidateContext?): Boolean =
        if (expected == null || expected.matches(compositionCached, schemaCached.schemaId)) {
            changeCandidatePage(backward)
        } else {
            false
        }

    suspend fun deleteCandidateIfCurrent(idx: Int, expected: CandidateContext): Boolean =
        if (expected.matches(compositionCached, schemaCached.schemaId)) deleteCandidate(idx, true) else false

    suspend fun deleteCandidateIfCurrent(selection: CandidateSelection): Boolean {
        if (selection.index < 0 || selection.page != null) return false
        val candidate = getCandidatesIfCurrent(selection.index, 1, selection.context)?.firstOrNull()
        return selection.matches(compositionCached, schemaCached.schemaId, candidate) &&
            deleteCandidateIfCurrent(selection.index, selection.context)
    }

    suspend fun changeCandidatePage(backward: Boolean): Boolean

    suspend fun moveCursorPos(position: Int)

    /** A tap on the visible preedit; schemas may expand encoded input for display. */
    suspend fun movePreeditCursorPos(position: Int) = moveCursorPos(position)

    suspend fun availableSchemata(): Array<SchemaItem>

    suspend fun enabledSchemata(): Array<SchemaItem>

    suspend fun setEnabledSchemata(schemaIds: Array<String>): Boolean

    suspend fun selectedSchemata(): Array<SchemaItem>

    suspend fun selectedSchemaId(): String

    suspend fun selectSchema(schemaId: String): Boolean

    suspend fun currentSchema(): RimeSchema

    suspend fun commitComposition(): Boolean

    /** Commit confirmed segments plus remaining raw input, without an unhandled Enter fallback. */
    suspend fun commitRawInput(): Boolean

    suspend fun clearComposition()

    suspend fun getRawInput(): String

    /** One native-dispatcher transaction: no candidate tap can interleave a nine-key rewrite. */
    suspend fun editT9Input(state: T9InputState, edit: T9InputEdit): T9EditResult

    suspend fun getRawCaret(): Int = getRawInput().toByteArray(Charsets.UTF_8).size

    suspend fun setRuntimeOption(
        option: String,
        value: Boolean,
    )

    suspend fun getRuntimeOption(option: String): Boolean

    suspend fun setNullInputType(value: Boolean)

    suspend fun getCandidates(
        startIndex: Int,
        limit: Int,
    ): Array<CandidateProto>

    suspend fun getCandidatesIfCurrent(startIndex: Int, limit: Int, expected: CandidateContext): Array<CandidateProto>? =
        if (expected.matches(compositionCached, schemaCached.schemaId)) getCandidates(startIndex, limit) else null

    suspend fun findTailCompletion(
        expected: CandidateContext,
        prior: Map<String, Int>,
        primary: Array<String>,
        isCurrent: () -> Boolean,
    ): TailCompletion.Suggestion?
    suspend fun commitTailCompletion(
        expected: CandidateContext,
        suggestion: TailCompletion.Suggestion,
        isCurrent: () -> Boolean,
    ): Boolean
    suspend fun setCandidatePagingMode(enabled: Boolean)

    /** Number memory: digit strings the user committed or pasted. */
    suspend fun configureNumberMemory(
        maxEntries: Int,
        expireDays: Int,
        halfLifeDays: Int,
        minLength: Int,
    )

    suspend fun upsertNumberMemory(text: String, fromClipboard: Boolean): Boolean

    suspend fun listNumberMemory(): List<NumberMemoryItem>

    suspend fun deleteNumberMemory(key: String): Boolean

    suspend fun clearNumberMemory()
}

/** One remembered digit string, as reported by the native store. */
data class NumberMemoryItem(
    val key: String,
    val raw: String,
    val lastUsed: Long,
    val useCount: Int,
    val fromClipboard: Boolean,
)
