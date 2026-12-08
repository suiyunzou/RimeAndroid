/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.window

import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.children
import androidx.core.view.updateLayoutParams
import androidx.transition.Transition
import androidx.transition.TransitionManager
import androidx.transition.TransitionSet
import com.liyu.ime.R
import com.liyu.ime.broadcast.InputBroadcaster
import com.liyu.ime.keyboard.KeyboardWindow
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import timber.log.Timber

class BoardWindowManager(override val di: DI) : DIAware {
    private val context by instance<ContextThemeWrapper>()
    private val broadcaster by instance<InputBroadcaster>()
    private val keyboardWindow by instance<KeyboardWindow>()

    private val cachedResidentWindows = mutableMapOf<ResidentWindow.Key, Pair<BoardWindow, View?>>()

    private var currentWindow: BoardWindow? = null
    private var currentView: View? = null
    private var sharedFooter: FrameLayout? = null

    /** Total board heights include this row; custom boards only lay out their body. */
    val footerHeight: Int get() = keyboardWindow.footerHeight

    private val content by lazy { FrameLayout(context) }

    /** Rebuild only when the keyboard geometry changes, never for ordinary page switches. */
    fun refreshFooter() {
        val host = view
        sharedFooter?.let { host.removeView(it) }
        sharedFooter = keyboardWindow.createFooterView()?.also {
            host.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, it.minimumHeight, Gravity.BOTTOM))
        }
        placeFooter(currentWindow)
    }

    private fun placeFooter(window: BoardWindow?) {
        // The main keyboard already renders these exact KeyViews. Every other
        // board shares one persistent copy, including legacy and future boards.
        val show = window != null && window !== keyboardWindow && sharedFooter != null
        sharedFooter?.visibility = if (show) View.VISIBLE else View.GONE
        content.updateLayoutParams<FrameLayout.LayoutParams> {
            bottomMargin = if (show) footerHeight else 0
        }
    }

    fun refreshFooterColors() {
        sharedFooter?.children?.forEach { it.invalidate() }
    }

    private fun prepareAnimation(
        exitAnimation: Transition?,
        enterAnimation: Transition?,
        remove: View,
        add: View,
    ) {
        enterAnimation?.addTarget(add)
        exitAnimation?.addTarget(remove)
        TransitionManager.beginDelayedTransition(
            content,
            TransitionSet().apply {
                enterAnimation?.let { addTransition(it) }
                exitAnimation?.let { addTransition(it) }
                duration = 100
            },
        )
    }

    fun <R> cacheResidentWindow(
        window: R,
        createView: Boolean = false,
    ) where R : BoardWindow, R : ResidentWindow {
        if (window.key in cachedResidentWindows) {
            if (cachedResidentWindows[window.key]!!.first === window) {
                Timber.d("Skip adding resident window $window")
            } else {
                throw IllegalStateException("${window.key} is already occupied")
            }
        }
        broadcaster.addReceiver(window)
        val view = if (createView) window.onCreateView() else null
        cachedResidentWindows[window.key] = window to view
    }

    fun attachWindow(windowKey: ResidentWindow.Key) {
        cachedResidentWindows[windowKey]?.let { (window, _) ->
            attachWindow(window)
        } ?: throw IllegalStateException("$windowKey is not a known resident window key")
    }

    fun attachWindow(window: BoardWindow) {
        if (window === currentWindow) {
            Timber.d("Skip attaching $window")
            return
        }
        val newView =
            if (window is ResidentWindow) {
                cachedResidentWindows[window.key]?.second ?: window
                    .onCreateView()
                    .also { cachedResidentWindows[window.key] = window to it }
            } else {
                broadcaster.addReceiver(window)
                window.onCreateView()
            }
        if (currentWindow != null) {
            val oldWindow = currentWindow!!
            val oldView = currentView!!
            if (sharedFooter != null || oldWindow.keepsKeyboardFooter && window.keepsKeyboardFooter) {
                // Keep the footer and its touch target stationary through every
                // reference-theme page, not only emoji and symbols.
                TransitionManager.endTransitions(content)
            } else {
                prepareAnimation(
                    oldWindow.exitAnimation(window),
                    window.enterAnimation(oldWindow),
                    oldView,
                    newView,
                )
            }
            oldWindow.onDetached()
            content.removeView(oldView)
            broadcaster.onWindowDetached(oldWindow)
            Timber.d("Detach $oldWindow")
            if (oldWindow !is ResidentWindow) {
                broadcaster.removeReceiver(oldWindow)
            }
        }
        if (window is ResidentWindow) {
            window.beforeAttached()
        }
        placeFooter(window)
        content.apply { add(newView, lParams(matchParent, matchParent)) }
        currentView = newView
        Timber.d("Attach $window")
        window.onAttached()
        currentWindow = window
        broadcaster.onWindowAttached(window)
    }

    /** Restyles the window currently on screen after a scheme switch. */
    fun refreshColors() {
        currentWindow?.refreshColors()
        refreshFooterColors()
    }

    val view: FrameLayout by lazy { context.frameLayout(R.id.input_window).apply {
        addView(content, FrameLayout.LayoutParams(matchParent, matchParent))
    } }

    fun isAttached(window: BoardWindow) = currentWindow === window
}
