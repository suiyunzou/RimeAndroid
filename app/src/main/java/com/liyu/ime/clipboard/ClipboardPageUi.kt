/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.clipboard

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.symbol.SpacesItemDecoration
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.recyclerview.recyclerView

class ClipboardPageUi(override val ctx: Context, private val scope: ThemeScope) : Ui {
    val recyclerView = recyclerView {
        if (!scope.theme.isIosStyle) addItemDecoration(SpacesItemDecoration(dp(4)))
        itemAnimator = null
    }
    private val empty = TextView(ctx).apply {
        textSize = 15f
        gravity = Gravity.CENTER
        setPadding(dp(20), dp(16), dp(20), dp(16))
        visibility = View.GONE
    }

    override val root = view(::FrameLayout) {
        add(recyclerView, lParams(matchParent, matchParent))
        add(empty, lParams(matchParent, matchParent))
    }

    fun showEmpty(show: Boolean, message: String) {
        empty.text = message
        refreshColors()
        empty.visibility = if (show) View.VISIBLE else View.GONE
        recyclerView.visibility = if (show) View.GONE else View.VISIBLE
    }

    fun refreshColors() { empty.setTextColor(scope.colors.keyTextColor) }
}
