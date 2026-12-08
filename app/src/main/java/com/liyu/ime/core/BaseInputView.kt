/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.core

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Resources
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.widget.PopupMenu
import android.widget.Toast
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.liyu.ime.R
import com.liyu.core.RimeMessage
import com.liyu.daemon.RimeSession
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeManager
import com.liyu.data.theme.ThemePrefs
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.candidates.CandidateForgetting
import com.liyu.ime.keyboard.InputFeedbackManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import splitties.dimensions.dp
import splitties.views.dsl.core.withTheme
import kotlin.math.max

abstract class BaseInputView(
    val service: TrimeInputMethodService,
    val rime: RimeSession,
    val scope: ThemeScope,
) : ConstraintLayout(service) {
    /** The theme config; geometry is theme-scoped, colors go through [scope.colors]. */
    val theme: Theme
        get() = scope.theme

    protected abstract fun handleRimeMessage(it: RimeMessage<*>)

    private var messageHandlerJob: Job? = null

    private fun setupRimeMessageHandler() {
        messageHandlerJob =
            service.lifecycleScope.launch {
                rime.run { messageFlow }.collect {
                    // Skip only stale display snapshots; the service independently
                    // consumes every commit, action, option and unhandled key in order.
                    if (isCurrentDisplayMessage(it)) handleRimeMessage(it)
                }
            }
    }

    protected fun isCurrentDisplayMessage(it: RimeMessage<*>): Boolean = when (it) {
        is RimeMessage.CompositionMessage ->
            service.acceptsCurrentEditorDisplay && rime.run { compositionCached === it.data }
        is RimeMessage.BulkCandidatesMessage -> isCurrentDisplayContext(it.context)
        is RimeMessage.PagedCandidatesMessage -> isCurrentDisplayContext(it.context)
        else -> true
    }

    /**
     * A candidate page may only be painted while the screen still shows the response it was
     * built from.
     *
     * The test is the response id the publisher stamped on the page ([CandidateContext.isCurrentPage]),
     * not the identity of the publisher's cached composition: the inline preedit modes hand out
     * a fresh (empty) composition object for every response, so comparing objects dropped the
     * page of the response that had just been published. A page from an older response is still
     * rejected, because publishing any newer response advances the stamp.
     */
    private fun isCurrentDisplayContext(context: com.liyu.core.CandidateContext?): Boolean {
        if (!service.acceptsCurrentEditorDisplay) return false
        if (context == null) return true
        val sameResponse = context.isCurrentPage()
        val sameSchema = rime.run { context.schemaId == schemaCached.schemaId }
        if (!sameResponse || !sameSchema) {
            com.liyu.ime.smart.FastTypeTrace.log(
                "cand page dropped sameResponse=$sameResponse sameSchema=$sameSchema " +
                    "preedit=${context.composition.preedit}",
            )
        }
        return sameResponse && sameSchema
    }

    var handleMessages = false
        set(value) {
            field = value
            if (field) {
                if (messageHandlerJob == null) {
                    setupRimeMessageHandler()
                }
            } else {
                messageHandlerJob?.cancel()
                messageHandlerJob = null
            }
        }

    val themedContext = context.withTheme(android.R.style.Theme_DeviceDefault_Settings)

    private var candidateActionMenu: PopupMenu? = null

    /**
     * Long-press menu for one candidate row.
     *
     * The menu is *per ability*, not per row: `librime`'s `Context::DeleteCandidate` returns
     * true no matter whether anything was deleted (`gear/memory.cc:141` only acts on
     * `Phrase` candidates), so a menu item that has no storage behind it reads as a dead
     * tap. [CandidateForgetting] decides the family from what the host can see, and this
     * method only ever offers an item the family can actually honour:
     *
     * - number-association row ([forgetKey] != null): delete the memory entry by key,
     *   drop the row, confirm with haptics, and offer the management screen;
     * - word-association row ([forgetKey] != null, [forgetFamily] = WordAssociation):
     *   delete that one `from → to` pair and drop the row;
     * - engine word row: the engine's own delete-by-index, as before;
     * - anything else (symbol rows, correction/sentence rows, emoji, punctuation,
     *   prediction continuations): no menu at all.
     */
    fun showCandidateActionMenu(
        idx: Int,
        text: String,
        view: View,
        global: Boolean,
        comment: String = "",
        expected: com.liyu.core.CandidateContext? = null,
        selection: com.liyu.core.CandidateSelection? = null,
        forgetKey: String? = null,
        forgetFamily: CandidateForgetting.Family = CandidateForgetting.Family.NumberMemory,
    ) {
        if (!service.candidateActionAvailable(selection?.context ?: expected)) return
        val family = CandidateForgetting.familyOf(
            text = text,
            comment = comment,
            engineIndexed = idx >= 0,
            forgetKey = forgetKey,
            forgetFamily = forgetFamily,
        )
        if (family == CandidateForgetting.Family.None) return
        candidateActionMenu?.dismiss()
        candidateActionMenu = null
        val highlightColor = scope.colors.hilitedCandidateTextColor
        val title = buildSpannedString {
            bold {
                color(highlightColor) { append(text) }
            }
        }
        service.lifecycleScope.launch {
            if (!service.candidateActionAvailable(selection?.context ?: expected)) return@launch
            InputFeedbackManager.keyPressVibrate(view, longPress = true)
            candidateActionMenu =
                PopupMenu(themedContext, view).apply {
                    menu.add(title).apply {
                        isEnabled = false
                    }
                    if (comment.isNotBlank()) {
                        val correction = com.liyu.ime.smart.CorrectionPresentation.parse(comment)
                        val detail = when {
                            correction == null -> comment
                            correction.sentence -> "整句候选"
                            else -> "拼音纠错：${correction.original} → ${correction.corrected}"
                        }
                        menu.add(detail).isEnabled = false
                    }
                    when (family) {
                        CandidateForgetting.Family.NumberMemory -> {
                            menu.add(R.string.forget_this_number).setOnMenuItemClickListener {
                                forgetNumberMemory(forgetKey.orEmpty(), view)
                                true
                            }
                            menu.add(R.string.number_memory_manage).setOnMenuItemClickListener {
                                openNumberMemoryManagement()
                                true
                            }
                        }

                        CandidateForgetting.Family.WordAssociation -> {
                            menu.add(R.string.forget_this_association).setOnMenuItemClickListener {
                                forgetWordAssociation(forgetKey.orEmpty(), text, view)
                                true
                            }
                        }

                        CandidateForgetting.Family.UserWord -> {
                            menu.add(R.string.forget_this_word).setOnMenuItemClickListener {
                                service.postCandidateAction(selection?.context ?: expected) {
                                    when {
                                        selection != null -> deleteCandidateIfCurrent(selection)
                                        expected != null -> deleteCandidateIfCurrent(idx, expected)
                                        else -> deleteCandidate(idx, global)
                                    }
                                }
                                true
                            }
                        }

                        CandidateForgetting.Family.None -> Unit
                    }
                    setOnDismissListener {
                        candidateActionMenu = null
                    }
                    show()
                }
        }
    }

    /**
     * Deletes one number-memory entry.
     *
     * The row is a host-rendered association, so there is an engine index to delete; the
     * memory key is the identity. The local snapshot is updated before the strip is rebuilt,
     * so the row disappears in the same gesture rather than after the next refresh.
     */
    private fun forgetNumberMemory(key: String, anchor: View) {
        if (key.isEmpty()) return
        service.postRimeJob {
            val removed = runCatching { deleteNumberMemory(key) }.getOrDefault(false)
            service.lifecycleScope.launch {
                if (!removed) {
                    Toast.makeText(service, R.string.number_memory_delete_failed, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                com.liyu.ime.smart.NumberAssociationController.shared.forget(key)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    anchor.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                } else {
                    anchor.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                afterNumberMemoryForgotten()
            }
        }
    }

    private fun openNumberMemoryManagement() {
        runCatching {
            service.startActivity(
                Intent(service, com.liyu.ime.smart.NumberMemoryActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /**
     * Deletes one `from → to` pair from the word-association table.
     *
     * The store is a plain local file owned by the host, so there is no engine job to
     * post: the row is dropped from the live snapshot immediately, the file is rewritten
     * on the store's queue, and the strip is rebuilt in the same gesture. A row that is
     * already gone (the suggestion was replaced between touch-down and the menu tap)
     * reports failure instead of pretending to have deleted something.
     */
    private fun forgetWordAssociation(
        from: String,
        to: String,
        anchor: View,
    ) {
        if (from.isEmpty() || to.isEmpty()) return
        val removed = com.liyu.ime.smart.WordAssociationController.shared.forget(from, to)
        if (!removed) {
            Toast.makeText(service, R.string.word_association_delete_failed, Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            anchor.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        } else {
            anchor.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        afterWordAssociationForgotten()
    }

    /**
     * A word-association entry was deleted from the candidate strip.
     *
     * The concrete view rebuilds the strip from the live table (only [InputView] renders
     * association rows).
     */
    protected open fun afterWordAssociationForgotten() {}

    /**
     * A number-memory entry was deleted from the candidate strip.
     *
     * The strip is rebuilt from the fresh memory snapshot; the concrete view decides how
     * (only [InputView] renders association rows).
     */
    protected open fun afterNumberMemoryForgotten() {}

    private val navBarBackground by ThemeManager.prefs.navbarBackground

    private val navBarFrameHeight: Int
        get() {
            @SuppressLint("DiscouragedApi")
            val resId = resources.getIdentifier("navigation_bar_frame_height", "dimen", "android")
            return try {
                resources.getDimensionPixelSize(resId)
            } catch (_: Resources.NotFoundException) {
                dp(FALLBACK_NAVBAR_HEIGHT)
            }
        }

    private val ignoreSystemGestureInsets by AppPrefs.defaultInstance().advanced.ignoreSystemGestureInsets

    protected fun getNavBarBottomInset(windowInsets: WindowInsets): Int {
        if (navBarBackground != ThemePrefs.NavbarBackground.FULL) {
            return 0
        }
        val insets = WindowInsetsCompat.toWindowInsetsCompat(windowInsets)
        val navBars = WindowInsetsCompat.Type.navigationBars()
        val gestures = WindowInsetsCompat.Type.systemGestures() or
            WindowInsetsCompat.Type.mandatorySystemGestures()
        return if (ignoreSystemGestureInsets) {
            // check gestures insets and ignore them when it greater than zero
            val gesturesBottom = insets.getInsets(gestures).bottom
            val navBarsBottom = insets.getInsets(navBars).bottom
            if (gesturesBottom > 0) 0 else navBarsBottom
        } else {
            val insetsBottom = insets.getInsets(navBars or gestures).bottom
            if (insetsBottom > 0) max(insetsBottom, navBarFrameHeight) else insetsBottom
        }
    }

    fun dismissCandidateActionMenu() {
        candidateActionMenu?.dismiss()
        candidateActionMenu = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // on API 35+, we must call requestApplyInsets() manually after replacing views,
        // otherwise View#onApplyWindowInsets won't be called. ¯\_(ツ)_/¯
        requestApplyInsets()
    }

    override fun onDetachedFromWindow() {
        handleMessages = false
        dismissCandidateActionMenu()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val FALLBACK_NAVBAR_HEIGHT = 16
    }
}
