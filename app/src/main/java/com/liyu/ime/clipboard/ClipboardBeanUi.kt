/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.clipboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.liyu.ime.R
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.keyboard.GestureFrame
import splitties.dimensions.dp
import splitties.resources.drawable
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.endToStartOf
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable
import splitties.views.setPaddingDp

class ClipboardBeanUi(
    override val ctx: Context,
    private val scope: ThemeScope,
) : Ui {
    private val theme: Theme get() = scope.theme

    val textView =
        textView {
            minLines = 1
            maxLines = if (theme.isIosStyle) 2 else 4
            textSize = 14f
            typeface = theme.fonts.key
            if (theme.isIosStyle) setPaddingDp(18, 12, 6, 12) else setPaddingDp(8, 4, 8, 4)
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(scope.colors.keyTextColor)
        }

    val segmentButton = TextView(ctx).apply {
        text = "›"
        textSize = 28f
        gravity = Gravity.CENTER
        isFocusable = true
        visibility = if (theme.isIosStyle) View.VISIBLE else View.GONE
    }
    private val separator = View(ctx).apply {
        visibility = if (theme.isIosStyle) View.VISIBLE else View.GONE
    }

    val pin =
        imageView {
            imageDrawable =
                drawable(R.drawable.ic_baseline_push_pin_24)!!.apply {
                    setTint(scope.colors.keySymbolColor)
                    setAlpha(0.3f)
                }
        }

    val layout =
        constraintLayout {
            add(
                textView,
                lParams(if (theme.isIosStyle) 0 else matchParent, wrapContent) {
                    centerVertically()
                    startOfParent()
                    if (theme.isIosStyle) endToStartOf(segmentButton) else endOfParent()
                },
            )
            add(segmentButton, lParams(dp(48), 0) {
                topOfParent()
                bottomOfParent()
                endOfParent()
            })
            add(separator, lParams(0, dp(1)) {
                startOfParent(dp(18))
                endOfParent(dp(18))
                bottomOfParent()
            })
            add(
                pin,
                lParams(dp(12), dp(12)) {
                    bottomOfParent(dp(2))
                    endOfParent(dp(if (theme.isIosStyle) 54 else 2))
                },
            )
        }

    override val root =
        GestureFrame(ctx).apply {
            isClickable = true
            minimumHeight = dp(if (theme.isIosStyle) 64 else 30)
            background =
                scope.decorDrawable(
                    "key_back_color",
                    "key_border_color",
                    dp(theme.style.keyBorder),
                    dp(theme.style.roundCorner),
                )
            add(layout, lParams(matchParent, matchParent))
            layoutParams = lParams(matchParent, wrapContent)
        }

    fun setBean(
        text: String,
        pinned: Boolean,
    ) {
        textView.text = text
        root.contentDescription = "粘贴记录 ${text.take(128)}"
        segmentButton.contentDescription = "分词记录 ${text.take(128)}"
        pin.visibility = if (pinned) View.VISIBLE else View.GONE
    }

    /** Restyles the row after a scheme switch. */
    fun refreshColors() {
        textView.setTextColor(scope.colors.keyTextColor)
        segmentButton.setTextColor(ColorUtils.setAlphaComponent(scope.colors.keyTextColor, 130))
        separator.setBackgroundColor(ColorUtils.setAlphaComponent(scope.colors.keyTextColor, 24))
        pin.drawable?.setTint(scope.colors.keySymbolColor)
        root.background = if (theme.isIosStyle) {
            RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(scope.colors.keyTextColor, 24)),
                android.graphics.drawable.ColorDrawable(Color.TRANSPARENT), null)
        } else
            scope.decorDrawable(
                "key_back_color",
                "key_border_color",
                ctx.dp(theme.style.keyBorder),
                ctx.dp(theme.style.roundCorner),
            )
    }
}
