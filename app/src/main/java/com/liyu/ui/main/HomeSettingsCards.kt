/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsKitDrawables
import com.liyu.ui.settingskit.SettingsPalette
import kotlin.math.ceil
import kotlin.math.max

/** Chooses columns from the space this view receives, including split screen and font scaling. */
internal class HomeSettingsGrid(context: Context) : ViewGroup(context) {
    private val gap = SettingsPalette.dp(context, 12)
    private var columns = 2
    private var rowHeights = IntArray(0)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val available = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        // Leave room for the longest title (six characters), without shrinking system text.
        val minimumCardWidth = max(
            SettingsPalette.dp(context, 152),
            SettingsPalette.dp(context, 32) + ceil(6 * 19 * resources.displayMetrics.scaledDensity).toInt(),
        )
        columns = if (available >= minimumCardWidth * 2 + gap) 2 else 1
        val childWidth = ((available - gap * (columns - 1)) / columns).coerceAtLeast(0)
        rowHeights = IntArray((childCount + columns - 1) / columns)
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            child.measure(
                MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            val row = index / columns
            rowHeights[row] = max(rowHeights[row], child.measuredHeight)
        }
        // Equal-height cards within a row, while every row can grow to fit its own contents.
        for (index in 0 until childCount) {
            getChildAt(index).measure(
                MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(rowHeights[index / columns], MeasureSpec.EXACTLY),
            )
        }
        val height = paddingTop + paddingBottom + rowHeights.sum() + gap * (rowHeights.size - 1).coerceAtLeast(0)
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var y = paddingTop
        for (row in rowHeights.indices) {
            for (column in 0 until columns) {
                val child = getChildAt(row * columns + column) ?: break
                val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) {
                    width - paddingRight - child.measuredWidth - column * (child.measuredWidth + gap)
                } else {
                    paddingLeft + column * (child.measuredWidth + gap)
                }
                child.layout(x, y, x + child.measuredWidth, y + rowHeights[row])
            }
            y += rowHeights[row] + gap
        }
    }

    override fun generateDefaultLayoutParams(): LayoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
}

internal enum class HomeSettingsIcon(val light: Int, val dark: Int) {
    INPUT(0xFF9561CC.toInt(), 0xFFBA8FE6.toInt()),
    DISPLAY(0xFF247CCF.toInt(), 0xFF75BAFF.toInt()),
    LAYOUT(0xFF77777C.toInt(), 0xFFB7B7BE.toInt()),
    KEYS(0xFF13A4B2.toInt(), 0xFF5AD4DF.toInt()),
    WHEEL(0xFFE88A28.toInt(), 0xFFFFB260.toInt()),
    FEEDBACK(0xFFE64777.toInt(), 0xFFFF80A8.toInt()),
    CLIPBOARD(0xFF527CCD.toInt(), 0xFF91B8FF.toInt()),
    DICTIONARY(0xFF39AF66.toInt(), 0xFF74D995.toInt()),
}

/**
 * One accessible navigation target.
 *
 * [horizontal] is the full-width variant used by the 词库/剪贴板 rows: icon on the left,
 * title and explanation stacked on one line's height.
 */
