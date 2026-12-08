// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.osfans.trime.core.CandidateProto
import java.io.File
import java.util.ArrayDeque

/**
 * 全链路打字黑匣子（前端触控 → 后端引擎 → 模型候选来源 → 上屏决策）。
 *
 * 设计约束：
 * 1. **纯内存环形缓冲**：只保留最近 [MAX_ROUNDS] 轮打字会话，不阻塞主线程；
 * 2. **密码框自动熔断**：当 [OfflinePrivacyPolicy.sensitiveEditor] 为 true 时，所有采集入口直接空转；
 * 3. **黄金样本自动抓拍 & 一键记账**：
 *    - 主动记账：用户点击键盘栏「🐛」按钮时，将最近 3 轮（加上当前未完结轮）落盘到 `files/diagnostics/badcases.jsonl`；
 *    - 自动抓拍（开启 [autoSnapshotEnabled] 时）：当单轮出现顺序违例、丢字母、慢响应（>35ms）、
 *      输入 ≥6 键却全退格重写（abandoned）、或选了 ≥第 3 候选（idx≥2）时，自动将该轮写入落盘队列。
 */
object TypingBlackBox {
    const val MAX_ROUNDS = 50
    const val MAX_KEYS_PER_ROUND = 64
    const val MAX_CANDIDATES_SNAPSHOT = 10
    const val SLOW_LATENCY_THRESHOLD_MS = 35L
    private const val MAX_FILE_BYTES = 512 * 1024L // 512 KB 上限防膨胀

    /** 运行期开关：内存环形录制。Debug 构建默认开启。 */
    @Volatile
    var enabled: Boolean = com.liyu.ime.BuildConfig.DEBUG

    /** 运行期开关：退格重写 / 慢响应 / 乱序丢键自动抓拍落盘。Debug 构建默认开启。 */
    @Volatile
    var autoSnapshotEnabled: Boolean = com.liyu.ime.BuildConfig.DEBUG

    /** 运行期开关：候选栏显示候选来源角标。Debug 构建默认开启。 */
    @Volatile
    var showCandidateSourceBadge: Boolean = com.liyu.ime.BuildConfig.DEBUG

    /** 运行期开关：键盘顶栏/候选栏右侧显示「🐛 记一笔」按钮。Debug 构建默认开启。 */
    @Volatile
    var showQuickReportButton: Boolean = com.liyu.ime.BuildConfig.DEBUG

    /** 诊断文件根目录（由 Service 或 Fragment 初始化时注入 `context.filesDir`）。 */
    @Volatile
    var storageDir: File? = null

    data class TouchKeySample(
        val seq: Int,
        val code: String,
        val dxRatio: Float = 0f,
        val dyRatio: Float = 0f,
        val holdMs: Long = 0L,
        val overlapMs: Long = 0L,
        val settled: Boolean = false,
        val dropped: Boolean = false,
        val edgeAlt: String? = null,
        /**
         * 邻键裁定候选命中：几何门槛全套通过，[edgeAlt] 可作为纠错提示。
         * 实际是否改发邻键由 `SmartInputPrefs.neighborCommitEnabled` 决定（默认关闭），
         * 所以这个字段是「若打开会改判」的观测计数，用来统计误伤率。
         */
        val substituted: Boolean = false,
    )

    data class CandidateSample(
        val index: Int,
        val text: String,
        val sourceTag: String,
        val comment: String,
    )

    enum class Outcome(val wireName: String, val label: String) {
        COMMIT_TOP1("commit_top1", "首选上屏"),
        COMMIT_ALT("commit_alt", "次选上屏"),
        COMMIT_RAW("commit_raw", "回车原串"),
        ABANDONED_BACKSPACE("abandoned_backspace", "退格重写"),
        CLEARED("cleared", "清空/切框"),
        IN_PROGRESS("in_progress", "输入中"),
    }

