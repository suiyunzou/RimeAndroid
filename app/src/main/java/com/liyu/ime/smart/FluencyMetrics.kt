// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.os.SystemClock
import java.util.ArrayDeque

/**
 * 打字流畅度埋点。
 *
 * 只测三个数，都是用户能感知的：
 * * 引擎就绪 —— 进程起来到第一条 Rime 任务跑完的毫秒数（启动埋点）；
 * * 按键 → 组合 —— 一次按键到候选栏出现该键内容的毫秒数（取 p50/p95， continual 记录）；
 * * 提交 —— 组合串上屏的毫秒数。
 *
 * 全部在内存里滚动 128 个样本，不写盘、不联网；开发者页按需读取。
 * 采样是纯时间戳差，热路径上只付一次 [SystemClock.uptimeMillis] 的成本。
 */
object FluencyMetrics {
    private const val SAMPLES = 128

    /** 进程冷启动起点，由 [noteEngineReady] 之前的第一个调用点填。 */
    @Volatile var processStartUptime: Long = 0

    @Volatile private var engineReadyMs = -1L
    @Volatile private var lastKeyForComposition = -1L
    @Volatile private var lastKeyForCommit = -1L

    private val compositionSamples = ArrayDeque<Long>()
    private val commitSamples = ArrayDeque<Long>()

    private var compositionCount = 0L
    private var commitCount = 0L

    // Touch-order counters. They answer "why did a letter arrive out of order"
    // without needing a logcat timeline, because each number is unambiguous:
    // a settle that failed, a tap the controller judged to be a tap and then
    // dropped, an event rejected as stale, or a commit older than one before it.
    private var settleTry = 0L
    private var settleOk = 0L
    private var droppedTap = 0L
    private var staleEvent = 0L
    private var orderBreak = 0L
    private var orderSamples = 0L
    private var lastCommitSeq = 0

    /** 引擎第一次跑完任务时调用；重复调用不覆盖。 */
    @Synchronized fun noteEngineReady() {
        if (engineReadyMs < 0) {
            val start = if (processStartUptime > 0) processStartUptime else android.os.SystemClock.uptimeMillis()
            engineReadyMs = SystemClock.uptimeMillis() - start
        }
    }

    /** 一次按键入口（onKey/onText）。 */
    fun noteKey() {
        if (suspended()) return
        val now = SystemClock.uptimeMillis()
        lastKeyForComposition = now
        lastKeyForCommit = now
    }

    /**
     * 敏感输入框内所有采样入口直接空转。
     *
     * 这里不是「少记一条」而是「一条都不记」：密码框里的按键、组合与上屏都在这个开关后面停掉，
     * 连同 [TypingBlackBox] 的耗时字段一起不产生。顺手把待配对的按键时间戳清掉，否则退出敏感框
     * 后的第一次组合会拿密码框里的按键时间算差值，等于把两个编辑器的输入串起来。
     */
    private fun suspended(): Boolean {
        if (!OfflinePrivacyPolicy.sensitiveEditor) return false
        lastKeyForComposition = -1L
        lastKeyForCommit = -1L
        return true
    }

    /** 组合串更新时调用；[nonEmpty] 区分「有内容」与「清空」。 */
    @Synchronized fun noteComposition(nonEmpty: Boolean) {
        if (suspended()) return
        if (!nonEmpty) {
            lastKeyForComposition = -1L
            return
        }
        val start = lastKeyForComposition
        lastKeyForComposition = -1L
        if (start <= 0) return
        val delta = SystemClock.uptimeMillis() - start
        if (delta in 0..2_000) {
            if (compositionSamples.size >= SAMPLES) compositionSamples.pollFirst()
            compositionSamples.addLast(delta)
            compositionCount++
            TypingBlackBox.noteCompositionLatency(delta)
        }
    }

    /** 组合串上屏时调用。 */
    @Synchronized fun noteCommit() {
        if (suspended()) return
        val start = lastKeyForCommit
        lastKeyForCommit = -1L
        if (start <= 0) return
        val delta = SystemClock.uptimeMillis() - start
        if (delta in 0..2_000) {
            if (commitSamples.size >= SAMPLES) commitSamples.pollFirst()
            commitSamples.addLast(delta)
            commitCount++
            TypingBlackBox.noteCommitLatency(delta)
        }
    }

