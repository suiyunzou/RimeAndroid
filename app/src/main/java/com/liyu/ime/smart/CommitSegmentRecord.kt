// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.view.KeyEvent
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/**
 * 连续上屏台账：记下本输入法在一个编辑器会话里连续 commit 的文本段，供 ⌫ 的
 * 「下拨清空本次连续上屏 / 上拨原样恢复」使用。
 *
 * 引擎不会把上屏后的文本交回来（`librime` 的 editor 只在 `IsComposing()` 时接键），
 * 所以「本次连续上屏」只能由输入法自己记账。这里刻意把动作条件收得很窄，任一不成立就
 * 什么都不做——宁可这次清空失败，也不删掉用户没有授权我们删的文字：
 *
 * - 同一编辑器会话：换编辑器（`onStartInput`/`onFinishInput`）立即清空；
 * - 相邻两次上屏的间隔不超过 [gapMillis]（默认 5 秒，可调）；
 * - 期间光标没有移动、没有非空选区；
 * - 回读 `getTextBeforeCursor(total)` 确实以台账结尾，宿主改写或粘贴过就不认；
 * - 不是敏感输入（密码、验证码等）：敏感时既不记账也不清空。
 *
 * 清空优先一次 `deleteSurroundingText(total, 0)`；宿主拒绝时退回逐拍退格，并只把真正
 * 删掉的那一段（尾部后缀）留给上拨恢复，避免恢复出根本没删过的字。
 */
internal object CommitSegmentRecord {
    /** 台账最多保留多少段，超出丢最早的。 */
    const val MAX_SEGMENTS = 32

    /** 台账最多保留多少 UTF-16 字符。 */
    const val MAX_CHARS = 1024

    /** 相邻两次上屏的默认最大间隔。 */
    const val DEFAULT_GAP_MS = 5000L

    /** 主题或手势可以绑定的「清空本次连续上屏」。 */
    const val CLEAR_ACTION = "action:clear_committed"

    /** 主题或手势可以绑定的「恢复上一次清空」。 */
    const val RESTORE_ACTION = "action:restore_committed"

    private val segments = ArrayDeque<String>()
    private var lastCommitAtMs = 0L

    /** 上一次清空掉、等待上拨恢复的原文。 */
    private var pendingRestore = ""

    /** [pendingRestore] 的生成时刻：和其他边界一样受 [gapMillis] 约束。 */
    private var pendingRestoreAtMs = 0L

    /** 台账允许的最大 commit 间隔，单位毫秒。 */
    var gapMillis: Long = DEFAULT_GAP_MS

    @Synchronized
    fun snapshot(): List<String> = segments.toList()

    @Synchronized
    fun clear() {
        segments.clear()
        lastCommitAtMs = 0L
        pendingRestore = ""
        pendingRestoreAtMs = 0L
    }

    /**
     * 记一段上屏。同一会话内相邻两段间隔超过 [gapMillis] 时先清空，避免把很久以前的
     * 文本也算进「本次连续上屏」；任何新的上屏也会让「上拨恢复」的落点失效，顺手丢掉
     * 待恢复的原文——宁可恢复失效，也不把旧文本插到别处。
     */
    @Synchronized
    fun record(text: String, nowMs: Long) {
        if (text.isEmpty()) return
        if (OfflinePrivacyPolicy.sensitiveEditor) {
            clear()
            return
        }
        if (segments.isNotEmpty() && (nowMs < lastCommitAtMs || nowMs - lastCommitAtMs > gapMillis)) {
            segments.clear()
        }
        pendingRestore = ""
        pendingRestoreAtMs = 0L
        segments.addLast(text)
        lastCommitAtMs = nowMs
        trim()
    }

    /** 返回一段可以被清空的连续上屏文本；不满足边界条件返回空串。 */
    @Synchronized
    fun clearable(editor: Editor, nowMs: Long): String {
        if (segments.isEmpty()) return ""
        if (OfflinePrivacyPolicy.sensitiveEditor) {
            clear()
            return ""
        }
        if (nowMs < lastCommitAtMs || nowMs - lastCommitAtMs > gapMillis) {
            clear()
            return ""
        }
        val joined = segments.joinToString("")
        if (joined.isEmpty()) return ""
        val selection = safely<Selection?>(null) { editor.selection() }
        val before = safely<CharSequence?>(null) { editor.before(joined.length) }
        if (selection == null || selection.start != selection.end ||
            before == null || !before.toString().endsWith(joined)
        ) {
            // 光标移动、选区非空或宿主改写过文本：台账作废，这一次什么都不做。
            clear()
            return ""
        }
        return joined
    }