    data class TypingRound(
        val roundId: Int,
        val startedAtMs: Long,
        var finishedAtMs: Long = startedAtMs,
        var schemaId: String = "wanxiang",
        val keys: MutableList<TouchKeySample> = mutableListOf(),
        var maxRawInput: String = "",
        var finalRawInput: String = "",
        var finalPreedit: String = "",
        var caretPos: Int = 0,
        var backspaceCount: Int = 0,
        var cursorMoveCount: Int = 0,
        var settleTryCount: Int = 0,
        var settleOkCount: Int = 0,
        var droppedTapCount: Int = 0,
        var orderBreakCount: Int = 0,
        var maxCompLatencyMs: Long = -1L,
        var commitLatencyMs: Long = -1L,
        var topCandidates: List<CandidateSample> = emptyList(),
        var selectedIndex: Int = -1,
        var committedText: String = "",
        var outcome: Outcome = Outcome.IN_PROGRESS,
        var autoCapturedReason: String? = null,
    ) {
        fun toJsonLine(trigger: String = autoCapturedReason ?: "ring"): String = buildString(512) {
            append("{\"roundId\":").append(roundId)
            append(",\"trigger\":\"").append(escapeJson(trigger)).append('"')
            append(",\"ts\":").append(startedAtMs)
            append(",\"durationMs\":").append((finishedAtMs - startedAtMs).coerceAtLeast(0L))
            append(",\"schema\":\"").append(escapeJson(schemaId)).append('"')
            append(",\"outcome\":\"").append(outcome.wireName).append('"')
            append(",\"maxRaw\":\"").append(escapeJson(maxRawInput)).append('"')
            append(",\"finalRaw\":\"").append(escapeJson(finalRawInput)).append('"')
            append(",\"preedit\":\"").append(escapeJson(finalPreedit)).append('"')
            append(",\"caret\":").append(caretPos)
            append(",\"selectedIdx\":").append(selectedIndex)
            append(",\"committed\":\"").append(escapeJson(committedText)).append('"')
            append(",\"backspaces\":").append(backspaceCount)
            append(",\"cursorMoves\":").append(cursorMoveCount)
            append(",\"touch\":{\"settleTry\":").append(settleTryCount)
            append(",\"settleOk\":").append(settleOkCount)
            append(",\"dropped\":").append(droppedTapCount)
            append(",\"orderBreak\":").append(orderBreakCount).append('}')
            append(",\"latency\":{\"maxCompMs\":").append(maxCompLatencyMs)
            append(",\"commitMs\":").append(commitLatencyMs).append('}')
            append(",\"keys\":[")
            keys.forEachIndexed { i, k ->
                if (i > 0) append(',')
                append("{\"seq\":").append(k.seq)
                append(",\"k\":\"").append(escapeJson(k.code)).append('"')
                append(",\"dx\":").append(formatFloat(k.dxRatio))
                append(",\"dy\":").append(formatFloat(k.dyRatio))
                append(",\"hold\":").append(k.holdMs)
                if (k.overlapMs > 0) append(",\"ovl\":").append(k.overlapMs)
                if (k.settled) append(",\"stl\":true")
                if (k.dropped) append(",\"drp\":true")
                if (k.edgeAlt != null) append(",\"alt\":\"").append(escapeJson(k.edgeAlt)).append('"')
                if (k.substituted) append(",\"sub\":true")
                append('}')
            }
            append("],\"candidates\":[")
            topCandidates.forEachIndexed { i, c ->
                if (i > 0) append(',')
                append("{\"idx\":").append(c.index)
                append(",\"text\":\"").append(escapeJson(c.text)).append('"')
                append(",\"src\":\"").append(escapeJson(c.sourceTag)).append('"')
                if (c.comment.isNotEmpty()) {
                    append(",\"cmt\":\"").append(escapeJson(c.comment.take(48))).append('"')
                }
                append('}')
            }
            append("]}")
        }
    }

    private var nextRoundId = 1
    private var activeRound: TypingRound? = null
    private var lastTouchDownEndMs = 0L
    private val history = ArrayDeque<TypingRound>(MAX_ROUNDS)
    private val capturedJsonLines = ArrayDeque<String>(128)
    private var autoCaptureCount = 0
    private var manualReportCount = 0

    /** 从偏好初始化所有开关与本地目录。 */
    @Synchronized
    fun syncFromPrefs(context: android.content.Context) {
        val prefs = SmartInputPrefs(context)
        enabled = prefs.blackBoxEnabled
        autoSnapshotEnabled = prefs.autoSnapshotEnabled
        showCandidateSourceBadge = prefs.candidateSourceBadge
        showQuickReportButton = prefs.quickReportButton
        storageDir = File(context.filesDir, "diagnostics")
    }

    private fun isRecordingAllowed(): Boolean =
        enabled && !OfflinePrivacyPolicy.sensitiveEditor

    private fun ensureActiveRound(nowMs: Long = System.currentTimeMillis()): TypingRound {
        activeRound?.let { return it }
        val created = TypingRound(roundId = nextRoundId++, startedAtMs = nowMs)
        activeRound = created
        return created
    }

