/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.bar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.keyboard.LandscapeShape
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui

/**
 * 横屏顶栏右端的形态按钮组。
 *
 * V1.0.11 第十轮按微信输入法同机实测重排：**两枚圆钮**，直径 32 dp、圆心间距 45.5 dp、
 * 统一 1.8 dp 细线稿，与左端的应用图标（同为 32 dp 圆钮）对称。
 *
 * - 第一枚：悬浮 ↔ 回全横屏（对角双箭头 ↖↘ 线稿）；
 * - 第三枚：回完整 26 键布局（圆角矩形键盘 + 内部分隔点线稿）。
 *
 * 中间那枚（剪贴板）本轮不实现：不占槽位，也不留空档，两枚圆钮相邻右对齐。
 *
 * 竖屏隐藏，由 [com.liyu.ime.core.InputView] 按形态决定可见性；横屏出现候选行时整行交给
 * 候选行（连应用图标一起隐掉），本组同样隐藏。
 */
class LandscapeShapeButtonsUi(
    override val ctx: Context,
    private val scope: ThemeScope,
) : Ui {

    val floatingButton = ShapeIconButton(ctx).apply {
        glyph = ShapeIconButton.Glyph.FLOATING
        contentDescription = "悬浮键盘"
    }

    val splitButton = ShapeIconButton(ctx).apply {
        glyph = ShapeIconButton.Glyph.SPLIT
        contentDescription = "分割键盘"
    }

    val layoutButton = ShapeIconButton(ctx).apply {
        glyph = ShapeIconButton.Glyph.KEYBOARD26
        contentDescription = "切换布局（26 键 / 九宫格）"
    }

    override val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        visibility = View.GONE
        listOf(floatingButton, splitButton, layoutButton).forEach {
            addView(it, LinearLayout.LayoutParams(dp(BUTTON_PITCH_DP.toInt()), ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    /**
     * 当前形态：悬浮图标据此显示选中态。
     *
     * 没有「值相同就跳过」的短路：按钮画成什么样只由这一份模型派生，任何一次写入都重新
     * 对齐一遍，避免「形态已经回落普通、某个按钮还留着选中态」。
     */
    var shape: LandscapeShape = LandscapeShape.NORMAL
        set(value) {
            field = value
            applyVisualState()
        }

    /**
     * 悬浮面板的缩放系数：顶栏图标与按键、字符按同一比例等比缩放（BUG-02）。
     *
     * 竖屏与其余形态恒为 1。写入会同步三枚圆钮的槽宽与绘制直径；组宽
     * [groupWidthPx] 也按同一系数折算，顶栏右侧留白随之变化，图标不再在窄面板里
     * 挤到字符上。
     */
    var panelScale: Float = 1f
        set(value) {
            val clamped = value.coerceIn(MIN_SCALE, MAX_SCALE)
            if (field == clamped) return
            field = clamped
            val pitchPx = ctx.dp((BUTTON_PITCH_DP * clamped).toInt())
            listOf(floatingButton, splitButton, layoutButton).forEach {
                it.panelScale = clamped
                (it.layoutParams as? LinearLayout.LayoutParams)?.width = pitchPx
            }
            root.requestLayout()
        }

    /** 全键盘还是九宫格，只影响「回 26 键」图标要不要画成禁用态。 */
    var layoutIsT9: Boolean = false
        set(value) {
            field = value
            applyVisualState()
        }

    /**
     * 旧版「分割」槽位的可用性。
     *
     * 分割按钮已从顶栏移除（第三枚改为「回完整 26 键布局」），这个属性只为兼容
     * [com.liyu.ime.core.InputView] 的调用点保留，不再影响任何一枚按钮的显示。
     */
    var splitAvailable: Boolean = true
        set(value) {
            field = value
            applyVisualState()
        }

    /**
     * 一次写完形态、布局与分割可用性，再统一重画。
     *
     * [com.liyu.ime.core.InputView] 每次刷新形态都走这里，三个值永远一起更新，不会出现
     * 「面板已经回落普通、按钮还是选中」这种中间态。
     */
    fun bind(
        shape: LandscapeShape,
        layoutIsT9: Boolean,
        splitAvailable: Boolean,
    ) {
        this.shape = shape
        this.layoutIsT9 = layoutIsT9
        this.splitAvailable = splitAvailable
    }

    private fun applyVisualState() {
        floatingButton.isSelected = shape == LandscapeShape.FLOATING
        splitButton.isSelected = shape == LandscapeShape.SPLIT
        layoutButton.t9 = layoutIsT9
        // 分割在九宫格下不可用：用 INVISIBLE 保留槽位，三枚圆钮的位置不互相顶替。
        splitButton.visibility = if (splitAvailable) View.VISIBLE else View.INVISIBLE
        floatingButton.invalidate()
        splitButton.invalidate()
        layoutButton.invalidate()
    }

    /**
     * 按钮组当前占的宽度（px），顶栏内容要按它让位。
     *
     * 恒为三个槽位（悬浮 / 分割 / 切换布局），槽宽 = 圆心间距 45.5 dp × 面板缩放。
     */
    val groupWidthPx: Int
        get() = (ctx.dp(BUTTON_PITCH_DP.toInt()) * panelScale).toInt() * BUTTON_SLOTS

    var onShapeSelected: ((LandscapeShape) -> Unit)? = null
    var onLayoutToggle: (() -> Unit)? = null

    init {
        applyVisualState()
        floatingButton.setOnClickListener {
            onShapeSelected?.invoke(
                if (shape == LandscapeShape.FLOATING) LandscapeShape.NORMAL else LandscapeShape.FLOATING,
            )
        }
        splitButton.setOnClickListener {
            if (splitButton.visibility != View.VISIBLE && shape != LandscapeShape.SPLIT) {
                return@setOnClickListener
            }
            onShapeSelected?.invoke(
                if (shape == LandscapeShape.SPLIT) LandscapeShape.NORMAL else LandscapeShape.SPLIT,
            )
        }
        // 第三枚：26 键 ↔ 九宫格。之前只在九宫格时才发事件，26 键状态下点了完全没反应。
        layoutButton.setOnClickListener { onLayoutToggle?.invoke() }
        refreshColors()
    }

    /** 换配色后重算图标墨色（圆底与图标线稿各自取色）。 */
    fun refreshColors() {
        val colors = runCatching { scope.colors }.getOrNull() ?: return
        val ink = colors.candidateTextColor
        // 圆底：键帽色向键盘底混一档，浅色主题上是一枚近白圆钮，深色主题上是比面板亮一档
        // 的灰圆钮——两种主题上都看得到「一个圆」，不会糊成面板底色。
        val plate = ColorUtils.blendARGB(colors.keyBackColor, colors.keyboardBackColor, 0.18f)
        listOf(floatingButton, layoutButton).forEach {
            it.inkColor = ink
            it.plateColor = ColorUtils.setAlphaComponent(plate, PLATE_ALPHA)
        }
    }

    companion object {
        /** 圆心间距（dp）：微信输入法同机实测 45.5 dp（128 px）；视觉上就是两枚圆钮的间距。 */
        const val BUTTON_PITCH_DP = 45.5f

        /** 圆钮直径（dp）：与应用图标同一档，45.5 dp 间距里居中。 */
        const val CIRCLE_DIAMETER_DP = 32f

        /** 组里恒有三个槽位（悬浮 / 分割 / 切换布局），分割不可用时仍占位。 */
        const val BUTTON_SLOTS = 3

        /** 圆底不透明度（0–255）：保留一点底色，图标线稿仍然压得住。 */
        const val PLATE_ALPHA = 236

        /** [panelScale] 的护栏：与悬浮面板缩放上下限同档，防止异常值把图标画没。 */
        const val MIN_SCALE = 0.5f
        const val MAX_SCALE = 2f
    }
}

/**
 * 一枚圆钮：32 dp 圆底 + 18 dp 单色线稿，两种状态（普通/选中）只差图标浓度。
 *
 * 触摸完全交给 [View] 自己处理（[isClickable] + 点击监听），按下、抬起、取消与无障碍点击
 * 都与系统控件一致。
 */
class ShapeIconButton(context: Context) : View(context) {

    enum class Glyph { FLOATING, SPLIT, KEYBOARD26 }

    var glyph: Glyph = Glyph.FLOATING
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** 九宫格时「回 26 键」画成实心提醒态，否则与其它图标同浓度。 */
    var t9: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /**
     * 面板缩放系数（1 = 主题原值）：圆底、线稿与线宽都按它缩放，
     * 让顶栏图标跟着悬浮面板等比变化（BUG-02）。
     */
    var panelScale: Float = 1f
        set(value) {
            val clamped = value.coerceIn(
                LandscapeShapeButtonsUi.MIN_SCALE,
                LandscapeShapeButtonsUi.MAX_SCALE,
            )
            if (field == clamped) return
            field = clamped
            invalidate()
        }

    @ColorInt var inkColor: Int = 0xFF202124.toInt()
        set(value) {
            field = value
            invalidate()
        }

    @ColorInt var plateColor: Int = 0xECFFFFFF.toInt()
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private fun dp(value: Float): Float = value * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(GLYPH_STROKE_DP)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = true
    }

    override fun setSelected(selected: Boolean) {
        if (isSelected == selected) return
        super.setSelected(selected)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize(dp(LandscapeShapeButtonsUi.BUTTON_PITCH_DP).toInt(), widthMeasureSpec),
            resolveSize(dp(MIN_HEIGHT_DP).toInt(), heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val cx = width / 2f
        val cy = height / 2f
        // 圆底：直径 32 dp × 面板缩放，顶栏比它还矮时按可用高度收，圆永远是正圆。
        val diameter = minOf(
            dp(LandscapeShapeButtonsUi.CIRCLE_DIAMETER_DP * panelScale),
            minOf(width, height).toFloat(),
        )
        if (diameter <= 0f) return
        val radius = diameter / 2f
        fillPaint.color = plateColor
        canvas.drawCircle(cx, cy, radius, fillPaint)

        val box = dp(ICON_SIZE_DP * panelScale)
        val ink = if (isSelected || t9) inkColor else ColorUtils.setAlphaComponent(inkColor, IDLE_ALPHA)
        fillPaint.color = ink
        linePaint.color = ink
        linePaint.strokeWidth = dp(GLYPH_STROKE_DP * panelScale)

        // 图标按 18 dp 的方框居中缩放：顶栏高低变化时图标不跟着变形。
        val checkpoint = canvas.save()
        canvas.translate(cx - box / 2f, cy - box / 2f)
        when (glyph) {
            Glyph.FLOATING -> drawFloating(canvas, box)
            Glyph.SPLIT -> drawSplit(canvas, box)
            Glyph.KEYBOARD26 -> drawKeyboard26(canvas, box)
        }
        canvas.restoreToCount(checkpoint)
    }

    /**
     * 悬浮 ↔ 回全横屏：一对**对角双箭头**（↖ ↘）。
     *
     * 微信输入法同机实测的语义：这一枚是「形状切换」，悬浮态点它回到全横屏。
     */
    private fun drawFloating(canvas: Canvas, box: Float) {
        val unit = box / 24f
        linePaint.strokeWidth = dp(GLYPH_STROKE_DP * panelScale)
        // 左上箭头
        canvas.drawLine(4.2f * unit, 9.4f * unit, 9.4f * unit, 4.2f * unit, linePaint)
        canvas.drawLine(4.2f * unit, 4.2f * unit, 9.6f * unit, 4.2f * unit, linePaint)
        canvas.drawLine(4.2f * unit, 4.2f * unit, 4.2f * unit, 9.6f * unit, linePaint)
        // 右下箭头
        canvas.drawLine(19.8f * unit, 14.6f * unit, 14.6f * unit, 19.8f * unit, linePaint)
        canvas.drawLine(19.8f * unit, 19.8f * unit, 14.4f * unit, 19.8f * unit, linePaint)
        canvas.drawLine(19.8f * unit, 19.8f * unit, 19.8f * unit, 14.4f * unit, linePaint)
    }

    /** 分割：左右两块实心面板，中间留一道明确的缝。 */
    private fun drawSplit(canvas: Canvas, box: Float) {
        val unit = box / 24f
        fillPaint.color = linePaint.color
        rect.set(2.5f * unit, 3.5f * unit, 10.8f * unit, 20.5f * unit)
        canvas.drawRoundRect(rect, 2.6f * unit, 2.6f * unit, fillPaint)
        rect.set(13.2f * unit, 3.5f * unit, 21.5f * unit, 20.5f * unit)
        canvas.drawRoundRect(rect, 2.6f * unit, 2.6f * unit, fillPaint)
    }

    /**
     * 回完整 26 键布局 / 切换布局：**圆角矩形键盘 + 内部分隔点**。
     *
     * 旧版画的是两排实心键块，被读成「勾选/方框」；这一版只留一个键盘外框，内部用点线
     * 表示键位，与左端的应用图标同一种线稿语言。
     */
    private fun drawKeyboard26(canvas: Canvas, box: Float) {
        val unit = box / 24f
        linePaint.strokeWidth = dp(GLYPH_STROKE_DP * panelScale)
        // 外框：一枚横放的圆角矩形（2.6 / 5.4 - 21.4 / 18.6）。
        rect.set(2.6f * unit, 5.4f * unit, 21.4f * unit, 18.6f * unit)
        canvas.drawRoundRect(rect, 3.2f * unit, 3.2f * unit, linePaint)
        // 内部分隔：两排小点（4 + 4）+ 底排一条短横，表示 26 键的三排键位。
        fillPaint.color = linePaint.color
        val dot = 1.5f * unit
        val startX = 6.0f * unit
        val stepX = 3.2f * unit
        for (row in 0 until 2) {
            val top = 8.9f * unit + row * 3.1f * unit
            for (column in 0 until 4) {
                val left = startX + column * stepX
                canvas.drawCircle(left, top, dot / 2f, fillPaint)
            }
        }
        canvas.drawLine(7.4f * unit, 16.9f * unit, 16.6f * unit, 16.9f * unit, linePaint)
    }

    private companion object {
        /** 顶栏比 40 dp 格还矮时（窄主题）仍按这高度测，图标会自己缩到可用高度。 */
        const val MIN_HEIGHT_DP = 40

        /** 图标画布（dp）：圆底 32 dp 里的线稿视觉尺寸。 */
        const val ICON_SIZE_DP = 18f

        /** 图标统一线宽（dp）：微信同机实测 1.5–2 dp 档，取 1.8 dp。 */
        const val GLYPH_STROKE_DP = 1.8f

        /** 未选中态的图标透明度（0–255）：比选中态淡一档。 */
        const val IDLE_ALPHA = 0xB0
    }
}