    /** A second finger arrived while this press was still held; see settle result. */
    @Synchronized fun noteSettleAttempt() {
        if (suspended()) return
        settleTry++
        TypingBlackBox.noteSettleAttempt()
    }

    /** The overlap settled the older press, so its letter keeps the DOWN order. */
    @Synchronized fun noteSettleCommitted() {
        if (suspended()) return
        settleOk++
    }

    /** The press was classified as a tap and then produced no character. */
    @Synchronized fun noteDroppedTap() {
        if (suspended()) return
        droppedTap++
    }

    /** A touch event was rejected as belonging to an older Android gesture. */
    @Synchronized fun noteStaleEvent() {
        if (suspended()) return
        staleEvent++
    }

    /**
     * One letter entered the Rime queue with its DOWN number. A number lower than
     * one already committed is an ordering violation the user sees as two letters
     * swapping places.
     */
    @Synchronized fun noteLetterCommit(pressSeq: Int) {
        if (pressSeq <= 0) return
        if (suspended()) return
        // 有样本但零违例和「完全没有样本」是两件事，摘要必须能区分。
        orderSamples++
        if (pressSeq < lastCommitSeq) {
            orderBreak++
            TypingBlackBox.noteOrderBreak()
        } else {
            lastCommitSeq = pressSeq
        }
    }

    private fun percentile(queue: ArrayDeque<Long>, fraction: Double): Long {
        if (queue.isEmpty()) return -1
        val sorted = queue.sorted()
        val index = ((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    /** 开发者页的一行摘要；无样本时给出明确文案而不是空数字。 */
    /** 单行状态，用于设置页那一行；p50/p95 全表只在 ⓘ 弹窗里展开。 */
    @Synchronized fun summaryLine(): String {
        if (compositionCount == 0L && commitCount == 0L) return "暂无样本"
        val composition = if (compositionCount == 0L) "组合 暂无" else "组合 p50 ${percentile(compositionSamples, 0.50)}ms"
        val commit = if (commitCount == 0L) "上屏 暂无" else "上屏 p50 ${percentile(commitSamples, 0.50)}ms"
        return "$composition · $commit"
    }

    @Synchronized fun summary(): String {
        val ready = if (engineReadyMs in 0..59_999) "${engineReadyMs}ms" else "未记录"
        val p50 = percentile(compositionSamples, 0.50)
        val p95 = percentile(compositionSamples, 0.95)
        val cp50 = percentile(commitSamples, 0.50)
        val cp95 = percentile(commitSamples, 0.95)
        return buildString {
            append("引擎就绪：$ready")
            append('\n')
            if (compositionCount == 0L) {
                append("按键→组合：暂无样本")
            } else {
                append("按键→组合：p50 ${p50}ms · p95 ${p95}ms（近 ${compositionSamples.size} 次）")
            }
            append('\n')
            if (commitCount == 0L) {
                append("按键→上屏：暂无样本")
            } else {
                append("按键→上屏：p50 ${cp50}ms · p95 ${cp95}ms（近 ${commitSamples.size} 次）")
            }
            append('\n')
            if (settleTry == 0L && droppedTap == 0L && staleEvent == 0L && orderBreak == 0L && orderSamples == 0L) {
                append("触控顺序：暂无样本")
            } else {
                append("重叠结算：$settleOk/$settleTry 次成功")
                append(" · 丢字母 $droppedTap · 迟到事件 $staleEvent · 顺序违例 $orderBreak")
            }
        }
    }

    /** 诊断用：清空滚动样本，保留引擎就绪值。 */
    @Synchronized fun resetSamples() {
        compositionSamples.clear()
        commitSamples.clear()
        compositionCount = 0
        commitCount = 0
        settleTry = 0
        settleOk = 0
        droppedTap = 0
        staleEvent = 0
        orderBreak = 0
        orderSamples = 0
        lastCommitSeq = 0
    }
}