internal class HomeSettingsCard(
    context: Context,
    palette: Palette,
    icon: HomeSettingsIcon,
    title: String,
    summary: String,
    horizontal: Boolean = false,
    action: () -> Unit,
) : LinearLayout(context) {
    init {
        orientation = if (horizontal) HORIZONTAL else VERTICAL
        if (horizontal) gravity = Gravity.CENTER_VERTICAL
        val pad = if (horizontal) 14 else 15
        setPadding(dp(pad), dp(if (horizontal) 12 else 13), dp(pad), dp(if (horizontal) 12 else 13))
        minimumHeight = dp(if (horizontal) 80 else 132)
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "$title，$summary"
        clipToOutline = true
        val pressed = ColorUtils.compositeColors(0x14000000 or (palette.ink and 0x00FFFFFF), palette.group)
        background = StateListDrawable().apply {
            fun surface(color: Int) = SettingsKitDrawables.rounded(context, color, SettingsPalette.RADIUS_GROUP)
            addState(intArrayOf(android.R.attr.state_pressed), surface(pressed))
            addState(intArrayOf(android.R.attr.state_focused), surface(pressed))
            addState(intArrayOf(), surface(palette.group))
        }
        setOnClickListener { action() }
        val iconView = HomeSettingsIconView(context, palette, icon)
        val titleView = TextView(context).apply {
            text = title
            textSize = 18.5f
            setTextColor(palette.ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val summaryView = TextView(context).apply {
            text = summary
            textSize = 13.5f
            // Muted text with sufficient contrast on the card in both appearances.
            setTextColor(ColorUtils.blendARGB(palette.ink, palette.group, if (palette.dark) 0.40f else 0.38f))
            includeFontPadding = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        if (horizontal) {
            addView(iconView, LayoutParams(dp(38), dp(38)).apply { rightMargin = dp(13) })
            val texts = LinearLayout(context).apply { orientation = VERTICAL }
            texts.addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            texts.addView(summaryView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
            addView(texts, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        } else {
            addView(iconView, LayoutParams(dp(38), dp(38)))
            addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
            addView(summaryView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
    }

    private fun dp(value: Int) = SettingsPalette.dp(context, value)

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Button::class.java.name
    }
}

/**
 * The top-of-page entry that used to sit at the bottom: 打开键盘体验 / 体验.
 *
 * It keeps the same card surface and press behaviour as [HomeSettingsCard], with the action
 * button on the right so the whole row remains one target. The leading tile shows the launcher
 * icon, so the card matches what the user sees on the home screen.
 */
internal class HomeHeroCard(
    context: Context,
    palette: Palette,
    icon: Drawable?,
    title: String,
    summary: String,
    actionLabel: String,
    action: () -> Unit,
) : LinearLayout(context) {
    private val iconTile = AppIconTileView(context, palette, icon)
    private val summaryView: TextView
    private val cardTitle = title

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(12), dp(12))
        minimumHeight = dp(78)
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "$title，$summary"
        clipToOutline = true
        val pressed = ColorUtils.compositeColors(0x14000000 or (palette.ink and 0x00FFFFFF), palette.group)
        background = StateListDrawable().apply {
            fun surface(color: Int) = SettingsKitDrawables.rounded(context, color, SettingsPalette.RADIUS_GROUP)
            addState(intArrayOf(android.R.attr.state_pressed), surface(pressed))
            addState(intArrayOf(android.R.attr.state_focused), surface(pressed))
            addState(intArrayOf(), surface(palette.group))
        }
        setOnClickListener { action() }
        addView(iconTile, LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(13) })
        val texts = LinearLayout(context).apply { orientation = VERTICAL }
        texts.addView(
            TextView(context).apply {
                text = title
                textSize = 18.5f
                setTextColor(palette.ink)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                includeFontPadding = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        summaryView =
            TextView(context).apply {
                text = summary
                textSize = 13f
                setTextColor(ColorUtils.blendARGB(palette.ink, palette.group, if (palette.dark) 0.40f else 0.38f))
                includeFontPadding = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        texts.addView(
            summaryView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) },
        )
        addView(texts, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(
            TextView(context).apply {
                text = actionLabel
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = SettingsKitDrawables.rounded(context, ACTION_BLUE, SettingsPalette.RADIUS_PILL)
                isClickable = true
                isFocusable = true
                contentDescription = "体验键盘"
                setOnClickListener { action() }
            },
            LayoutParams(dp(56), dp(30)).apply { leftMargin = dp(10) },
        )
    }

    /** The hint changes with the active input method, so the fragment refreshes it on resume. */
    fun updateSummary(value: String) {
        summaryView.text = value
        contentDescription = "$cardTitle，$value"
    }

    /** The launcher icon can be switched inside the app; keep the tile in sync. */
    fun updateIcon(value: Drawable?) {
        iconTile.setIcon(value)
    }

    private fun dp(value: Int) = SettingsPalette.dp(context, value)

    private companion object {
        /** Same blue as the settings links, readable on the card in both appearances. */
        const val ACTION_BLUE = 0xFF178ED0.toInt()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Button::class.java.name
    }
}

/**
 * 40 dp tile in the card's original rounded plate; the launcher icon is clipped to the same
 * radius, so the header shows exactly the icon the user sees on the home screen.
 */
private class AppIconTileView(
    context: Context,
    private val palette: Palette,
    icon: Drawable?,
) : View(context) {
    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Path()
    private val bounds = RectF()
    private var icon: Drawable? = icon
    private val radius = dp(10f)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setIcon(value: Drawable?) {
        icon = value
        invalidate()
    }

    private fun dp(value: Float) = value * resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        bounds.set(0f, 0f, width.toFloat(), height.toFloat())
        // Keep the card's plate colour underneath; icons with transparency still get a tile.
        plate.style = Paint.Style.FILL
        plate.color = ColorUtils.setAlphaComponent(palette.ink, if (palette.dark) 38 else 25)
        canvas.drawRoundRect(bounds, radius, radius, plate)
        val drawable = icon ?: return
        outline.reset()
        outline.addRoundRect(bounds, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(outline)
        drawable.setBounds(0, 0, width, height)
        drawable.draw(canvas)
        canvas.restore()
    }
}

/** Small original vectors use one drawing weight and a softly tinted tile. */
private class HomeSettingsIconView(
    context: Context,
    private val palette: Palette,
    private val icon: HomeSettingsIcon,
) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tint = if (palette.dark) icon.dark else icon.light

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.scale(width / 40f, height / 40f)
        pen.style = Paint.Style.FILL
        pen.color = ColorUtils.setAlphaComponent(tint, if (palette.dark) 38 else 25)
        canvas.drawRoundRect(RectF(0f, 0f, 40f, 40f), 10f, 10f, pen)
        pen.color = tint
        pen.strokeWidth = 1.8f
        pen.strokeCap = Paint.Cap.ROUND
        pen.strokeJoin = Paint.Join.ROUND
        when (icon) {
            HomeSettingsIcon.INPUT -> {
                pen.textSize = 22f
                pen.typeface = Typeface.DEFAULT
                canvas.drawText("字", 6f, 28f, pen)
                pen.style = Paint.Style.STROKE
                canvas.drawLine(31f, 9f, 31f, 31f, pen)
                canvas.drawLine(28f, 9f, 34f, 9f, pen)
                canvas.drawLine(28f, 31f, 34f, 31f, pen)
            }
            HomeSettingsIcon.DISPLAY -> {
                pen.textSize = 19f
                pen.typeface = Typeface.DEFAULT_BOLD
                canvas.drawText("大", 4f, 27f, pen)
                pen.textSize = 13f
                canvas.drawText("小", 24f, 27f, pen)
            }
            HomeSettingsIcon.LAYOUT -> {
                pen.style = Paint.Style.STROKE
                canvas.drawRoundRect(RectF(7f, 11f, 33f, 29f), 3f, 3f, pen)
                pen.style = Paint.Style.FILL
                for (row in 0..1) for (column in 0..5) {
                    canvas.drawRect(10f + column * 3.6f, 15f + row * 4f, 11.7f + column * 3.6f, 16.7f + row * 4f, pen)
                }
                canvas.drawRoundRect(RectF(13f, 24f, 27f, 26f), 1f, 1f, pen)
            }
            HomeSettingsIcon.KEYS -> {
                pen.style = Paint.Style.STROKE
                val finger = Path().apply {
                    moveTo(17f, 31f)
                    lineTo(11f, 22f)
                    quadTo(9f, 18f, 13f, 19f)
                    lineTo(17f, 23f)
                    lineTo(15f, 11f)
                    quadTo(15f, 7f, 18f, 9f)
                    lineTo(21f, 20f)
                    quadTo(26f, 15f, 29f, 22f)
                    lineTo(31f, 29f)
                    quadTo(27f, 36f, 20f, 33f)
                    close()
                }
                canvas.drawPath(finger, pen)
                canvas.drawArc(RectF(8f, 4f, 25f, 22f), 170f, 180f, false, pen)
            }
            HomeSettingsIcon.WHEEL -> {
                val bolt = Path().apply {
                    moveTo(23f, 6f)
                    lineTo(10f, 23f)
                    lineTo(19f, 23f)
                    lineTo(16f, 34f)
                    lineTo(30f, 17f)
                    lineTo(21f, 17f)
                    close()
                }
                canvas.drawPath(bolt, pen)
            }
            HomeSettingsIcon.FEEDBACK -> {
                val speaker = Path().apply {
                    moveTo(7f, 16f)
                    lineTo(13f, 16f)
                    lineTo(21f, 9f)
                    lineTo(21f, 31f)
                    lineTo(13f, 24f)
                    lineTo(7f, 24f)
                    close()
                }
                canvas.drawPath(speaker, pen)
                pen.style = Paint.Style.STROKE
                canvas.drawArc(RectF(19f, 12f, 31f, 28f), -65f, 130f, false, pen)
                canvas.drawArc(RectF(19f, 7f, 37f, 33f), -65f, 130f, false, pen)
            }
            HomeSettingsIcon.CLIPBOARD -> {
                pen.style = Paint.Style.STROKE
                canvas.drawRoundRect(RectF(9f, 9f, 29f, 32f), 3f, 3f, pen)
                canvas.drawRoundRect(RectF(14f, 6f, 24f, 12f), 2f, 2f, pen)
                canvas.drawLine(14f, 18f, 24f, 18f, pen)
                canvas.drawLine(14f, 23f, 20f, 23f, pen)
                pen.style = Paint.Style.FILL
                pen.color = if (palette.dark) 0xFF29364D.toInt() else 0xFFEAF0FC.toInt()
                canvas.drawCircle(29f, 29f, 7f, pen)
                pen.color = tint
                pen.style = Paint.Style.STROKE
                canvas.drawCircle(29f, 29f, 6f, pen)
                canvas.drawLine(29f, 26f, 29f, 29f, pen)
                canvas.drawLine(29f, 29f, 32f, 30f, pen)
            }
            HomeSettingsIcon.DICTIONARY -> {
                pen.style = Paint.Style.STROKE
                canvas.drawRoundRect(RectF(9f, 7f, 31f, 33f), 3f, 3f, pen)
                canvas.drawLine(13f, 7f, 13f, 33f, pen)
                canvas.drawLine(13f, 29f, 31f, 29f, pen)
                pen.style = Paint.Style.FILL
                pen.typeface = Typeface.DEFAULT_BOLD
                pen.textSize = 15f
                canvas.drawText("字", 15f, 24f, pen)
            }
        }
        canvas.restore()
    }
}
