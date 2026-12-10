// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.liyu.util.appContext
import java.io.File
import java.util.concurrent.Executors

/**
 * 纠错反馈学习的**运行期入口**：把「发布一帧候选」「用户上屏」两件事件接到
 * [CorrectionFeedbackRecorder]，再把信号落到 [CorrectionFeedbackStore]。
 *
 * 三条硬约束：
 *
 * 1. **失败一律降级为「无学习」**。文件读不出来、目录建不出来、线程池拿不到——全部
 *    `runCatching` 后当作空表。[scores] 拿不到数据时返回 [CorrectionFeedbackScores.EMPTY]，
 *    此时 [CandidateLayering] 的行为与没有这个功能时逐项相同。**输入法不能因为一个
 *    IO 异常打不出字。**
 * 2. **不阻塞输入路径**。[onFrame] 只动内存里的一帧现场；[onCommit] 最多改两条内存
 *    统计；落盘在单线程上异步做，整表覆盖 + 临时文件 rename（见 [CorrectionFeedbackStore]）。
 * 3. **敏感输入框不学**。调用方（`commitTextWithResult`）在敏感框里根本不调 [onCommit]，
 *    与数字联想/词联想同一条门。
 *
 * 分数快照按「条目版本」缓存：分数只随计数变化，30 天窗口下几秒的年龄差可以忽略，
 * 所以不必每帧重算 2000 条 `exp`。计数一变（[onCommit] / [clear]）就置脏，下一帧重算。
 */
object CorrectionFeedbackRuntime {
    /** 文件名；放在 App 私有目录（`context.filesDir`）里，不进 Room、不联网。 */
    const val FILE_NAME = "correction-feedback.tsv"

    private val lock = Any()
    private val recorder = CorrectionFeedbackRecorder()

    /** 全表；键是 `input\u0001corrected`。 */
    private val entries = LinkedHashMap<String, CorrectionFeedback.Entry>()

    /** 是否已经从文件读过一次（首次读写时懒加载）。 */
    private var loaded = false

    /** 表变过之后分数快照要重算。 */
    @Volatile private var scoresDirty = true

    @Volatile private var snapshot: CorrectionFeedbackScores = CorrectionFeedbackScores.EMPTY

    /** 是否已经有一次整表写入在跑；用来合并连续上屏的多次改动。 */
    private var persistPending = false

    private val store: CorrectionFeedbackStore?
        get() = runCatching {
            storeValue ?: CorrectionFeedbackStore(File(appContext.filesDir, FILE_NAME)).also { storeValue = it }
        }.getOrNull()

    @Volatile private var storeValue: CorrectionFeedbackStore? = null