    /**
     * 清空台账里的连续上屏文本。返回 true 表示这次动作被接管（不论实际删掉几个字），
     * 调用方不要再去发退格键。false 表示没有可清空的内容或不满足边界条件。
     */
    @Synchronized
    fun clearCommitted(editor: Editor, nowMs: Long): Boolean {
        val joined = clearable(editor, nowMs)
        if (joined.isEmpty()) return false
        var removed = joined
        if (!safely(false) { editor.deleteBefore(joined.length) }) {
            // 一次删整段的路径被宿主拒绝（Compose/WebView 常见），退回逐拍退格。
            var deletedChars = 0
            val total = joined.codePointCount(0, joined.length)
            for (index in 0 until total) {
                if (!safely(false) { editor.backspace() }) {
                    deletedChars = index
                    break
                }
                deletedChars = index + 1
            }
            // 退格从尾部往前删，只有尾部 deletedChars 个字符是真的没了，恢复也只还回这一段。
            removed = if (deletedChars >= total) {
                joined
            } else {
                joined.substring(joined.offsetByCodePoints(0, total - deletedChars))
            }
        }
        pendingRestore = removed
        pendingRestoreAtMs = nowMs
        segments.clear()
        lastCommitAtMs = nowMs
        return true
    }

    /**
     * 原样恢复上一次清空掉的文本。只在清空之后、且仍在 [gapMillis] 窗口内的第一次拨动有效
     * （`onStartInput`/`onFinishInput` 与任何新上屏都会把它清掉），并且光标必须是空选区，
     * 避免插到用户自己挪走的位置。
     */
    @Synchronized
    fun restoreCommitted(editor: Editor, nowMs: Long): Boolean {
        val text = pendingRestore
        if (text.isEmpty()) return false
        // 清空之后过太久、或时钟异常：落点已经无法保证，直接作废。
        if (nowMs < pendingRestoreAtMs || nowMs - pendingRestoreAtMs > gapMillis) {
            pendingRestore = ""
            pendingRestoreAtMs = 0L
            return false
        }
        if (OfflinePrivacyPolicy.sensitiveEditor) {
            pendingRestore = ""
            pendingRestoreAtMs = 0L
            return false
        }
        val selection = safely<Selection?>(null) { editor.selection() }
        if (selection == null || selection.start != selection.end) return false
        if (!safely(false) { editor.commit(text) }) return false
        pendingRestore = ""
        pendingRestoreAtMs = 0L
        // 恢复回来的这一段仍然属于「本次连续上屏」，可以再次被清空。
        segments.clear()
        segments.addLast(text)
        lastCommitAtMs = nowMs
        return true
    }

    private fun trim() {
        while (segments.size > MAX_SEGMENTS) segments.removeFirst()
        while (segments.size > 1 && segments.joinToString("").length > MAX_CHARS) segments.removeFirst()
    }

    internal data class Selection(val start: Int, val end: Int)

    internal interface Editor {
        fun selection(): Selection?
        fun before(length: Int): CharSequence?
        fun deleteBefore(count: Int): Boolean
        fun backspace(): Boolean
        fun commit(text: String): Boolean
    }

    private inline fun <T> safely(fallback: T, block: () -> T): T =
        try { block() } catch (_: Exception) { fallback }

    private class ConnectionEditor(private val connection: InputConnection) : Editor {
        override fun selection(): Selection? {
            val text = connection.getExtractedText(ExtractedTextRequest(), 0) ?: return null
            if (text.startOffset < 0 || text.selectionStart < 0 || text.selectionEnd < 0) return null
            val start = text.startOffset.toLong() + text.selectionStart
            val end = text.startOffset.toLong() + text.selectionEnd
            if (start > Int.MAX_VALUE || end > Int.MAX_VALUE) return null
            return Selection(start.toInt(), end.toInt())
        }

        override fun before(length: Int): CharSequence? = connection.getTextBeforeCursor(length, 0)

        override fun deleteBefore(count: Int): Boolean = connection.deleteSurroundingText(count, 0)

        override fun backspace(): Boolean {
            val down = safely(false) {
                connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            }
            val up = safely(false) {
                connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
            }
            return down && up
        }

        override fun commit(text: String): Boolean = connection.commitText(text, 1)
    }

    fun clearCommitted(connection: InputConnection?, nowMs: Long): Boolean =
        connection?.let { clearCommitted(ConnectionEditor(it), nowMs) } ?: false

    fun restoreCommitted(connection: InputConnection?, nowMs: Long): Boolean =
        connection?.let { restoreCommitted(ConnectionEditor(it), nowMs) } ?: false
}
