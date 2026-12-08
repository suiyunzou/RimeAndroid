/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.composition

import android.graphics.drawable.GradientDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewOutlineProvider
import com.osfans.trime.core.CompositionProto
import com.osfans.trime.core.Candidates
import com.osfans.trime.core.SchemaItem
import androidx.core.view.updateLayoutParams
import com.liyu.ime.smart.CorrectionPresentation
import com.liyu.ime.smart.OfflinePrivacyPolicy
import com.liyu.daemon.RimeSession
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.broadcast.InputBroadcastReceiver
import com.liyu.ime.core.TouchEventReceiverWindow
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.views.horizontalPadding
import kotlin.math.ceil

class PreeditDelegate(override val di: DI) :
    DIAware,
    InputBroadcastReceiver {

    private val context: ContextThemeWrapper by instance()
    private val scope: ThemeScope by instance()
    private val rime: RimeSession by instance()
    private val service: TrimeInputMethodService by instance()

    private val theme: Theme
        get() = scope.theme

    /** Applies the text-background styling; re-applied on scheme refreshes. */
    private fun setupPreeditBackground(view: View) {
        if (theme.isIosStyle) {
            view.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            view.clipToOutline = false
            return
        }
        val startRadius = view.dp(theme.preedit.topStartRadius)
        val endRadius = view.dp(theme.preedit.topEndRadius)
        val radii = if (view.layoutDirection == View.LAYOUT_DIRECTION_LTR) {
            floatArrayOf(startRadius, startRadius, endRadius, endRadius, 0f, 0f, 0f, 0f)
        } else {
            floatArrayOf(endRadius, endRadius, startRadius, startRadius, 0f, 0f, 0f, 0f)
        }
        view.background = GradientDrawable().apply {
            setColor(scope.colors.textBackColor)
            shape = GradientDrawable.RECTANGLE
            cornerRadii = radii
        }
        view.clipToOutline = true
        view.outlineProvider = ViewOutlineProvider.BACKGROUND
    }

    val ui =
        PreeditUi(
            context,
            scope,
            setupPreeditView = {
                setupPreeditBackground(this)
                horizontalPadding = if (theme.isIosStyle) maxOf(dp(theme.preedit.horizontalPadding), dp(16))
                    else dp(theme.preedit.horizontalPadding)
            },
            onMoveCursor = { pos ->
                val composition = lastComposition
                service.postEditorJob {
                    if (compositionCached === composition) movePreeditCursorPos(pos)
                }
            },
        ).apply {
            preedit.compactPinyinLine = compactPinyinSchema(rime.run { schemaCached.schemaId })
            root.alpha = theme.preedit.alpha
            root.visibility = if (theme.isIosStyle) View.GONE else View.INVISIBLE
        }

    private fun compactPinyinSchema(id: String): Boolean = theme.isIosStyle &&
        (id.startsWith("wanxiang") || id.startsWith("rime_ice") || id.contains("pinyin"))

    // Reserve one stable line while typing. Other schemas keep the full font metrics.
    val embeddedSlotHeight: Int
        get() = if (ui.preedit.compactPinyinLine) maxOf(context.dp(14), ui.preedit.compactLineHeight)
            else maxOf(context.dp(16), ui.preedit.paint.fontMetrics.let { ceil((it.descent - it.ascent).toDouble()).toInt() })

    override fun onRimeSchemaUpdated(schema: SchemaItem) {
        ui.preedit.compactPinyinLine = compactPinyinSchema(schema.id)
        if (theme.isIosStyle && ui.root.layoutParams != null) {
            ui.root.updateLayoutParams { height = embeddedSlotHeight }
        }
    }

    var onEmbeddedLayoutChanged: ((Boolean) -> Unit)? = null

    fun refreshEmbeddedLayout() = updateVisibility()

    private var embeddedSlotSuppressed = false
    private var hasCandidates = false

    /** Emoji owns this unused slot while attached and restores it before returning to the keyboard. */
    fun setEmbeddedSlotSuppressed(suppressed: Boolean): Int {
        if (!theme.isIosStyle || embeddedSlotSuppressed == suppressed) return 0
        val reclaimed = if (suppressed) ui.root.height.takeIf { it > 0 } ?: embeddedSlotHeight else 0
        embeddedSlotSuppressed = suppressed
        updateVisibility()
        return reclaimed
    }

    private fun updateVisibility() {
        if (theme.isIosStyle && !embeddedSlotSuppressed) {
            onEmbeddedLayoutChanged?.invoke(ui.visible || hasCandidates)
        }
        ui.root.visibility = when {
            theme.isIosStyle && embeddedSlotSuppressed -> View.GONE
            theme.isIosStyle -> if (ui.visible || hasCandidates) View.VISIBLE else View.GONE
            ui.visible -> View.VISIBLE
            else -> View.INVISIBLE
        }
    }

    /** Restyles the text and its background after a scheme switch. */
    fun refreshColors() {
        ui.refreshColors()
        setupPreeditBackground(ui.preedit)
    }

    private val touchEventReceiverWindow = TouchEventReceiverWindow(ui.root)

    /** 拼音行的命中结果：第几个拼音字母、整行字母数，以及该处的 librime 字节光标。 */
    data class PreeditHit(val letterIndex: Int, val lineLetters: Int, val byteCaret: Int)

    private fun isPinyinLetter(char: Char): Boolean =
        char.isLetter() && Character.UnicodeScript.of(char.code) == Character.UnicodeScript.LATIN

    /**
     * 屏幕坐标落在拼音行的哪一处。
     *
     * 九宫格拖动改拼靠它把手指位置换算成音节序号：只用现成的文字布局，不猜宽度。
     * 拼音行不可见或纵坐标不在行内时返回 null。
     */
    fun preeditHitAt(screenX: Float, screenY: Float): PreeditHit? {
        val view = ui.preedit
        if (view.visibility != View.VISIBLE || view.width == 0 || view.height == 0) return null
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        if (screenY < location[1] || screenY > location[1] + view.height) return null
        val text = view.text
        val horizontal = if (view.compactPinyinLine) view.renderedHorizontalOffset else view.scrollX.toFloat()
        val offset = view.getOffsetForPosition(screenX - location[0] + horizontal, view.height / 2f)
            .coerceIn(0, text.length)
        return PreeditHit(
            letterIndex = (0 until offset).count { isPinyinLetter(text[it]) },
            lineLetters = text.count(::isPinyinLetter),
            byteCaret = PreeditOffsets.displayOffsetToByteOffset(text, offset),
        )
    }

    /** 拼音行整行的拼音字母数；拖动改拼把它当坐标基准。 */
    fun preeditLineLetterCount(): Int = ui.preedit.text.count(::isPinyinLetter)

    /** 拼音行在屏幕上的横向范围。手指不在行上也靠它按比例挑音节。 */
    data class PreeditLine(val left: Float, val width: Float, val letterCount: Int)

    /** 拼音行的屏幕横向范围与字母数；行没显示或没有字母时返回 null。 */
    fun preeditLine(): PreeditLine? {
        val view = ui.preedit
        if (view.visibility != View.VISIBLE || view.width == 0) return null
        val letterCount = view.text.count(::isPinyinLetter)
        if (letterCount == 0) return null
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return PreeditLine(location[0].toFloat(), view.width.toFloat(), letterCount)
    }

    /** 第 [letterIndex] 个拼音字母起点的 librime 字节光标；没有这个字母时返回 -1。 */
    fun preeditByteCaretAtLetter(letterIndex: Int): Int {
        if (letterIndex < 0) return -1
        val text = ui.preedit.text
        var seen = 0
        text.forEachIndexed { offset, char ->
            if (!isPinyinLetter(char)) return@forEachIndexed
            if (seen == letterIndex) return PreeditOffsets.displayOffsetToByteOffset(text, offset)
            seen++
        }
        return if (seen == letterIndex) PreeditOffsets.displayOffsetToByteOffset(text, text.length) else -1
    }

    private var lastComposition = CompositionProto()
    private var correction: CorrectionPresentation.Hint? = null
    private var previewText: String? = null
    fun showTypingPreview(text: String?, composition: CompositionProto?) {
        previewText = text
        if (composition != null && composition !== lastComposition) {
            lastComposition = composition
            correction = null
        }
        render()
    }

    private fun render() {
        val preview = previewText
        // 安全输入下这一格什么都不显示：密码框里被掩掉的字不该在预编辑里重新露出来。
        // 只是不画，`lastComposition` 仍然保留，离开敏感框后下一次刷新照常显示。
        val sensitive = OfflinePrivacyPolicy.sensitiveEditor
        if (!sensitive && preview != null) ui.updateTypingPreview(preview)
        else ui.update(if (sensitive) CompositionProto() else lastComposition, correction)
        updateVisibility()
        if (!theme.isIosStyle && ui.visible) touchEventReceiverWindow.show()
        else touchEventReceiverWindow.dismiss()
    }

    override fun onCandidateListUpdate(data: Candidates.Bulk) {
        hasCandidates = data.candidates.isNotEmpty()
        // An optional repair below the active candidate must not underline the raw input.
        correction = if (OfflinePrivacyPolicy.sensitiveEditor) null else data.candidates.getOrNull(data.highlighted)
            ?.let { CorrectionPresentation.parse(it.comment) }?.takeUnless { it.sentence }
        render()
    }

    override fun onCompositionUpdate(data: CompositionProto) {
        lastComposition = data
        if (data.length == 0) correction = null
        if (previewText == null) render()
    }
}