    private val persistExecutor by lazy {
        runCatching {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "correction-feedback").apply { isDaemon = true }
            }
        }.getOrNull()
    }

    /** 这次排序可用的分数快照；没有任何记忆（或读不出来）时为空快照。 */
    fun scores(): CorrectionFeedbackScores {
        if (!scoresDirty) return snapshot
        return synchronized(lock) {
            if (scoresDirty) {
                loadIfNeededLocked()
                val now = System.currentTimeMillis()
                snapshot = runCatching {
                    CorrectionFeedbackScores.of(entries.values, now)
                }.getOrDefault(CorrectionFeedbackScores.EMPTY)
                scoresDirty = false
            }
            snapshot
        }
    }

    /**
     * 记下这一帧显示出去的候选（横条/展开窗共用）。
     *
     * @param items 显示列表（已分层、已过滤）；行的层与协议头都从它们自己身上读。
     * @param input 这次组合的读音（preedit 或原始输入），内部折成纯字母。
     */
    fun onFrame(items: List<IndexedCandidate>, input: String) {
        if (items.isEmpty()) return
        runCatching {
            val rows = items.map { item ->
                CorrectionFeedbackRecorder.Row(
                    text = item.candidate.text,
                    layer = item.layer,
                    pair = CorrectionFeedback.pairOf(item.candidate.comment),
                )
            }
            recorder.onFrame(input, rows)
        }
    }

    /**
     * 用户上屏了 [committed]：接受/拒绝/不记。
     *
     * 只在**非敏感**输入框里调用（隐私门在调用方）。
     */
    fun onCommit(committed: String) {
        val signal = runCatching { recorder.onCommit(committed) }.getOrNull() ?: return
        when (signal) {
            is CorrectionFeedbackRecorder.Signal.None -> Unit
            is CorrectionFeedbackRecorder.Signal.Accept -> record(signal.pair, accepted = true)
            is CorrectionFeedbackRecorder.Signal.Reject -> signal.pairs.forEach { record(it, accepted = false) }
        }
    }

    /** 学到的对数（设置页展示用）。 */
    fun pairCount(): Int = synchronized(lock) {
        loadIfNeededLocked()
        entries.size
    }

    /** 全部条目快照（诊断与测试用）。 */
    fun entries(): List<CorrectionFeedback.Entry> = synchronized(lock) {
        loadIfNeededLocked()
        entries.values.toList()
    }

    /** 清空学习（设置里的「清除纠错学习」）；返回是否删掉了文件。 */
    fun clear(): Boolean {
        recorder.reset()
        val target = store
        synchronized(lock) {
            entries.clear()
            loaded = true
            scoresDirty = true
            snapshot = CorrectionFeedbackScores.EMPTY
        }
        return runCatching { target?.clear() == true }.getOrDefault(false)
    }

    /** 清掉内存现场（切换输入框时调；不删文件）。 */
    fun resetFrame() {
        runCatching { recorder.reset() }
    }

    private fun record(pair: CorrectionFeedback.Pair, accepted: Boolean) {
        val now = System.currentTimeMillis()
        val value: CorrectionFeedback.Entry
        synchronized(lock) {
            loadIfNeededLocked()
            val old = entries[pair.key]
            value = if (old == null) {
                CorrectionFeedback.Entry(
                    input = pair.input,
                    corrected = pair.corrected,
                    accepts = if (accepted) 1 else 0,
                    rejects = if (accepted) 0 else 1,
                    acceptedAt = if (accepted) now else 0L,
                    rejectedAt = if (accepted) 0L else now,
                )
            } else {
                if (accepted) old.accepted(now) else old.rejected(now)
            }
            entries[value.pair.key] = value
            pruneLocked()
            scoresDirty = true
            persistSoonLocked()
        }
        val score = CorrectionFeedback.score(value, now)
        if (accepted) {
            com.liyu.ime.smart.FastTypeTrace.log(
                "correction-feedback: accept pair=${pair.input}->${pair.corrected} " +
                    "accepts=${value.accepts} rejects=${value.rejects} score=$score",
            )
        } else {
            com.liyu.ime.smart.FastTypeTrace.log(
                "correction-feedback: reject pair=${pair.input}->${pair.corrected} " +
                    "accepts=${value.accepts} rejects=${value.rejects} score=$score",
            )
        }
    }

    /** 超过 [CorrectionFeedback.MAX_PAIRS] 时按「最近一次事件」淘汰最旧的。 */
    private fun pruneLocked() {
        if (entries.size <= CorrectionFeedback.MAX_PAIRS) return
        val kept = CorrectionFeedback.prune(entries.values, CorrectionFeedback.MAX_PAIRS)
        entries.clear()
        kept.forEach { entries[it.pair.key] = it }
    }

    private fun loadIfNeededLocked() {
        if (loaded) return
        loaded = true
        val target = store ?: return
        val rows = runCatching { target.load() }.getOrDefault(emptyList())
        rows.forEach { entries[it.pair.key] = it }
        if (entries.size > CorrectionFeedback.MAX_PAIRS) pruneLocked()
        scoresDirty = true
    }

    private fun persistSoonLocked() {
        if (persistPending) return
        val executor = persistExecutor ?: return
        persistPending = true
        val flushed = runCatching {
            executor.execute {
                // 只在锁里取一份快照，**写盘在锁外**：发布路径（scores()）与这里抢的是同一把
                // 锁，把 IO 关在锁里会让按键等文件。
                val snapshot: List<CorrectionFeedback.Entry>
                synchronized(lock) {
                    persistPending = false
                    snapshot = entries.values.toList()
                }
                runCatching { store?.save(snapshot) }
            }
        }.isSuccess
        if (!flushed) persistPending = false
    }
}