    /**
     * 前端触控层：记录一次按键（含触点相对键心偏移、按住时长、双指重叠时间与边缘改判候选）。
     * [substituted] 为 true 表示这次命中了邻键裁定候选（实际是否改字取决于开关），
     * 用来在真机回合里核对改判会不会误伤。
     */
    @Synchronized
    fun noteTouchKey(
        seq: Int,
        code: String,
        dxRatio: Float = 0f,
        dyRatio: Float = 0f,
        holdMs: Long = 0L,
        downTimeMs: Long = 0L,
        upTimeMs: Long = 0L,
        settled: Boolean = false,
        dropped: Boolean = false,
        edgeAlt: String? = null,
        substituted: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (!isRecordingAllowed()) return
        if (code == "DEL" || code == "BackSpace") {
            activeRound?.let { round ->
                round.backspaceCount++
                round.finishedAtMs = nowMs
            }
            return
        }
        val round = ensureActiveRound(nowMs)
        round.finishedAtMs = nowMs
        val overlap = if (downTimeMs > 0 && lastTouchDownEndMs > downTimeMs) {
            (lastTouchDownEndMs - downTimeMs).coerceAtMost(1_000L)
        } else 0L
        if (upTimeMs > lastTouchDownEndMs) lastTouchDownEndMs = upTimeMs
        if (settled) round.settleOkCount++
        if (dropped) round.droppedTapCount++
        if (round.keys.size < MAX_KEYS_PER_ROUND) {
            round.keys.add(
                TouchKeySample(
                    seq = seq,
                    code = code,
                    dxRatio = dxRatio,
                    dyRatio = dyRatio,
                    holdMs = holdMs.coerceAtLeast(0L),
                    overlapMs = overlap,
                    settled = settled,
                    dropped = dropped,
                    edgeAlt = edgeAlt,
                    substituted = substituted,
                ),
            )
        }
    }

    @Synchronized
    fun noteSettleAttempt(nowMs: Long = System.currentTimeMillis()) {
        if (!isRecordingAllowed()) return
        val round = activeRound ?: return
        round.settleTryCount++
        round.finishedAtMs = nowMs
    }

    @Synchronized
    fun noteOrderBreak(nowMs: Long = System.currentTimeMillis()) {
        if (!isRecordingAllowed()) return
        val round = ensureActiveRound(nowMs)
        round.orderBreakCount++
        round.finishedAtMs = nowMs
    }

    @Synchronized
    fun noteCursorMove(nowMs: Long = System.currentTimeMillis()) {
        if (!isRecordingAllowed()) return
        activeRound?.let {
            it.cursorMoveCount++
            it.finishedAtMs = nowMs
        }
    }

    @Synchronized
    fun noteCompositionLatency(latencyMs: Long) {
        if (!isRecordingAllowed()) return
        activeRound?.let { round ->
            if (latencyMs > round.maxCompLatencyMs) round.maxCompLatencyMs = latencyMs
        }
    }

    @Synchronized
    fun noteCommitLatency(latencyMs: Long) {
        if (!isRecordingAllowed()) return
        activeRound?.let { round ->
            round.commitLatencyMs = latencyMs
        }
    }

    /**
     * 后端 & 模型层：每次引擎返回候选与组合状态时更新当前轮快照。
     * 当 `rawInput` 从长串退格归零且未发生上屏时，自动判定为「退格重写 (ABANDONED_BACKSPACE)」并封存该轮。
     */
    @Synchronized
    fun noteEngineSnapshot(
        schemaId: String,
        rawInput: String,
        preedit: String,
        caretPos: Int,
        candidates: Array<CandidateProto>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (!isRecordingAllowed()) return
        if (rawInput.isEmpty() && preedit.isEmpty()) {
            val existing = activeRound ?: return
            if (existing.maxRawInput.isNotEmpty() && existing.committedText.isEmpty()) {
                existing.outcome = if (existing.backspaceCount > 0) {
                    Outcome.ABANDONED_BACKSPACE
                } else {
                    Outcome.CLEARED
                }
                existing.finishedAtMs = nowMs
                sealActiveRound()
            }
            return
        }
        val round = ensureActiveRound(nowMs)
        round.schemaId = schemaId.ifEmpty { "wanxiang" }
        round.finalRawInput = rawInput
        if (rawInput.length > round.maxRawInput.length) {
            round.maxRawInput = rawInput
        }
        round.finalPreedit = preedit
        round.caretPos = caretPos
        round.finishedAtMs = nowMs
        if (candidates.isNotEmpty()) {
            round.topCandidates = candidates.take(MAX_CANDIDATES_SNAPSHOT).mapIndexed { idx, cand ->
                CandidateSample(
                    index = idx,
                    text = cand.text,
                    sourceTag = CandidateSourceClassifier.tagOf(cand, rawInput),
                    comment = cand.comment,
                )
            }
        }
    }

