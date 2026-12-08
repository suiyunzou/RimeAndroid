/*
 * SPDX-FileCopyrightText: 2024 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.bar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import androidx.annotation.ColorInt
import com.liyu.ime.R
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.after
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add

class CandidateUi(
    override val ctx: Context,
    private val scope: ThemeScope,
    private val compatView: View,
) : Ui {
    private val theme: Theme get() = scope.theme

    val panelBackButton =
        ToolButton(ctx, R.drawable.ic_baseline_keyboard_24, scope).apply {
            visibility = View.GONE
            contentDescription = ctx.getString(R.string.virtual_keyboard)
        }

    val unrollButton =
        ToolButton(ctx, R.drawable.ic_baseline_expand_more_24, scope).apply {
            visibility = View.INVISIBLE
        }

    /**
     * 横屏「整行候选行」末端的下拉箭头（微信输入法同机实测 44 × 25 px）。
     *
     * 与 [unrollButton] 同一个动作（展开候选窗），但只在候选行接管顶栏时出现：那一行里
     * 没有应用图标，也没有右端的圆钮，箭头是唯一的入口。竖屏与工具行状态恒为隐藏。
     */
    val dropdownChevron = CandidateDropdownChevron(ctx).apply {
        visibility = View.GONE
        contentDescription = "展开候选"
    }

    val quickReportButton =
        ToolButton(ctx, scope).apply {
            setTextLabel("🐛", 15f)
            contentDescription = "记一笔问题样本"
            visibility = if (com.liyu.ime.smart.TypingBlackBox.showQuickReportButton) View.VISIBLE else View.GONE
        }

    override val root =
        ctx.constraintLayout {
            add(
                panelBackButton,
                lParams(dp(40)) {
                    centerVertically()
                    startOfParent()
                },
            )
            add(
                unrollButton,
                lParams(dp(40)) {
                    centerVertically()
                    endOfParent()
                },
            )
            add(
                quickReportButton,
                lParams(dp(34)) {
                    centerVertically()
                    before(unrollButton)
                },
            )
            add(
                compatView,
                lParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) {
                    after(panelBackButton, dp(theme.style.candidatePadding / 2))
                    before(quickReportButton)
                },
            )
            // 下拉箭头是**覆盖层**，最后加入：画在候选条之上，命中区不被滚动容器吃掉；
            // 默认 GONE，只有横屏候选行接管顶栏时才打开（竖屏布局与命中区完全不变）。
            add(
                dropdownChevron,
                lParams(dp(CHEVRON_SLOT_DP), ViewGroup.LayoutParams.MATCH_PARENT) {
                    centerVertically()
                    endOfParent()
                },
            )
        }

    /** Restyles the candidate bar after a scheme switch. */
    fun refreshColors() {
        panelBackButton.refreshColors()
        unrollButton.refreshColors()
        quickReportButton.setTextLabel("🐛", 15f)
        dropdownChevron.inkColor = scope.colors.candidateTextColor
    }

    fun syncDiagnosticVisibility() {
        quickReportButton.visibility =
            if (com.liyu.ime.smart.TypingBlackBox.showQuickReportButton) View.VISIBLE else View.GONE
    }

    companion object {
        /** 箭头所在的触控格宽度（dp）：可视箭头 44 × 25 px，两侧各留一点余量。 */
        const val CHEVRON_SLOT_DP = 26
    }
}

/**
 * 「展开候选」下拉箭头：单色线稿 V 形，可视尺寸 44 × 25 px（微信输入法同机实测）。
 *
 * 只画图形，点击完全交给 [View] 自己处理；颜色随主题候选文字色走。
 */
class CandidateDropdownChevron(context: Context) : View(context) {
    @ColorInt var inkColor: Int = 0xFF202124.toInt()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = STROKE_DP * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val cx = width / 2f
        val cy = height / 2f
        // 可视箭头固定 44 × 25 px，超出的部分（窄面板）按比例收，形状不变。
        val halfWidth = minOf(ARROW_WIDTH_PX * density / 2f, width / 2f - STROKE_DP * density)
        val halfHeight = minOf(ARROW_HEIGHT_PX * density / 2f, height / 2f - STROKE_DP * density)
        if (halfWidth <= 0f || halfHeight <= 0f) return
        paint.color = inkColor
        canvas.drawLine(cx - halfWidth, cy - halfHeight / 2f, cx, cy + halfHeight / 2f, paint)
        canvas.drawLine(cx, cy + halfHeight / 2f, cx + halfWidth, cy - halfHeight / 2f, paint)
    }

    private companion object {
        /** 箭头可视宽度（dp）：44 px / 2.8125 = 15.6 dp。 */
        const val ARROW_WIDTH_PX = 15.6f

        /** 箭头可视高度（dp）：25 px / 2.8125 = 8.9 dp。 */
        const val ARROW_HEIGHT_PX = 8.9f

        /** 线宽（dp）：与右端圆钮同一档细线。 */
        const val STROKE_DP = 1.8f
    }
}
