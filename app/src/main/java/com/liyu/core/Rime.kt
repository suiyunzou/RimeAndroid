/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.core

import com.liyu.ime.BuildConfig
import com.liyu.core.data.DataManager
import com.liyu.core.data.UserDataManager
import com.liyu.data.opencc.OpenCCDictManager
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.core.ConfirmedInput
import com.liyu.ime.core.InlinePreeditMode
import com.liyu.ime.smart.OfflinePrivacyPolicy
import com.liyu.ime.smart.TailCompletion
import com.liyu.ime.smart.TailCompletionNative
import com.liyu.ime.smart.T9InputEdit
import com.liyu.ime.smart.T9InputState
import com.liyu.ime.smart.T9EditResult
import com.liyu.ime.smart.T9ConfirmedPrefix
import com.liyu.ime.smart.SmartLanguageOptions
import com.liyu.ime.smart.SpaceKeyLabel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.minutes
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.Candidates
import com.osfans.trime.core.CommitProto
import com.osfans.trime.core.CompositionProto
import com.osfans.trime.core.ContextProto
import com.osfans.trime.core.RimeKeyEvent
import com.osfans.trime.core.RimeResponse
import com.osfans.trime.core.RimeSnapshotProto
import com.osfans.trime.core.SchemaItem
import com.osfans.trime.core.StatusProto
import com.osfans.trime.core.Rime as NativeRime

/**
 * 批量候选一次取多少条。
 *
 * 首屏取一页半：原生单次读上限是 64 条，滑动加载每次 32 条，所以这里只是
 * 「首屏先拿多少」。取 16 时输入两三个音节后菜单很快被一屏用尽，用户必须
 * 先滑动才会看到后面的单字/词组候选；30 条左右刚好覆盖一次按键后的常用
 * 候选范围，又不至于让首帧构造过多 String。
 */
private const val BULK_CANDIDATE_LIMIT = 32

/**
 * Rime JNI and instance methods
 *
 * @see [librime](https://github.com/rime/librime)
 */