    /** 记录用户点击了第几个候选。 */
    @Synchronized
    fun noteCandidateSelected(index: Int, text: String, nowMs: Long = System.currentTimeMillis()) {
        if (!isRecordingAllowed()) return
        val round = activeRound ?: return
        round.selectedIndex = index
        round.finishedAtMs = nowMs
        if (round.committedText.isEmpty()) round.committedText = text
    }

    /**
     * 上屏层：文本正式提交到宿主输入框时封存本轮。
     */
    @Synchronized
    fun noteCommit(text: String, nowMs: Long = System.currentTimeMillis()) {
        if (!isRecordingAllowed() || text.isEmpty()) return
        val round = activeRound ?: return
        round.committedText = text
        round.finishedAtMs = nowMs
        round.outcome = when {
            round.selectedIndex > 0 -> Outcome.COMMIT_ALT
            round.selectedIndex == 0 -> Outcome.COMMIT_TOP1
            text.equals(round.maxRawInput, ignoreCase = true) && text.all { it.code in 0x20..0x7E } -> Outcome.COMMIT_RAW
            round.topCandidates.indexOfFirst { it.text == text } > 0 -> {
                round.selectedIndex = round.topCandidates.indexOfFirst { it.text == text }
                Outcome.COMMIT_ALT
            }
            else -> {
                if (round.selectedIndex < 0) round.selectedIndex = 0
                Outcome.COMMIT_TOP1
            }
        }
        sealActiveRound()
    }

    private fun sealActiveRound() {
        val round = activeRound ?: return
        activeRound = null
        lastTouchDownEndMs = 0L
        val reason = evaluateAutoCaptureReason(round)
        round.autoCapturedReason = reason
        if (history.size >= MAX_ROUNDS) history.pollFirst()
        history.addLast(round)
        if (autoSnapshotEnabled && reason != null) {
            autoCaptureCount++
            recordJsonLine(round.toJsonLine(trigger = "auto:$reason"))
        }
    }

    /**
     * 黄金负样本与异常自动判定规则：
     * 1. `order_break`：出现双指顺序违例；
     * 2. `dropped_tap`：出现键面丢字母；
     * 3. `slow_response`：单次按键→组合耗时 > 35ms；
     * 4. `abandoned_rewrite`：输入 ≥ 5 个字母后按退格删空重写；
     * 5. `deep_candidate`：用户选了第 3 名及以后的候选（index >= 2）或退格修改 ≥ 2 次才上屏。
     */
    internal fun evaluateAutoCaptureReason(round: TypingRound): String? = when {
        round.orderBreakCount > 0 -> "order_break"
        round.droppedTapCount > 0 -> "dropped_tap"
        round.maxCompLatencyMs > SLOW_LATENCY_THRESHOLD_MS -> "slow_response(${round.maxCompLatencyMs}ms)"
        round.outcome == Outcome.ABANDONED_BACKSPACE && round.maxRawInput.length >= 5 -> "abandoned_rewrite"
        round.outcome == Outcome.COMMIT_ALT && round.selectedIndex >= 2 -> "deep_candidate(idx=${round.selectedIndex})"
        round.backspaceCount >= 2 && round.maxRawInput.length >= 4 -> " edited_backspace(${round.backspaceCount})".trim()
        else -> null
    }

    /** 记录条数：优先数落盘文件，落盘前退化为内存条数。 */
    private fun persistedLineCount(): Int =
        storageDir?.let { File(it, "badcases.jsonl") }
            ?.takeIf { it.exists() }
            ?.let { runCatching { it.readLines().count { line -> line.isNotBlank() } }.getOrDefault(0) }
            ?: capturedJsonLines.size

    /**
     * 单行状态，用于设置页那一行；完整数据集只在 ⓘ 弹窗里展开。
     */
    @Synchronized
    fun summaryLine(): String {
        val total = history.size + (if (activeRound != null) 1 else 0)
        return "录制${if (enabled) "中" else "已暂停"} · 内存 $total/$MAX_ROUNDS 轮 · 已落盘 ${persistedLineCount()} 条"
    }

