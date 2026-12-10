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
import splitties.views.dsl.constraintlayout.endToStartOf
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
            // 竖屏候选条右端的展开/收起箭头：图标容器钉到 39 dp（4 dp 内边距 → 31 dp 绘制、
            // 可视 V 形约 15 × 9 dp）。不钉住时它跟随栏高被压到 ~17 dp，可视只有 8.7 × 5.7 dp。
            // 只作用于这一枚按钮，ToolButton 的共用默认值不变。
            setIconExtentDp(UNROLL_ICON_EXTENT_DP)
        }

    /**
     * 横屏「整行候选行」末端的下拉箭头。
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
            // 候选条铺到**箭头左侧**为止：右端按钮仍是覆盖层（见下方 add 顺序），但条本身
            // 到按钮左缘就结束。此前条铺到面板右缘、末枚候选从箭头底下穿过，候选字与箭头
            // 图标叠在一起（实机「组恩的」压在 ⌄ 上），看起来是两个元素打架。
            // 现在末枚候选仍然会被裁（横向滑过去看剩下的），只是裁在箭头左边、不再压字。
            add(
                compatView,
                lParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) {
                    after(panelBackButton, dp(theme.style.candidatePadding / 2))
                    endToStartOf(unrollButton)
                },
            )
            // 右端按钮都在候选条之后加入，画在条之上：候选从它们下面穿过，命中区仍然归按钮。
            add(
                unrollButton,
                lParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT) {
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
        /**
         * 箭头所在的触控格宽度（dp）。
         *
         * 取 40 dp 而不是箭头本身的宽度：这是 Android 的最小可点尺寸，箭头放大后
         * 两侧还各余 9.5 dp，点按不会落在候选上。候选条右侧同步让出这一格
         * （`InputBarDelegate.refreshBarSlots`），最后一枚候选不会被箭头压住。
         */
        const val CHEVRON_SLOT_DP = 40

        /**
         * 竖屏展开按钮的图标容器边长（dp，含 4 dp 内边距）。
         *
         * 39 − 2 × 4 = 31 dp 的绘制尺寸（可视 V 形约 15.5 × 9.6 dp），是 [ToolButton]
         * 共用 24 dp 图标的一档放大；仍收在 40 dp 触控格内，不外扩、不挤占候选。
         */
        const val UNROLL_ICON_EXTENT_DP = 39
    }
}

/**
 * 「展开候选」下拉箭头：单色线稿 V 形，可视
 * [CandidateChevronGeometry.ARROW_WIDTH_DP] × [CandidateChevronGeometry.ARROW_HEIGHT_DP] dp。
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
        strokeWidth = CandidateChevronGeometry.STROKE_DP * density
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
        val (halfWidth, halfHeight) =
            CandidateChevronGeometry.halfExtent(width.toFloat(), height.toFloat(), density)
        if (halfWidth <= 0f || halfHeight <= 0f) return
        paint.color = inkColor
        // V 形以 (cx, cy) 为中心上下对称：端点在 cy ∓ halfHeight，谷底在 cy + halfHeight。
        canvas.drawLine(cx - halfWidth, cy - halfHeight, cx, cy + halfHeight, paint)
        canvas.drawLine(cx, cy + halfHeight, cx + halfWidth, cy - halfHeight, paint)
    }
}