class Rime :
    RimeApi,
    RimeLifecycleOwner {
    private val lifecycleRegistry = RimeLifecycleRegistry()
    override val lifecycle get() = lifecycleRegistry

    override val messageFlow = messageFlow_.asSharedFlow()

    override val isReady: Boolean
        get() = lifecycle.currentState == RimeLifecycle.State.READY

    @Volatile
    override var schemaCached = RimeSchema(".default")
        private set

    override var statusCached = StatusProto()
        private set

    @Volatile
    override var compositionCached = CompositionProto()
        private set

    // Native preedit before inline mode can hide it from the keyboard UI.
    private var nativePreedit = CompositionProto()
    private var candidateFrame: CandidateContext? = null
    private var appendGeneration = 0L
    private var responseSeq = 0L

    /** Shared with every published page so the renderer can compare response ids. */
    private val displayStamp = CandidateDisplayStamp()
    private var supportsPinyinBatch: Boolean? = null
    private var supportsPinyinEdge: Boolean? = null

    override var hasMenu: Boolean = false
        private set

    override var paging: Boolean = false
        private set

    private val dispatcher =
        RimeDispatcher(
            object : RimeDispatcher.RimeController {
                override fun nativeStartup() {
                    clearCandidateLineage()
                    supportsPinyinBatch = null
                    supportsPinyinEdge = null
                    startRime(false)
                    lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_READY)
                }

                override fun nativeFinalize() {
                    exitRime()
                }
            },
        )

    private val lock = Mutex()

    private val inlinePreeditMode by AppPrefs.defaultInstance().general.inlinePreeditMode
    private val showAsciiSwitchTips by AppPrefs.defaultInstance().general.asciiSwitchTips

    private var asciiSwitchTipsJob: Job? = null
    private var isNullInputType = true
    private var lastAsciiTipsText = ""
    private var pagingMode = false
    private val flypyPrefs by lazy { com.liyu.ime.smart.FlypyPrefs(com.liyu.util.appContext) }

    init {
        if (lifecycle.currentState != RimeLifecycle.State.STOPPED) {
            throw IllegalStateException("Rime has already been created!")
        }
    }

    private suspend inline fun <T> withRimeContext(crossinline block: suspend () -> T): T = withContext(dispatcher) {
        block()
    }

    override suspend fun isEmpty(): Boolean = withRimeContext {
        getCurrentRimeSchema() == ".default" // 無方案
    }

    override suspend fun deploy() = deployConfig(null)

    override suspend fun deployLocalConfig(request: LocalSchemaDeployment) = deployConfig(request)

    private suspend fun deployConfig(request: LocalSchemaDeployment?): Unit = lock.withLock {
        val root = request?.let { File(it.userRoot) }
        if (request == null) {
            UserDataManager.sync()
        } else {
            LocalSchemaFiles.requireAppStorage(request.restoringOwnedWrite)
            LocalSchemaFiles.requireSameRoot(checkNotNull(root))
        }
        val deployStarted = AtomicBoolean(false)
        val deployFinished = CompletableDeferred<Boolean>()
        val deployHandler: (RimeMessage<*>) -> Unit = { message ->
            if (message is RimeMessage.DeployMessage) {
                when (message.data) {
                    RimeMessage.DeployMessage.State.Start -> deployStarted.set(true)
                    RimeMessage.DeployMessage.State.Success -> {
                        if (deployStarted.get()) deployFinished.complete(true)
                    }
                    RimeMessage.DeployMessage.State.Failure -> {
                        if (deployStarted.get()) deployFinished.complete(false)
                    }
                }
            }
        }
        try {
            withRimeContext {
                val compiled =
                    if (request == null || root == null) {
                        null
                    } else {
                        LocalSchemaFiles.requireAppStorage(request.restoringOwnedWrite)
                        verifyLocalSchemaSource(request, root)
                        check(request.restoringOwnedWrite || getCurrentRimeSchema() == request.schemaId) {
                            "输入方案已切换，未部署模糊音"
                        }
                        LocalSchemaFiles.compiled(request.schemaId, root).takeIf(LocalSchemaFiles::regularOrAbsent)
                    }
                // Finalization joins any old maintenance; don't register until that worker is gone.
                exitRime()
                try {
                    if (compiled != null && request != null && root != null) {
                        // Invalidate only this generated config to bypass the seconds-based cache.
                        check(LocalSchemaFiles.compiled(request.schemaId, root) == compiled)
                        check(!LocalSchemaFiles.regularOrAbsent(compiled) || compiled.delete()) {
                            "无法使旧方案配置失效"
                        }
                    }
                } finally {
                    registerRimeMessageHandler(deployHandler)
                    startRime(true)
                }
            }
            val success =
                withContext(Dispatchers.IO) {
                    withTimeout(5.minutes) {
                        deployFinished.await()
                    }
                }
            check(success) { "Rime deploy failed" }
            if (request != null && root != null) {
                withContext(Dispatchers.IO) {
                    LocalSchemaFiles.requireAppStorage(request.restoringOwnedWrite)
                    verifyLocalSchemaSource(request, root)
                    val compiled = LocalSchemaFiles.compiled(request.schemaId, root)
                    check(LocalSchemaFiles.regularOrAbsent(compiled) &&
                        CompiledSchemaAlgebra.read(compiled.readText()) == request.expectedSpellerAlgebra) {
                        "已部署方案的拼写规则与目标不一致"
                    }
                }
            }
        } finally {
            unregisterRimeMessageHandler(deployHandler)
        }
    }

    private fun verifyLocalSchemaSource(request: LocalSchemaDeployment, root: File) {
        val source = LocalSchemaFiles.custom(request.schemaId, root)
        val observed = SchemaPatchTransactions.read(source)
        val expected = request.expectedCustomYaml
        check(if (expected == null) observed == null else observed?.contentEquals(expected) == true) {
            "自定义文件已变更"
        }
    }

    override suspend fun updateConfig() = lock.withLock {
        withRimeContext {
            exitRime()
            startRime(false)
        }
    }

    override suspend fun syncUserData(): Boolean = lock.withLock {
        UserDataManager.sync()
        // RimeSyncUserData schedules maintenance asynchronously and returns once the
        // worker is started. Wait for DeployMessage so callers (e.g. export) only
        // proceed after sync/<installation_id>/ has been written.
        val syncFinished = CompletableDeferred<Boolean>()
        val syncHandler: (RimeMessage<*>) -> Unit = { message ->
            if (message is RimeMessage.DeployMessage) {
                when (message.data) {
                    RimeMessage.DeployMessage.State.Success -> syncFinished.complete(true)
                    RimeMessage.DeployMessage.State.Failure -> syncFinished.complete(false)
                    else -> {}
                }
            }
        }
        registerRimeMessageHandler(syncHandler)
        val syncOk =
            try {
                val started = withRimeContext { syncRimeUserData() }
                if (!started) {
                    false
                } else {
                    withContext(Dispatchers.IO) {
                        withTimeout(5.minutes) {
                            syncFinished.await()
                        }
                    }
                }
            } finally {
                unregisterRimeMessageHandler(syncHandler)
            }
        // Mirror the local user data dir back to the external tree, so the
        // userdb dumps written by the maintenance above are pushed out.
        return syncOk && UserDataManager.sync()
    }

    override suspend fun processKey(
        value: Int,
        modifiers: UInt,
        isVirtual: Boolean,
    ): Boolean = withRimeContext {
        processKeyInner(value, modifiers.toInt(), isVirtual)
    }

    override suspend fun processKey(
        value: KeyValue,
        modifiers: KeyModifiers,
        isVirtual: Boolean,
    ): Boolean = withRimeContext {
        processKeyInner(value.value, modifiers.toInt(), isVirtual)
    }

    override suspend fun typingInputSnapshot(afterKey: suspend RimeApi.() -> Unit): TypingInputSnapshot? =
        withRimeContext {
            // Do not catch or reinterpret failures from the pre-existing input handler.
            afterKey(this@Rime)
            captureTypingSnapshot()
        }

    private fun captureTypingSnapshot(): TypingInputSnapshot? = try {
        TypingInputSnapshot(pinyinInput(getRimeStatus()), compositionCached)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Timber.w(failure, "Unable to read typing preview state")
        null
    }

    private fun pinyinInput(status: StatusProto, preedit: CompositionProto = nativePreedit): ConfirmedInput? {
        if (status.isDisabled || status.isAsciiMode || status.schemaId != "wanxiang") return null
        val input = ConfirmedInput(getRimeRawInput(), getRimeCaretPos(), status.schemaId, false, preedit.preedit)
        return input.takeIf { it.isUnconverted(preedit.preedit, preedit.selStart) }
    }

    override suspend fun processPinyinLetters(letters: String): TypingInputSnapshot? = withRimeContext {
        if (letters.isEmpty()) return@withRimeContext captureTypingSnapshot()
        val before = if (letters.length > 1) pinyinInput(getRimeStatus()) else null
        if (before != null && !before.raw.startsWith('v') && !OfflinePrivacyPolicy.sensitiveEditor &&
            letters.all { it in 'a'..'z' && it != 'v' } && tryPinyinBatch(letters, before.raw)
        ) {
            return@withRimeContext emitTypingResponse(before.raw + letters)
        }
        var snapshot: TypingInputSnapshot? = null
        for (letter in letters) snapshot = processPinyinLetter(letter)
        snapshot
    }

    override suspend fun processPinyinLetterWithEdge(letter: Char, alternate: Char): TypingInputSnapshot? =
        processPinyinLetterWithEdgeCost(letter, alternate, 0)

    override suspend fun processPinyinLetterWithEdgeCost(
        letter: Char,
        alternate: Char,
        cost: Int,
    ): TypingInputSnapshot? = withRimeContext {
        if (letter in 'a'..'z' && letter != 'v' && alternate in 'a'..'z' && alternate != letter &&
            !OfflinePrivacyPolicy.sensitiveEditor && getRimeOption("smart_correction")
        ) {
            val input = pinyinInput(getRimeStatus())
            if (input != null && !input.raw.startsWith('v') && pinyinEdgeSupported()) {
                // Send the arm and the actual key in the same native task. Only the actual key publishes a response.
                processRimeKey(pinyinEdgeMessage(letter, alternate, cost), 0)
            }
        }
        processPinyinLetter(letter)
    }

    /**
     * `PINYIN_EDGE_BASE + cost*676 + typed*26 + alternate`.
     *
     * The cost field is a pure extension of the three bytes that were already
     * there: cost 0 produces exactly the code this app has always sent, so an old
     * library decodes the same hint it always did, and a cost above 0 makes an old
     * library read the code as out of range and drop the evidence silently
     * (`ClearRepair`) instead of misreading it.
     */
    private fun pinyinEdgeMessage(letter: Char, alternate: Char, cost: Int): Int =
        PINYIN_EDGE_BASE + cost.coerceIn(0, PINYIN_EDGE_COST_BUCKETS - 1) * 676 +
            (letter - 'a') * 26 + (alternate - 'a')

    private fun pinyinEdgeSupported(): Boolean = supportsPinyinEdge ?: runCatching {
        pinyinBatchSupported() && RimeConfig.openSchema("wanxiang").use { config ->
            val translators = config.getList("engine/translators", RimeConfig::getString)
            "liyu_strict_local_repair" in translators || "lua_translator@*strict_local_repair" in translators
        }
    }.getOrDefault(false).also { supportsPinyinEdge = it }

    private fun tryPinyinBatch(letters: String, rawBefore: String? = null): Boolean {
        if (!pinyinBatchSupported() || !processRimeKey(PINYIN_BATCH_START, 0)) return false
        val before = rawBefore ?: getRimeRawInput()
        var allAccepted = true
        for (letter in letters) {
            if (!processRimeKey(letter.code, 0)) {
                allAccepted = false
                break
            }
        }
        if (allAccepted && processRimeKey(PINYIN_BATCH_END_BASE + letters.length, 0)) return true
        processRimeKey(PINYIN_BATCH_CANCEL, 0)
        val current = getRimeRawInput()
        if (current == before) return false
        // A processor outside the batch may have consumed real keys. Never send
        // those again or overwrite a context that no longer shares the input prefix.
        val applied = current.removePrefix(before)
        if (current.startsWith(before) && letters.startsWith(applied)) {
            letters.drop(applied.length).forEach { processKeyInner(it.code, 0, isVirtual = true) }
        } else {
            Timber.w("Unable to recover an interrupted pinyin batch")
        }
        return true
    }

    private fun pinyinBatchSupported(): Boolean =
        supportsPinyinBatch ?: RimeConfig.openSchema("wanxiang").use { config ->
            // Positional reads reject conditional/map components. getList drops them.
            val compatible = PINYIN_PROCESSORS.withIndex().all { (index, allowed) ->
                config.getString("engine/processors/@$index") in allowed
            } &&
                config.allowsPinyinBatchKeys() && RimeConfig.openConfig("default").use { it.allowsPinyinBatchKeys() }
            compatible.also { supportsPinyinBatch = it }
        }

    private fun RimeConfig.allowsPinyinBatchKeys(): Boolean =
        ('a'..'z').none { getString("ascii_composer/bindings/$it") != null } &&
            getList("switcher/hotkeys", RimeConfig::getString).none { it.length == 1 && it[0] in 'a'..'z' }

    override suspend fun invalidatePinyinCandidateFrame() = withRimeContext { clearCandidateLineage() }

    private fun clearCandidateLineage() {
        candidateFrame = null
        appendGeneration++
    }

    override suspend fun simulateKeySequence(sequence: String): Boolean = withRimeContext {
        Timber.d("simulateKeySequence: $sequence")
        if (simulateRimeKeySequence(sequence)) {
            val commit = getRimeCommit()
            val input = getRimeRawInput()
            if (!commit.text.isNullOrEmpty() || input.isNotEmpty()) {
                emitResponse(commit)
                true
            } else {
                emitResponse(CommitProto(sequence))
                false
            }
        } else {
            false
        }.also { Timber.d("simulateKeySequence ${if (it) "success" else "failed"}") }
    }

    override suspend fun processVerbatimLetter(letter: Char): Boolean = withRimeContext {
        if (letter !in 'A'..'Z' || schemaCached.schemaId != "wanxiang" || statusCached.isAsciiMode) {
            return@withRimeContext false
        }
        // Unicode private-use keysyms are reserved for the Wanxiang Lua processor.
        // If an older or custom schema lacks it, leave ordinary key handling to the caller.
        val handled = processRimeKey(0x0100e000 + (letter - 'A'), 0)
        if (handled) emitResponse()
        handled
    }

    override suspend fun selectCandidate(idx: Int, global: Boolean): Boolean = withRimeContext {
        selectRimeCandidate(idx, global).also { emitResponse() }
    }

    override suspend fun deleteCandidate(idx: Int, global: Boolean): Boolean = withRimeContext {
        deleteRimeCandidate(idx, global).also { emitResponse() }
    }

    override suspend fun selectCandidateIfCurrent(idx: Int, expected: CandidateContext): Boolean = withRimeContext {
        if (!expected.matches(compositionCached, schemaCached.schemaId)) false
        else selectRimeCandidate(idx, true).also { emitResponse() }
    }

    override suspend fun selectCandidateOnCurrentPageIfCurrent(idx: Int, expected: CandidateContext): Boolean =
        withRimeContext {
            if (idx < 0 || !expected.matches(compositionCached, schemaCached.schemaId)) return@withRimeContext false
            val page = candidatePageForSelection() ?: return@withRimeContext false
            if (page.candidates.getOrNull(idx) == null) return@withRimeContext false
            selectRimeCandidate(idx, false).also { emitResponse() }
        }

    override suspend fun selectCandidateIfCurrent(selection: CandidateSelection): Boolean = withRimeContext {
        if (!candidateSelectionIsCurrent(selection)) false
        else selectRimeCandidate(selection.index, selection.page == null).also { emitResponse() }
    }

    override suspend fun selectDisplayedCandidate(selection: CandidateSelection): Boolean = withRimeContext {
        val displayedResponseId = displayStamp.responseId
        val matched = selection.context.matches(compositionCached, schemaCached.schemaId)
        val selected = if (matched) {
            candidateSelectionIsCurrent(selection) &&
                selectRimeCandidate(selection.index, selection.page == null)
        } else {
            selectFromAppendPrefix(selection)
        }
        // One response per tap: the engine state changed, so the strip must be given the
        // menu that belongs to it. A successful pick publishes the leftover menu; a
        // rejected tap still re-reads the engine (a genuine refresh, never a replay of the
        // page that was on screen) so the strip cannot keep describing an older response.
        if (displayStamp.responseId == displayedResponseId) emitResponse()
        com.liyu.ime.smart.FastTypeTrace.log(
            "cand select idx=${selection.index} text=${selection.text} matched=$matched " +
                "selected=$selected shown=${selection.context.isCurrentPage()} -> page=${displayStamp.responseId}",
        )
        selected
    }

    override suspend fun pageDisplayedCandidates(backward: Boolean, expected: CandidateContext?): Boolean = withRimeContext {
        val displayedResponseId = displayStamp.responseId
        try {
            if (expected != null && !expected.matches(compositionCached, schemaCached.schemaId) && appendedSince(expected) == null) {
                return@withRimeContext false
            }
            changeRimeCandidatePage(backward).also { emitResponse() }
        } finally {
            if (displayStamp.responseId == displayedResponseId) emitResponse()
        }
    }

    private fun appendedSince(expected: CandidateContext): String? {
        val current = candidateFrame ?: return null
        val raw = current.appendedInput ?: return null
        val prefix = expected.appendedInput ?: return null
        return raw.takeIf {
            expected.appendGeneration == current.appendGeneration &&
                current.matches(compositionCached, schemaCached.schemaId) && expected.schemaId == current.schemaId &&
                prefix.isNotEmpty() && raw.length > prefix.length && raw.startsWith(prefix) &&
                raw == getRimeRawInput() && raw.length == getRimeCaretPos()
        }
    }

    private fun selectFromAppendPrefix(selection: CandidateSelection): Boolean {
        if (selection.index < 0 || selection.comment == null || selection.page?.hasPrevPage == true) return false
        val raw = appendedSince(selection.context) ?: return false
        val prefix = checkNotNull(selection.context.appendedInput)
        val suffix = raw.substring(prefix.length)
        if (suffix.length > PINYIN_PARK_LIMIT || !pinyinBatchSupported() ||
            !processRimeKey(PINYIN_PARK_BASE + suffix.length, 0)
        ) return false
        var pendingCommit: CommitProto? = null
        try {
            if (getRimeRawInput() != prefix || getRimeCaretPos() != prefix.length) return false
            val matches = if (selection.page == null) {
                selection.matchesCandidate(readCandidateStream(selection.index, 1).toProtos().firstOrNull())
            } else {
                val response = getRimeResponse(true)
                pendingCommit = response.commit.takeUnless { it.text.isNullOrEmpty() }
                pendingCommit == null && response.candidates == selection.page &&
                    selection.matchesCandidate(response.candidates.candidates.getOrNull(selection.index))
            }
            val selected = matches && selectRimeCandidate(selection.index, selection.page == null)
            if (selected) pendingCommit = getRimeCommit().takeUnless { it.text.isNullOrEmpty() }
            return selected
        } finally {
            // Selection may commit the prefix. Save that commit before decoding the held tail.
            if (pendingCommit != null || !processRimeKey(PINYIN_PARK_RESTORE, 0)) {
                for (letters in suffix.chunked(PINYIN_BATCH_LIMIT)) {
                    if (!tryPinyinBatch(letters)) {
                        pendingCommit?.let { emitResponse(it) }
                        pendingCommit = null
                        letters.forEach { processKeyInner(it.code, 0, isVirtual = true) }
                    }
                }
            }
            emitResponse(pendingCommit)
        }
    }

    private fun candidateSelectionIsCurrent(selection: CandidateSelection): Boolean {
        if (selection.index < 0 || !selection.context.matches(compositionCached, schemaCached.schemaId)) {
            return false
        }
        if (selection.page != null) {
            // The prebuilt JNI exposes page-local selection but no global page offset.
            // Re-read the actual native page in this dispatcher transaction rather than
            // guessing an offset from page size or the currently visible row count.
            return selection.matchesPage(compositionCached, schemaCached.schemaId, candidatePageForSelection())
        }
        // Query and select in one engine-dispatcher task. Compare the entire string:
        // gender, skin tone, variation selectors and ZWJ are part of the choice.
        val candidate = readCandidateStream(selection.index, 1).toProtos().firstOrNull()
        return selection.matches(compositionCached, schemaCached.schemaId, candidate)
    }

    private fun candidatePageForSelection(): Candidates.Paged? {
        val response = getRimeResponse(true)
        if (!response.commit.text.isNullOrEmpty()) {
            // Reading a response consumes its pending commit. Preserve it and reject
            // this click, which necessarily predates that unreported engine update.
            emitResponse(response.commit)
            return null
        }
        return response.candidates as? Candidates.Paged
    }

    override suspend fun deleteCandidateIfCurrent(idx: Int, expected: CandidateContext): Boolean = withRimeContext {
        if (!expected.matches(compositionCached, schemaCached.schemaId)) false
        else deleteRimeCandidate(idx, true).also { emitResponse() }
    }

    override suspend fun deleteCandidateIfCurrent(selection: CandidateSelection): Boolean = withRimeContext {
        if (!candidateSelectionIsCurrent(selection)) false
        else deleteRimeCandidate(selection.index, selection.page == null).also { emitResponse() }
    }

    override suspend fun changeCandidatePage(backward: Boolean): Boolean = withRimeContext {
        changeRimeCandidatePage(backward).also { emitResponse() }
    }

    override suspend fun moveCursorPos(position: Int) = withRimeContext {
        com.liyu.ime.smart.TypingBlackBox.noteCursorMove()
        setRimeCaretPos(position)
        emitResponse()
    }

    override suspend fun movePreeditCursorPos(position: Int) = withRimeContext {
        com.liyu.ime.smart.TypingBlackBox.noteCursorMove()
        val rawPosition = if (schemaCached.schemaId == com.liyu.ime.smart.FlypyLayout.SCHEMA_ID && flypyPrefs.fullPinyin) {
            com.liyu.ime.smart.FlypyPreedit.rawCaret(compositionCached.preedit.orEmpty(), getRimeRawInput(), position)
                ?: return@withRimeContext
        } else position
        setRimeCaretPos(rawPosition)
        emitResponse()
    }

    override suspend fun getRawCaret(): Int = withRimeContext { getRimeContext().caretPos }

    override suspend fun availableSchemata(): Array<SchemaItem> = withRimeContext { getAvailableRimeSchemaList() }

    override suspend fun enabledSchemata(): Array<SchemaItem> = withRimeContext { getSelectedRimeSchemaList() }

    override suspend fun setEnabledSchemata(schemaIds: Array<String>) = withRimeContext { selectRimeSchemas(schemaIds) }

    override suspend fun selectedSchemata(): Array<SchemaItem> = withRimeContext { getRimeSchemaList() }

    override suspend fun selectedSchemaId(): String = withRimeContext { getCurrentRimeSchema() }

    override suspend fun selectSchema(schemaId: String) = withRimeContext { selectRimeSchema(schemaId) }

    override suspend fun currentSchema(): RimeSchema = withRimeContext {
        RimeSchema(getCurrentRimeSchema())
    }

    override suspend fun commitComposition(): Boolean = withRimeContext { commitRimeComposition().also { if (it) emitResponse() } }

    override suspend fun commitRawInput(): Boolean = withRimeContext {
        val input = getRimeRawInput()
        if (input.isEmpty()) return@withRimeContext true
        val key = RimeConfig.openSchema(schemaCached.schemaId).use { config ->
            RawInputCommitBinding.resolve(
                config.getList("engine/processors", RimeConfig::getString),
                config.getString("editor/bindings/Return"),
                config.getList("key_binder/bindings") { getString("$it/accept") },
            )
        } ?: return@withRimeContext false
        // Return at a mid-composition caret can discard the unvisited suffix.
        // Move within the native context so confirmed segments stay native.
        val end = input.toByteArray(Charsets.UTF_8).size
        setRimeCaretPos(end)
        if (getRimeContext().caretPos != end) {
            emitResponse()
            return@withRimeContext false
        }
        val handled = processRimeKey(key, 0)
        emitResponse()
        handled && getRimeRawInput().isEmpty()
    }

    override suspend fun clearComposition() = withRimeContext {
        clearRimeComposition()
        emitResponse()
    }

    override suspend fun getRawInput(): String = withRimeContext {
        getRimeRawInput()
    }

    override suspend fun editT9Input(state: T9InputState, edit: T9InputEdit): T9EditResult = withRimeContext {
        val before = getRimeContext()
        val raw = before.input
        if (getCurrentRimeSchema() == "wanxiang_flypy") {
            return@withRimeContext T9EditResult(emptyList(), "", raw, false, before.composition.preedit.orEmpty(), state.syllables())
        }
        state.synchronize(before)
        if (edit == T9InputEdit.Refresh) return@withRimeContext T9EditResult(state.choices, state.lockedLabel, raw, preedit = before.composition.preedit.orEmpty(), syllables = state.syllables())
        val changed = when (edit) {
            is T9InputEdit.Append -> state.append(edit.digit)
            is T9InputEdit.Lock -> state.lock(edit.choice)
            is T9InputEdit.Retarget -> state.retarget(edit.index, edit.spelling)
            T9InputEdit.UndoRetarget -> state.undoRetarget() || state.backspace()
            T9InputEdit.Unlock -> state.unlock()
            T9InputEdit.Backspace -> state.backspace()
            T9InputEdit.Refresh -> false
        }
        if (!changed) {
            // Send the native key in this transaction; enqueuing CommonKeyboardActionListener
            // again here would let the next digit overtake the deletion.
            // 撤回改拼/编码都动不了、且已经没有编码可删时，退格落到编辑器本身：删已上屏的字符。
            if (edit == T9InputEdit.Backspace || (edit == T9InputEdit.UndoRetarget && raw.isEmpty())) {
                processKeyInner(RimeKeyEvent.getKeycodeByName("BackSpace"), 0, true)
            }
            val current = getRimeContext()
            state.synchronize(current)
            return@withRimeContext T9EditResult(state.choices, state.lockedLabel, current.input, edit == T9InputEdit.Backspace, current.composition.preedit.orEmpty(), state.syllables())
        }
        val replacement = state.spelling
        val protected = T9ConfirmedPrefix.length(before)
        val common = raw.zip(replacement).takeWhile { (old, new) -> old == new }.size
        if (common < protected || replacement.any { it !in 'a'..'z' && it != '\'' }) {
            state.clear(); state.synchronize(before)
            return@withRimeContext T9EditResult(state.choices, state.lockedLabel, raw, false, before.composition.preedit.orEmpty(), state.syllables())
        }
        // Keep native confirmed segments intact. Only the unconfirmed suffix is edited;
        // clearComposition/replay would discard the user's partial candidate selections.
        setRimeCaretPos(raw.length)
        setRimeOption("ascii_mode", false)
        var guard = raw.length + 1
        while (getRimeRawInput().length > common && guard-- > 0) {
            if (!processRimeKey(RimeKeyEvent.getKeycodeByName("BackSpace"), 0)) break
        }
        var accepted = getRimeRawInput() == raw.take(common)
        if (accepted) for (letter in replacement.drop(common)) {
            if (!processRimeKey(letter.code, 0)) { accepted = false; break }
        }
        emitResponse()
        val current = getRimeContext()
        if (accepted) state.markSubmitted(current.input) else { state.clear(); state.synchronize(current) }
        T9EditResult(state.choices, state.lockedLabel, current.input, accepted, current.composition.preedit.orEmpty(), state.syllables())
    }

    override suspend fun setRuntimeOption(
        option: String,
        value: Boolean,
    ): Unit = withRimeContext {
        val scriptChanged = option == SmartLanguageOptions.optionName(schemaCached.schemaId) &&
            getRimeOption(option) != value
        setRimeOption(option, value)
        // 简繁开关也会从设置页改：状态里的 traditional 位要跟着刷新，否则
        // 「简体才去繁体」的显示策略会拿旧状态做判断。
        if (option == SmartLanguageOptions.optionName(schemaCached.schemaId)) updateScriptLabel(statusCached)
        if (scriptChanged && statusCached.isComposing) emitResponse()
    }

    override suspend fun getRuntimeOption(option: String): Boolean = withRimeContext {
        getRimeOption(option)
    }

    override suspend fun setNullInputType(value: Boolean) = withRimeContext {
        isNullInputType = value
    }

    override suspend fun configureNumberMemory(
        maxEntries: Int,
        expireDays: Int,
        halfLifeDays: Int,
        minLength: Int,
    ) = withRimeContext {
        NativeRime.configureNumberMemory(maxEntries, expireDays, halfLifeDays, minLength)
    }

    override suspend fun upsertNumberMemory(text: String, fromClipboard: Boolean): Boolean = withRimeContext {
        NativeRime.upsertNumberMemory(text, if (fromClipboard) 1 else 0)
    }

    override suspend fun listNumberMemory(): List<NumberMemoryItem> = withRimeContext {
        NativeRime.listNumberMemory().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 5) {
                null
            } else {
                NumberMemoryItem(
                    key = parts[0],
                    raw = parts[1],
                    lastUsed = parts[2].toLongOrNull() ?: 0L,
                    useCount = parts[3].toIntOrNull() ?: 0,
                    fromClipboard = parts[4] == "1",
                )
            }
        }
    }

    override suspend fun deleteNumberMemory(key: String): Boolean = withRimeContext {
        NativeRime.deleteNumberMemory(key)
    }

    override suspend fun clearNumberMemory() = withRimeContext {
        NativeRime.clearNumberMemory()
    }

    /**
     * 批量候选的统一入口：一次 JNI 调用取回一块只读 ByteBuffer，再在 Kotlin 侧
     * 按 40 B 记录逐条解码。
     *
     * 与旧的 `getRimeCandidates` 相比，C++ 侧不再为每条候选构造 4 个 jobject
     * （1 个 CandidateProto + 3 个 String）和 1 个对象数组：整页只有一个
     * DirectByteBuffer，字符串只在真正需要 `String` 时才构造。
     */
    private fun readCandidateStream(
        startIndex: Int,
        limit: Int,
    ): CandidateStream.Frame = CandidateStream.read(getRimeCandidateStream(startIndex, limit))

    private fun CandidateStream.Frame.toProtos(): Array<CandidateProto> = Array(entries.size) { index ->
        val entry = entries[index]
        CandidateProto(entry.text, entry.comment, entry.label)
    }

    /**
     * 一次按键要的整份响应。
     *
     * 非分页（批量）走"快照 + 候选流"两次调用：候选不再以对象数组跨边界；
     * 分页仍交给 `getRimeResponse`，因为页布局与 `hasPrevPage`/`hasNextPage`
     * 只有原生侧算得出来。
     */
    private fun readResponse(): RimeResponse {
        if (pagingMode) return getRimeResponse(true)
        val snapshot = getRimeSnapshot()
        val frame = readCandidateStream(0, BULK_CANDIDATE_LIMIT)
        // total 沿用旧口径：没填满一页说明已经到底，填满则后面还有、总数未知（-1）。
        val total = if (frame.entries.size < BULK_CANDIDATE_LIMIT) frame.entries.size else -1
        return RimeResponse(
            snapshot.commit,
            snapshot.composition,
            Candidates.Bulk(total, frame.highlighted, frame.toProtos()),
            snapshot.status,
        )
    }

    override suspend fun getCandidates(
        startIndex: Int,
        limit: Int,
    ): Array<CandidateProto> = withRimeContext {
        readCandidateStream(startIndex, limit).toProtos()
    }

    override suspend fun getCandidatesIfCurrent(startIndex: Int, limit: Int, expected: CandidateContext): Array<CandidateProto>? = withRimeContext {
        if (!expected.matches(compositionCached, schemaCached.schemaId)) null else readCandidateStream(startIndex, limit).toProtos()
    }

    private fun tailCompletionContext(expected: CandidateContext): ContextProto? {
        val status = getRimeStatus()
        if (status.schemaId != TailCompletion.SCHEMA || status.isAsciiMode || !status.isComposing ||
            OfflinePrivacyPolicy.sensitiveEditor || !expected.matches(compositionCached, status.schemaId)
        ) return null
        return getRimeContext()
    }

    override suspend fun findTailCompletion(
        expected: CandidateContext,
        prior: Map<String, Int>,
        primary: Array<String>,
        isCurrent: () -> Boolean,
    ): TailCompletion.Suggestion? = withRimeContext {
        if (!isCurrent()) return@withRimeContext null
        val context = tailCompletionContext(expected) ?: return@withRimeContext null
        TailCompletion.find(
            context.input, context.composition.preedit, context.caretPos, prior, primary,
            getRimeOption("traditionalization"),
        )
    }

    override suspend fun commitTailCompletion(
        expected: CandidateContext,
        suggestion: TailCompletion.Suggestion,
        isCurrent: () -> Boolean,
    ): Boolean = withRimeContext {
        if (!isCurrent()) return@withRimeContext false
        val context = tailCompletionContext(expected) ?: return@withRimeContext false
        if (context.input != suggestion.input ||
            !TailCompletion.isInputEligible(context.input, context.composition.preedit, context.caretPos) ||
            !isCurrent()
        ) return@withRimeContext false
        // Only an explicit tap may replace the composition. Do not inject a
        // synthetic spelling or train the main session on those untyped keys.
        clearRimeComposition()
        emitResponse(CommitProto(suggestion.text))
        true
    }

    override suspend fun setCandidatePagingMode(enabled: Boolean) = withRimeContext {
        pagingMode = enabled
        emitResponse()
    }

    private fun startRime(fullCheck: Boolean) {
        DataManager.sync()
        UserDataManager.ensureDefaultCustomConfig()
        val sharedDataDir = DataManager.sharedDataDir.absolutePath
        val userDataDir = UserDataManager.userDataDir.absolutePath
        Timber.d(
            """
            Starting rime with:
            sharedDataDir: $sharedDataDir
            userDataDir: $userDataDir
            fullCheck: $fullCheck
            """.trimIndent(),
        )
        startupRime(
            sharedDataDir,
            userDataDir,
            BuildConfig.VERSION_NAME,
            fullCheck,
        )
    }

    private fun processKeyInner(value: Int, modifiers: Int, isVirtual: Boolean): Boolean {
        lastAsciiTipsText = asciiTipsText(getRimeStatus())
        val handled = processRimeKey(value, modifiers)
        emitResponse()
        if (!handled) notifyUnhandledKey(value, modifiers, isVirtual)
        return handled
    }

    private fun processPinyinLetter(letter: Char): TypingInputSnapshot {
        val status = getRimeStatus()
        lastAsciiTipsText = asciiTipsText(status)
        val before = if (status.schemaId == "wanxiang" && !status.isAsciiMode && !OfflinePrivacyPolicy.sensitiveEditor) {
            candidateFrame?.appendedInput ?: pinyinInput(status)?.raw
        } else null
        val handled = processRimeKey(letter.code, 0)
        val result = emitTypingResponse(before?.takeIf { handled && !it.startsWith('v') }?.plus(letter))
        if (!handled) notifyUnhandledKey(letter.code, 0, isVirtual = true)
        return result
    }

    private fun notifyUnhandledKey(value: Int, modifiers: Int, isVirtual: Boolean) {
        handleRimeMessage(10, arrayOf(value, modifiers, isVirtual))
    }

    private fun asciiTipsText(status: StatusProto): String = when {
        status.isAsciiMode -> "En"

        status.schemaName.isNotEmpty() && !status.schemaName.startsWith('.') ->
            status.schemaName.take(2)

        else -> ""
    }

    private fun emitResponse(commit: CommitProto? = null) {
        val response = readResponse()
        val input = pinyinInput(response.status, response.composition)
        publishResponse(response, commit, input?.appendableRaw(), continueLineage = false)
    }

    private fun emitTypingResponse(expectedInput: String?): TypingInputSnapshot {
        val response = readResponse()
        val input = pinyinInput(response.status, response.composition)
        val raw = input?.appendableRaw()
        publishResponse(response, null, raw, continueLineage = raw != null && raw == expectedInput)
        return TypingInputSnapshot(input, compositionCached)
    }

    private fun ConfirmedInput.appendableRaw(): String? =
        raw.takeUnless { OfflinePrivacyPolicy.sensitiveEditor || it.startsWith('v') }

    private fun publishResponse(response: RimeResponse, commit: CommitProto?, appendedInput: String?, continueLineage: Boolean) {
        nativePreedit = response.composition
        if (com.liyu.ime.smart.TypingBlackBox.enabled && !OfflinePrivacyPolicy.sensitiveEditor) {
            val raw = appendedInput ?: runCatching { getRimeRawInput() }.getOrDefault("")
            val caret = runCatching { getRimeCaretPos() }.getOrDefault(response.composition.cursorPos)
            com.liyu.ime.smart.TypingBlackBox.noteEngineSnapshot(
                schemaId = response.status.schemaId,
                rawInput = raw,
                preedit = response.composition.preedit.orEmpty(),
                caretPos = caret,
                candidates = response.candidates.candidates,
            )
        }
        handleRimeMessage(4, arrayOf(commit ?: response.commit))
        val composition = if (response.status.schemaId == com.liyu.ime.smart.FlypyLayout.SCHEMA_ID &&
            !flypyPrefs.fullPinyin && response.composition.length > 0
        ) com.liyu.ime.smart.FlypyPreedit.encoded(response.composition, getRimeRawInput(), getRimeCaretPos())
        else response.composition
        handlePreedit(composition)
        val tipsTookOver = response.composition.length <= 0 &&
            lastAsciiTipsText != asciiTipsText(response.status) && showAsciiSwitchTips(response.status)
        if (!continueLineage || appendedInput == null || candidateFrame?.appendedInput?.let { appendedInput.startsWith(it) } != true) {
            clearCandidateLineage()
        }
        // Bind this page to this exact response. The renderer compares the id with the
        // id of the response currently on screen, so the page survives the publisher
        // replacing its cached composition object for the same response, and is still
        // rejected as soon as a newer response exists.
        val responseId = if (tipsTookOver) CandidateDisplayStamp.UNBOUND else ++responseSeq
        displayStamp.responseId = responseId
        val frame = CandidateContext(
            compositionCached,
            response.status.schemaId,
            appendedInput,
            appendGeneration,
            displayStamp,
            responseId,
        )
        candidateFrame = frame.takeIf { appendedInput != null }
        // One line per published response: the response id is what the renderer accepts pages
        // against, so a dropped page can be traced back to the response that superseded it.
        com.liyu.ime.smart.FastTypeTrace.log(
            "resp id=$responseId preedit=${composition.preedit} cands=${response.candidates.candidates.size} " +
                "first=${response.candidates.candidates.take(4).joinToString("|") { it.text }} tips=$tipsTookOver",
        )
        when (val candidates = response.candidates) {
            is Candidates.Paged -> {
                val message = RimeMessage.PagedCandidatesMessage(candidates, frame)
                handleRimeMessage(message)
                messageFlow_.tryEmit(message)
            }
            is Candidates.Bulk -> {
                // Bind the candidate indices to this response. A recreated view can
                // miss a schema notification; preedit display can change independently.
                val message = RimeMessage.BulkCandidatesMessage(candidates, frame)
                handleRimeMessage(message)
                messageFlow_.tryEmit(message)
            }
        }
        handleRimeMessage(8, arrayOf(response.status))
    }

    private fun handlePreedit(composition: CompositionProto) {
        val mode = if (isNullInputType) {
            InlinePreeditMode.DISABLE
        } else {
            inlinePreeditMode
        }
        val inlinePreedit = when (mode) {
            InlinePreeditMode.DISABLE -> ""
            InlinePreeditMode.COMPOSING_TEXT -> composition.preedit ?: ""
            InlinePreeditMode.COMMIT_TEXT_PREVIEW -> composition.commitTextPreview ?: ""
        }
        val composition = if (mode == InlinePreeditMode.COMPOSING_TEXT) {
            CompositionProto()
        } else {
            composition
        }
        handleRimeMessage(5, arrayOf(inlinePreedit))
        handleRimeMessage(6, arrayOf(composition))
    }

    private fun handleRimeMessage(it: RimeMessage<*>) {
        when (it) {
            is RimeMessage.SchemaMessage -> {
                clearCandidateLineage()
                supportsPinyinBatch = null
                supportsPinyinEdge = null
                statusCached = getRimeStatus()
                schemaCached = RimeSchema(it.data.id)
                updateScriptLabel(statusCached)
            }

            is RimeMessage.OptionMessage -> {
                clearCandidateLineage()
                // Option change won't trigger response update
                val status = getRimeStatus()
                statusCached = status
                updateSchemaCached(status)
                if (it.data.option == SmartLanguageOptions.optionName(status.schemaId)) {
                    updateScriptLabel(status)
                }
                if (it.data.option == "ascii_mode") {
                    showAsciiSwitchTips(status)
                }
            }

            is RimeMessage.DeployMessage -> {
                if (it.data == RimeMessage.DeployMessage.State.Start) {
                    OpenCCDictManager.buildOpenCCDict()
                }
            }

            is RimeMessage.CompositionMessage -> {
                val composition = it.data
                compositionCached = composition
            }

            is RimeMessage.PagedCandidatesMessage -> {
                val paged = it.data
                paging = paged.hasPrevPage
                hasMenu = paged.candidates.isNotEmpty()
            }

            is RimeMessage.BulkCandidatesMessage -> {
                hasMenu = it.data.candidates.isNotEmpty()
            }

            is RimeMessage.StatusMessage -> {
                statusCached = it.data
                updateSchemaCached(it.data)
            }

            else -> {}
        }
    }

    private fun updateSchemaCached(status: StatusProto) {
        val (schemaId, schemaName) = status
        // Engine response update won't send SchemaMessage, but usually update RimeStatus
        if (schemaId != schemaCached.schemaId) {
            schemaCached = RimeSchema(schemaId)
            updateScriptLabel(status)
            // notify downstream consumers that schema has changed
            messageFlow_.tryEmit(
                RimeMessage.SchemaMessage(
                    SchemaItem(schemaId, schemaName),
                ),
            )
        }
    }

    private fun updateScriptLabel(status: StatusProto) {
        val traditional = SmartLanguageOptions.optionName(status.schemaId)?.let { option ->
            SmartLanguageOptions.isTraditional(status.schemaId, getRimeOption(option))
        } ?: (status.isTraditional || !status.isSimplified)
        SpaceKeyLabel.confirm(status.schemaId, traditional)
    }

    /** @return true when the mode tip replaced the displayed composition. */
    private fun showAsciiSwitchTips(status: StatusProto): Boolean {
        if (!showAsciiSwitchTips) return false
        val tipsText = asciiTipsText(status)
        if (tipsText.isEmpty()) return false

        lastAsciiTipsText = tipsText

        val tips = CompositionProto(tipsText)
        compositionCached = tips
        // The tip owns the screen, so no engine page may be painted over it.
        displayStamp.responseId = CandidateDisplayStamp.UNBOUND
        messageFlow_.tryEmit(RimeMessage.CompositionMessage(tips))
        asciiSwitchTipsJob?.cancel()
        asciiSwitchTipsJob = lifecycleScope.launch {
            delay(1000L)
            withRimeContext {
                // Do not overwrite a composition typed while the mode tip was visible.
                // Clearing a tip must refresh candidates with the same response identity.
                if (compositionCached === tips) emitResponse()
            }
        }
        return true
    }

    /**
     * Start the native Rime dispatcher when storage is ready and the lifecycle is stopped.
     *
     * @return true when startup was accepted; false when storage is unavailable or the
     * lifecycle was not stopped.
     */
    fun startup(): Boolean {
        if (!UserDataManager.isStorageAvailable()) {
            Timber.w("Skip starting rime: storage not available!")
            return false
        }
        if (lifecycle.currentState != RimeLifecycle.State.STOPPED) {
            Timber.w("Skip starting rime: not at stopped state!")
            return false
        }
        registerRimeMessageHandler(::handleRimeMessage)
        lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_START)
        dispatcher.start()
        return true
    }

    fun finalize() {
        if (lifecycle.currentState != RimeLifecycle.State.READY) {
            Timber.w("Skip stopping rime: not at ready state!")
            return
        }
        lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_STOP)
        Timber.i("Rime finalize()")
        dispatcher.stop().let {
            if (it.isNotEmpty()) {
                Timber.w("${it.size} job(s) didn't get a chance to run!")
            }
        }
        lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_STOPPED)
        unregisterRimeMessageHandler(::handleRimeMessage)
    }

    companion object {
        private const val PINYIN_EDGE_BASE = 0x01010000
        // Cost buckets 0..100 hundredths of one repair point; must match
        // `kRepairCostBuckets` in liyu_plugin/processors/pinyin_batch_processor.cc.
        private const val PINYIN_EDGE_COST_BUCKETS = 101
        private const val PINYIN_BATCH_START = 0x0100e020
        private const val PINYIN_BATCH_CANCEL = 0x0100e022
        private const val PINYIN_PARK_RESTORE = 0x0100e023
        private const val PINYIN_BATCH_END_BASE = 0x0100e040
        internal const val PINYIN_BATCH_LIMIT = 64
        private const val PINYIN_PARK_BASE = 0x0100e100
        private const val PINYIN_PARK_LIMIT = 4095
        private val PINYIN_PROCESSORS = listOf(
            setOf("liyu_mixed_caps_processor", "lua_processor@*liyu_mixed_caps*processor"),
            setOf("ascii_composer"),
            setOf("liyu_pinyin_batch", "lua_processor@*liyu_pinyin_batch"),
            setOf("recognizer"),
            setOf("key_binder"),
            setOf("speller"),
        )

        private val messageFlow_ =
            MutableSharedFlow<RimeMessage<*>>(
                // This stream carries committed text and unhandled keys as well as
                // redraws. A slow UI must not discard those edits when a burst of
                // native responses exceeds a small fixed buffer. SharedFlow grows
                // the backing buffer on demand; this does not preallocate it.
                extraBufferCapacity = Int.MAX_VALUE,
                onBufferOverflow = BufferOverflow.SUSPEND,
            )

        private val rimeMessageHandlers = CopyOnWriteArrayList<(RimeMessage<*>) -> Unit>()

        /** Call after the editor reset in the IME's serial job queue. */
        fun acknowledgeEditorSession(sessionId: Long) {
            messageFlow_.tryEmit(RimeMessage.EditorSessionMessage(sessionId))
        }

        fun enqueueEditorAction(action: () -> Unit) {
            messageFlow_.tryEmit(RimeMessage.EditorActionMessage(action))
        }

        init {
            NativeRime.ensureLoaded()
        }

        // init
        @JvmStatic
        fun startupRime(
            sharedDir: String,
            userDir: String,
            versionName: String,
            fullCheck: Boolean,
        ) = NativeRime.startupRime(sharedDir, userDir, versionName, fullCheck)

        @JvmStatic
        fun exitRime() = NativeRime.exitRime()

        @JvmStatic
        fun deployRimeSchemaFile(schemaFile: String): Boolean = NativeRime.deployRimeSchemaFile(schemaFile)

        @JvmStatic
        fun deployRimeConfigFile(
            fileName: String,
            versionKey: String,
        ): Boolean = NativeRime.deployRimeConfigFile(fileName, versionKey)

        @JvmStatic
        fun syncRimeUserData(): Boolean = NativeRime.syncRimeUserData()

        // input
        @JvmStatic
        fun processRimeKey(
            keycode: Int,
            mask: Int,
        ): Boolean = NativeRime.processRimeKey(keycode, mask)

        @JvmStatic
        fun commitRimeComposition(): Boolean = NativeRime.commitRimeComposition()

        @JvmStatic
        fun clearRimeComposition() = NativeRime.clearRimeComposition()

        // output
        @JvmStatic
        fun getRimeCommit(): CommitProto = NativeRime.getRimeCommit()

        @JvmStatic
        fun getRimeContext(): ContextProto = NativeRime.getRimeContext()

        @JvmStatic
        fun getRimeStatus(): StatusProto = NativeRime.getRimeStatus()

        // runtime options
        @JvmStatic
        fun setRimeOption(
            option: String,
            value: Boolean,
        ) = NativeRime.setRimeOption(option, value)

        @JvmStatic
        fun getRimeOption(option: String): Boolean = NativeRime.getRimeOption(option)

        // number memory
        @JvmStatic
        fun configureNumberMemory(
            maxEntries: Int,
            expireDays: Int,
            halfLifeDays: Int,
            minLength: Int,
        ) = NativeRime.configureNumberMemory(maxEntries, expireDays, halfLifeDays, minLength)

        @JvmStatic
        fun upsertNumberMemory(text: String, source: Int): Boolean = NativeRime.upsertNumberMemory(text, source)

        @JvmStatic
        fun listNumberMemory(): Array<String> = NativeRime.listNumberMemory()

        @JvmStatic
        fun deleteNumberMemory(key: String): Boolean = NativeRime.deleteNumberMemory(key)

        @JvmStatic
        fun clearNumberMemory() = NativeRime.clearNumberMemory()

        @JvmStatic
        fun getRimeSchemaList(): Array<SchemaItem> = NativeRime.getRimeSchemaList()

        @JvmStatic
        fun getCurrentRimeSchema(): String = NativeRime.getCurrentRimeSchema()

        @JvmStatic
        fun selectRimeSchema(schemaId: String): Boolean = NativeRime.selectRimeSchema(schemaId)

        // testing
        @JvmStatic
        fun simulateRimeKeySequence(keySequence: String): Boolean = NativeRime.simulateRimeKeySequence(keySequence)

        @JvmStatic
        fun getRimeRawInput(): String = NativeRime.getRimeRawInput()

        @JvmStatic
        fun getRimeCaretPos(): Int = NativeRime.getRimeCaretPos()

        @JvmStatic
        fun setRimeCaretPos(caretPos: Int) = NativeRime.setRimeCaretPos(caretPos)

        @JvmStatic
        fun selectRimeCandidate(index: Int, global: Boolean): Boolean = NativeRime.selectRimeCandidate(index, global)

        @JvmStatic
        fun deleteRimeCandidate(index: Int, global: Boolean): Boolean = NativeRime.deleteRimeCandidate(index, global)

        @JvmStatic
        fun changeRimeCandidatePage(backward: Boolean): Boolean = NativeRime.changeRimeCandidatePage(backward)

        @JvmStatic
        fun getAvailableRimeSchemaList(): Array<SchemaItem> = NativeRime.getAvailableRimeSchemaList()

        @JvmStatic
        fun getSelectedRimeSchemaList(): Array<SchemaItem> = NativeRime.getSelectedRimeSchemaList()

        @JvmStatic
        fun selectRimeSchemas(schemaIds: Array<String>): Boolean = NativeRime.selectRimeSchemas(schemaIds)

        /**
         * 旧的对象数组候选接口。原生符号保留（属于 `librime_jni.so` 的 ABI，
         * 删除会连带改变原生库导出的完整性），但批量路径已全部改走
         * [getRimeCandidateStream]，仓库内不再有调用方。
         */
        @Suppress("DEPRECATION")
        @JvmStatic
        fun getRimeCandidates(
            startIndex: Int,
            limit: Int,
        ): Array<CandidateProto> = NativeRime.getRimeCandidates(startIndex, limit)

        @JvmStatic
        fun getRimeCandidateStream(
            startIndex: Int,
            limit: Int,
        ): ByteBuffer = NativeRime.getRimeCandidateStream(startIndex, limit)

        @JvmStatic
        fun getRimeSnapshot(): RimeSnapshotProto = NativeRime.getRimeSnapshot()

        @JvmStatic
        fun getRimeResponse(pagingMode: Boolean): RimeResponse = NativeRime.getRimeResponse(pagingMode)

        @JvmStatic
        fun handleRimeMessage(
            type: Int,
            params: Array<Any>,
        ) {
            if (TailCompletionNative.suppressNotification(type)) return
            val message = RimeMessage.nativeCreate(type, params)
            rimeMessageHandlers.forEach { it.invoke(message) }
            messageFlow_.tryEmit(message)
        }

        private fun registerRimeMessageHandler(handler: (RimeMessage<*>) -> Unit) {
            if (rimeMessageHandlers.contains(handler)) return
            rimeMessageHandlers.add(handler)
        }

        private fun unregisterRimeMessageHandler(handler: (RimeMessage<*>) -> Unit) {
            rimeMessageHandlers.remove(handler)
        }
    }
}