    /**
     * 用户点击键盘栏「🐛 记一笔」按钮：立即将最近 [recentCount] 轮（含当前正在输入的半轮）写入数据集。
     * @return 本次记入的轮数与简短摘要。
     */
    @Synchronized
    fun captureManualReport(tag: String = "manual_bug", recentCount: Int = 3): String {
        if (OfflinePrivacyPolicy.sensitiveEditor) return "密码/敏感输入框内已暂停采集"
        val snapshotRounds = mutableListOf<TypingRound>()
        val recentHistory = history.toList().takeLast(recentCount)
        snapshotRounds.addAll(recentHistory)
        activeRound?.let { snapshotRounds.add(it.copy()) }
        if (snapshotRounds.isEmpty()) return "当前暂无打字回合可记账"
        manualReportCount++
        snapshotRounds.forEach { r ->
            recordJsonLine(r.toJsonLine(trigger = "$tag#$manualReportCount"))
        }
        val latest = snapshotRounds.last()
        val preview = latest.maxRawInput.ifEmpty { latest.finalPreedit }.ifEmpty { "空" }
        val cand0 = latest.topCandidates.firstOrNull()?.let { "${it.text}[${it.sourceTag}]" } ?: "无候选"
        return "已记录 ${snapshotRounds.size} 轮（最近：$preview → $cand0），见 更多设置 → 诊断"
    }

    private fun recordJsonLine(line: String) {
        if (capturedJsonLines.size >= 128) capturedJsonLines.pollFirst()
        capturedJsonLines.addLast(line)
        val dir = storageDir ?: return
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "badcases.jsonl")
            if (file.exists() && file.length() > MAX_FILE_BYTES) {
                val backup = File(dir, "badcases.prev.jsonl")
                if (backup.exists()) backup.delete()
                file.renameTo(backup)
            }
            file.appendText(line + "\n", Charsets.UTF_8)
        }
    }

    /** 导出全部 JSONL 数据集（优先读磁盘 `badcases.jsonl` + 内存中全部环形记录去重合并）。 */
    @Synchronized
    fun exportJsonLines(includeAllRingRounds: Boolean = true): String {
        val lines = LinkedHashSet<String>()
        storageDir?.let { dir ->
            val file = File(dir, "badcases.jsonl")
            if (file.exists()) {
                runCatching {
                    file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }.forEach(lines::add)
                }
            }
        }
        capturedJsonLines.forEach(lines::add)
        if (includeAllRingRounds) {
            history.forEach { lines.add(it.toJsonLine()) }
            activeRound?.let { lines.add(it.toJsonLine(trigger = "active")) }
        }
        return lines.joinToString("\n")
    }

    /** 开发者页面展示的可读诊断摘要。 */
    @Synchronized
    fun summary(): String {
        val total = history.size + (if (activeRound != null) 1 else 0)
        val persistedCount = persistedLineCount()
        return buildString {
            append("录制状态：").append(if (enabled) "开启" else "关闭")
            append(" · 内存缓冲：$total/$MAX_ROUNDS 轮")
            append('\n')
            append("样本累计：自动抓拍 $autoCaptureCount 次 · 手动记账 $manualReportCount 次 · 已落盘 $persistedCount 条")
            val recent = (history.toList() + listOfNotNull(activeRound)).takeLast(5).asReversed()
            if (recent.isEmpty()) {
                append("\n最近回合：暂无打字记录")
            } else {
                append("\n最近回合（最新在前）：")
                recent.forEach { r ->
                    append("\n• #").append(r.roundId).append(' ')
                    append(r.maxRawInput.ifEmpty { r.finalPreedit }.ifEmpty { "(空)" })
                    append(" → ")
                    val committed = r.committedText.ifEmpty { "(未上屏)" }
                    append(committed)
                    append(" [").append(r.outcome.label)
                    if (r.selectedIndex >= 0) append(" idx=").append(r.selectedIndex)
                    if (r.backspaceCount > 0) append(" 退格×").append(r.backspaceCount)
                    if (r.maxCompLatencyMs >= 0) append(' ').append(r.maxCompLatencyMs).append("ms")
                    r.autoCapturedReason?.let { append(" ⚠").append(it) }
                    append(']')
                    if (r.topCandidates.isNotEmpty()) {
                        val cands = r.topCandidates.take(4).joinToString(" / ") { "${it.text}(${it.sourceTag})" }
                        append("\n   候选：$cands")
                    }
                }
            }
        }
    }

    @Synchronized
    fun clearAll() {
        activeRound = null
        history.clear()
        capturedJsonLines.clear()
        autoCaptureCount = 0
        manualReportCount = 0
        lastTouchDownEndMs = 0L
        storageDir?.let { dir ->
            runCatching {
                File(dir, "badcases.jsonl").takeIf { it.exists() }?.delete()
                File(dir, "badcases.prev.jsonl").takeIf { it.exists() }?.delete()
            }
        }
    }

    @Synchronized
    internal fun snapshotHistoryForTest(): List<TypingRound> = history.toList()

    private fun formatFloat(v: Float): String {
        val rounded = kotlin.math.round(v * 100f) / 100f
        return rounded.toString()
    }

    private fun escapeJson(value: String): String = buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
    }
}
