/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import android.content.Context
import android.view.KeyEvent
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.theme.Theme
import com.liyu.data.theme.model.KeyActionToken
import com.liyu.data.theme.model.TextKeyboard
import com.liyu.data.theme.model.orAbsent
import com.liyu.ime.keyboard.KeyboardPrefs.isLandscapeMode
import com.liyu.ime.smart.NumericPageMarks
import com.liyu.ime.smart.ReferenceQwertyGeometry
import splitties.bitflags.hasFlag
import splitties.dimensions.dp
import kotlin.math.abs
import kotlin.math.pow

/** 從YAML中加載鍵盤配置，包含多個[按鍵][Key]。  */
@Suppress("ktlint:standard:property-naming")
class Keyboard(
    private val context: Context,
    private val theme: Theme,
    /**
     * 这块键盘实际铺按键的宽度（px）。
     *
     * 等于键盘视图宽度，也就是「屏宽 − 两侧主题留白」，**不是**屏宽：横屏留白
     * （`keyboard_padding_land`）有 30 dp，按键区比屏幕窄 60 dp。
     * [KeyboardWindow] 必须用它（而不是 [Context.getResources] 的屏宽）反推分割面板宽度。
     */
    val allowedWidth: Int,
    selfConfig: TextKeyboard? = null,
    /**
     * 横屏分割形态是否生效。
     *
     * 形态只有窗口知道（分割只在普通横屏、非九宫格时可用），所以由
     * [KeyboardWindow] 传进来；为 false 时读到的比例一律按 0 处理，
     * 普通/悬浮形态因此**完全不受**「空格分割比例」影响。
     */
    splitRequested: Boolean = false,
    /**
     * 横屏「按键区」的精确高度（px），0 = 不限。
     *
     * 由 [KeyboardWindow] 按「面板高度 − 顶栏 − 底部留白」传进来（见
     * [com.liyu.ime.core.InputView]）。横屏拿到它以后键帽高度恒等于主题每行
     * `height`（32 dp = 96 px），多出来的像素只分给行缝，**不再按高度预算等比压缩**；
     * 于是 224 dp 的面板里 4 行键帽加 3 条行缝恰好铺满。
     */
    landscapeBodyPx: Int = 0,
) {

    /** 按鍵默認水平間距  */
    internal val horizontalGap: Int =
        resolvePositive(selfConfig?.horizontalGap, theme.style.horizontalGap) { context.dp(it) }

    /** 默認鍵寬  */
    private val keyWidth: Int = (allowedWidth * theme.style.keyWidth / 100).toInt()

    /** 默認鍵高 (NOTE: 无需 dp 转换，会被 keyboardHeight 等比例缩放) */
    private val keyHeight: Int =
        resolvePositive(selfConfig?.height?.toInt(), theme.style.keyHeight)

    /** 默認行距  */
    internal val verticalGap: Int =
        resolvePositive(selfConfig?.verticalGap, theme.style.verticalGap) { context.dp(it) }

    /** 默認按鍵圓角半徑  */
    val roundCorner: Float =
        resolveNonNegative(selfConfig?.roundCorner, theme.style.roundCorner)

    /** 默認按鍵邊框寬度  */
    val keyBorder: Int =
        resolveNonNegative(selfConfig?.keyBorder, theme.style.keyBorder)

    /** 鍵盤的Shift鍵  */
    var mShiftKey: Key? = null
    var mCtrlKey: Key? = null
    var mAltKey: Key? = null
    var mMetaKey: Key? = null
    var mSymKey: Key? = null

    /**
     * Total height of the keyboard, including the padding and keys
     *
     * @return the total height of the keyboard
     */
    var height = 0
        private set

    /**
     * Total width of the keyboard, including left side gaps and keys, but not any gaps on the right
     * side.
     */
    var minWidth = 0
        private set

    /** List of keys in this keyboard  */
    private val mKeys = mutableListOf<Key>()
    val appearanceStateKeys = mutableListOf<Key>()
    var modifier = 0
        private set

    var firstPressedKeyIndex: Int = -1

    /** Keyboard default ascii mode  */
    val asciiMode = selfConfig?.asciiMode == 1
    val resetAsciiMode = selfConfig?.resetAsciiMode ?: true
    var lastAsciiMode: Boolean = asciiMode

    // Option notifications carry the new mode before the native status snapshot refreshes.
    var displayedAsciiMode: Boolean? = null

    /** Explicit symbol latch shared by all fingers; labels remain alphabetic. */
    var flickSymbolsLocked: Boolean = false
        set(value) {
            field = value
            flickSymbolsRevision++
        }
    var flickSymbolsRevision: Long = 0L
        private set

    val landscapeKeyboard: String? = selfConfig?.landscapeKeyboard

    /**
     * 是否按横屏度量排版（主题自带横屏族时，横屏默认即为 true）。
     *
     * 键面字号、宽度/高度预算都以它为前提；竖屏恒为 false。
     */
    val landscapeMetrics: Boolean get() = context.isLandscapeMode()
    private val preferredSplitPercent by AppPrefs.defaultInstance().keyboard.splitSpacePercent

    /**
     * 生效的「空格分割比例」（0–200，0 = 不分）。
     *
     * SPLIT 形态**不再依赖主题声明分割布局**：主题写了正值优先，否则用设置，两者都没有时
     * 按参考档 100%（见 [resolveSplitPercent]）。否则 `default_land` 这类没写
     * `landscape_split_percent` 的横屏页，点了「分割」按钮只会亮按钮、布局不动。
     * 非分割形态一律为 0。[KeyboardWindow] 拿这个值配同一套几何算面板，保证按键布局与
     * 面板边界同源。
     */
    val splitSpacePercent: Int =
        if (splitRequested) {
            resolveSplitPercent(selfConfig?.landscapeSplitPercent ?: 0, preferredSplitPercent)
        } else {
            0
        }

    /**
     * 中间分割缝的宽度（px），与面板、缺口共用 [LandscapeShapeGeometry.splitGeometry]。
     *
     * 目标值是**两块键帽之间** 145 dp（435 px）：键帽视图左右各留 `horizontalGap / 2` 的内边距，
     * 面板缝里因此天然含掉一整个 `horizontalGap`，所以基准缝要先减掉它，视觉宽度才正好 145 dp。
     * 为 0 时按键按整幅宽度铺，不做任何分割缩放。
     */
    val splitGap: Int =
        if (splitSpacePercent > 0) {
            val baseGap = (context.dp(LandscapeShapeGeometry.SPLIT_GAP_DP) - horizontalGap).coerceAtLeast(1)
            LandscapeShapeGeometry.splitGeometry(allowedWidth, splitSpacePercent, baseGap).gap
        } else {
            0
        }

    private val isSplit: Boolean = splitSpacePercent > 0 && splitGap > 0

    // Variables for pre-computing nearest keys.
    private val labelTransform = selfConfig?.labelTransform ?: TextKeyboard.LabelTransform.NONE
    private var mCellWidth = 0
    private var mCellHeight = 0
    private var gridNeighbors: Array<IntArray?>? = null

    private val proximityThreshold: Int =
        (keyWidth * SEARCH_DISTANCE).pow(2).toInt() // Square it for comparison
    val isLock = selfConfig?.lock ?: false // 切換程序時記憶鍵盤
    val asciiKeyboard: String? = selfConfig?.asciiKeyboard // 英文鍵盤

    var keyboardHeight: Int =
        if (theme.isIosStyle && !context.isLandscapeMode()) {
            context.dp(com.liyu.ime.smart.SmartInputPrefs(context).legacyReferenceKeyboardHeight + 36)
        } else
        resolvePositive(
            selfConfig?.let {
                pickLandscape(it.keyboardHeight, it.keyboardHeightLand, context.isLandscapeMode())
            },
            pickLandscape(
                theme.style.keyboardHeight,
                theme.style.keyboardHeightLand,
                context.isLandscapeMode(),
            ),
        ) { context.dp(it) }
        private set

    /**
     * 主题/用户给出的原始键盘高度（px），**不随横屏预算缩放**。
     *
     * [keyboardHeight] 会在排版时被改写成缩放后的值，拿它当预算基准会被上一次缩放
     * 「粘住」：预算越算越小、键帽越压越扁。预算一律按这个值算。
     */
    val naturalHeight: Int = keyboardHeight

    private val expandKeypressArea: Boolean by AppPrefs.defaultInstance().keyboard.expandKeypressArea

    /** Bottom globe/voice row; hiding it also removes its height from the keyboard. */
    private val showFooterBar: Boolean by AppPrefs.defaultInstance().keyboard.showFooterBar

    var usesReferenceLetterGeometry = false
        private set
    var usesReferenceRowGeometry = false
        private set
    var referenceControlHeight = 0
        private set

    /**
     * Whether this page leads with the scrollable punctuation strip.
     *
     * True only on the numeric page. The strip takes the place of the candidate/tool bar, so
     * this page keeps the letter page's height; nothing is added to [keyboardHeight].
     */
    var showsPunctuationStrip = false
        private set

    init {

        if (selfConfig != null) {

            // 分割形态的底排要重排：主题只写了一枚空格，两半各需要一条；123 / 表情 的
            // 权重也要收窄，否则左半只有它们两枚键、会被拉开成两倍宽。
            val keys = if (isSplit) splitBottomRow(selfConfig.keys) else selfConfig.keys
            val keyboardKeyWidth = selfConfig.width

            val maxColumns = if (selfConfig.columns == -1) Int.MAX_VALUE else selfConfig.columns

            // 分割时每行让出一条缝：内容宽度 = 可用宽度 − 缝宽。缝宽来自
            // LandscapeShapeGeometry.splitGeometry，面板与缺口用的是同一次计算，
            // 所以按键缩到哪儿、背景摆到哪儿永远一致。
            val contentWidth = if (isSplit) (allowedWidth - splitGap).coerceAtLeast(1) else allowedWidth

            val oneWeightWidthPx = contentWidth.toFloat() / MAX_TOTAL_WEIGHT

            // total width weight for each row.
            val rowWidthTotalWeight = mutableListOf<Float>()

            // raw height of each row before scaling
            val rowRawHeight = mutableListOf<Int>()

            var x = 0
            var column = 0
            var rowHeight = keyHeight
            var totalKeyWidth = 0f

            // determine row count, row heights, total row weights; does not create Key objects
            for (key in keys) {

                // determine the width weight of this key
                val keyWidthWeight =
                    if (key.width == 0f && key.click.orAbsent != null) keyboardKeyWidth else key.width

                val widthPx = (keyWidthWeight * allowedWidth / MAX_TOTAL_WEIGHT).toInt()

                // wrap to next row if column or width limit is reached
                if (column >= maxColumns || x + widthPx > allowedWidth) {
                    rowWidthTotalWeight.add(totalKeyWidth)
                    rowRawHeight.add(rowHeight)
                    x = 0
                    column = 0
                    totalKeyWidth = 0f
                }

                // first key of a row defines the row height
                if (column == 0) {
                    rowHeight = if (key.height > 0) key.height.toInt() else keyHeight
                }

                totalKeyWidth += keyWidthWeight

                // only clickable keys count toward column count
                if (key.click.orAbsent != null) {
                    column++
                }

                x += widthPx
            }

            rowWidthTotalWeight.add(totalKeyWidth)
            rowRawHeight.add(rowHeight)

            val rows = rowRawHeight.size
            val rawHeightSum = rowRawHeight.sum()

            // 行高（px）。竖屏沿用「按 keyboardHeight 等比缩放」，横屏改成
            // 「键帽 = 主题每行 height，剩下的高度全给行缝」：
            //
            // 主题的 keyboard_height_land（224 dp）是**整块面板**的高度，扣掉顶栏 52 dp 与
            // 底部导航留白后，按键区由 [landscapeBodyPx] 精确给出。横屏若继续把它当
            // 「缩放目标」，键帽就会被压成 26 dp；这里把键帽钉在主题值（32 dp），
            // 差值交给行缝，行高与面板不会互相拉扯。
            val rowHeightScaled = MutableList(rows) { 0 }
            var rowGapPx = 0
            if (context.isLandscapeMode() && rawHeightSum > 0) {
                val density = context.resources.displayMetrics.density
                val fixedHeights = MutableList(rows) { (rowRawHeight[it] * density).toInt() }
                val fixedSum = fixedHeights.sum()
                if (landscapeBodyPx > 0 && landscapeBodyPx < fixedSum) {
                    // 主题行高本身就比按键区高（数字页 4×53 dp 这类页面）：退回等比缩放，
                    // 否则按键会溢出面板压住顶栏。
                    var remain = landscapeBodyPx
                    for (i in 0 until rows - 1) {
                        val h = (fixedHeights[i].toFloat() * landscapeBodyPx / fixedSum).toInt()
                        rowHeightScaled[i] = h
                        remain -= h
                    }
                    rowHeightScaled[rows - 1] = remain
                    keyboardHeight = landscapeBodyPx
                } else {
                    for (i in 0 until rows) rowHeightScaled[i] = fixedHeights[i]
                    rowGapPx =
                        if (landscapeBodyPx > 0 && rows > 1) {
                            (landscapeBodyPx - fixedSum) / (rows - 1)
                        } else {
                            0
                        }
                    keyboardHeight = fixedSum + rowGapPx * (rows - 1)
                }
            } else {
                var remainHeight = keyboardHeight
                val scale = keyboardHeight.toFloat() / rawHeightSum

                // scale row heights to keyboardHeight; last row absorbs rounding errors
                for (i in 0 until rows - 1) {
                    val h = (rowRawHeight[i] * scale).toInt()
                    rowHeightScaled[i] = h
                    remainHeight -= h
                }

                rowHeightScaled[rows - 1] = remainHeight
            }

            var xPos = 0
            var yPos = 0
            var row = 0
            column = 0

            var rowWeightAccumulo = 0f
            var currentRowHeight = rowHeightScaled[0]

            // indicates whether the split gap has been inserted in the current row
            var splitInserted = false

            minWidth = 0

            val spacers = mutableListOf<Triple<Int, Int, Int>>()

            // create Key objects, assign position, size, offsets
            for (textKey in keys) {

                val keyWidthWeight =
                    if (textKey.width == 0f && textKey.click.orAbsent != null) keyboardKeyWidth else textKey.width

                val widthPx = (keyWidthWeight * oneWeightWidthPx).toInt()

                // wrap to next row if limits are exceeded
                if (column >= maxColumns || xPos + widthPx > allowedWidth) {
                    xPos = 0
                    yPos += currentRowHeight + rowGapPx
                    row++
                    column = 0
                    rowWeightAccumulo = 0f
                    splitInserted = false
                    currentRowHeight = rowHeightScaled[row]
                }

                rowWeightAccumulo += keyWidthWeight

                val totalWeight = rowWidthTotalWeight[row]

                // if split keyboard layout is enabled, insert split gap at row middle when cumulative width > 50%
                if (isSplit && !splitInserted && rowWeightAccumulo > totalWeight * 0.5f) {
                    splitInserted = true
                    // 缝永远是空的横向位移：让大键吞掉它会跨在面板分界上，
                    // 左右两半再各自缩放一次，正中就露出一块没有内容的空白。
                    xPos += splitGap
                }

                if (textKey.click.orAbsent == null) {
                    if (expandKeypressArea) spacers.add(Triple(xPos, widthPx, row))
                    xPos += widthPx
                    continue
                }

                val key = Key(this, theme, textKey)

                key.keyTextOffsetX = resolveOffset(textKey.keyTextOffsetX, selfConfig.keyTextOffsetX, theme.style.keyTextOffsetX)
                key.keyTextOffsetY = resolveOffset(textKey.keyTextOffsetY, selfConfig.keyTextOffsetY, theme.style.keyTextOffsetY)
                key.keySymbolOffsetX = resolveOffset(textKey.keySymbolOffsetX, selfConfig.keySymbolOffsetX, theme.style.keySymbolOffsetX)
                key.keySymbolOffsetY = resolveOffset(textKey.keySymbolOffsetY, selfConfig.keySymbolOffsetY, theme.style.keySymbolOffsetY)
                key.keyHintOffsetX = resolveOffset(textKey.keyHintOffsetX, selfConfig.keyHintOffsetX, theme.style.keyHintOffsetX)
                key.keyHintOffsetY = resolveOffset(textKey.keyHintOffsetY, selfConfig.keyHintOffsetY, theme.style.keyHintOffsetY)
                key.keyPressOffsetX = resolveOffset(textKey.keyPressOffsetX, selfConfig.keyPressOffsetX, theme.style.keyPressOffsetX)
                key.keyPressOffsetY = resolveOffset(textKey.keyPressOffsetY, selfConfig.keyPressOffsetY, theme.style.keyPressOffsetY)

                key.x = xPos
                key.y = yPos

                // correct minor rounding errors on the right edge
                val rightGap = abs(allowedWidth - xPos - widthPx)
                key.width = if (rightGap <= allowedWidth / 100) allowedWidth - xPos else widthPx

                key.height = currentRowHeight
                key.row = row
                key.column = column

                column++
                xPos += key.width

                mKeys.add(key)

                if (xPos > minWidth) {
                    minWidth = xPos
                }
            }

            // Expand keypress area to edge by distributing spacer widths to neighbors
            if (expandKeypressArea && spacers.isNotEmpty()) {
                for ((spacerX, spacerWidth, spacerRow) in spacers) {
                    val (leftKeys, rightKeys) = mKeys.filter { it.row == spacerRow }.partition { it.x + it.width <= spacerX }
                    val leftKey = leftKeys.maxByOrNull { it.x }
                    val rightKey = rightKeys.minByOrNull { it.x }
                    when {
                        leftKey != null && rightKey != null -> {
                            leftKey.extraWidthRight += spacerWidth / 2
                            rightKey.extraWidthLeft += spacerWidth - spacerWidth / 2
                        }

                        leftKey != null -> leftKey.extraWidthRight += spacerWidth

                        rightKey != null -> rightKey.extraWidthLeft += spacerWidth
                    }
                }
            }

            // Rows whose outermost keys stop short of the screen edge leave dead
            // margins where fast edge taps land and vanish. Extend the outermost
            // key of every row to the edges; KeyView padding absorbs the extra
            // view width, so keycap visuals stay unchanged.
            if (expandKeypressArea) {
                mKeys.groupBy { it.row }.forEach { (_, rowKeys) ->
                    rowKeys.minByOrNull { it.x }?.let { leftKey ->
                        leftKey.extraWidthLeft += leftKey.x
                    }
                    rowKeys.maxByOrNull { it.x + it.width }?.let { rightKey ->
                        rightKey.extraWidthRight += allowedWidth - rightKey.x - rightKey.width
                    }
                }
            }

            mKeys.lastOrNull()?.edgeFlags = mKeys.lastOrNull()?.edgeFlags?.or(EDGE_RIGHT) ?: 0

            height = yPos + currentRowHeight

            val referenceLetters = mKeys.count { it.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z } == 26
            // 数字页判据只此一处：横排十列页与九宫格样式页共用同一函数，标点条与主题侧也走它。
            val numericColumns = NumericPageMarks.pageColumns(
                labels = mKeys.map { it.getLabel() },
                columns = mKeys.count { it.row == 0 },
                hasBackspace = mKeys.take(12).any { it.getCode(KeyBehavior.CLICK) == KeyEvent.KEYCODE_DEL },
            )
            if (theme.isIosStyle && !context.isLandscapeMode() && (referenceLetters || numericColumns != null)) {
                usesReferenceLetterGeometry = referenceLetters
                usesReferenceRowGeometry = true
                // Only the numeric page leads with the strip; a letter page starts at row 0.
                showsPunctuationStrip = numericColumns != null
                if (numericColumns == NumericPageMarks.T9_COLUMNS) {
                    applyT9NumericGeometry()
                } else {
                val density = context.resources.displayMetrics.density
                val body = com.liyu.ime.smart.SmartInputPrefs(context).referenceKeyboardHeight.toFloat()
                val rowHeight = ReferenceQwertyGeometry.rowHeight(body)
                // Every reference row uses the same 53 dp pitch. The action row keeps the
                // nominal ACTION_HEIGHT instead of the height-scaled row, so the block adds
                // up to the theme's keyboard_height (three letter rows + action + footer).
                val actionRowHeight = context.dp(ReferenceQwertyGeometry.ACTION_HEIGHT.toInt())
                mKeys.filter { it.row == 3 }.forEach { it.height = actionRowHeight }
                referenceControlHeight = mKeys.first { it.row == 3 }.height
                for (r in 0..2) {
                    val rowKeys = mKeys.filter { it.row == r }
                    val outerPadding = context.dp(theme.style.keyboardPadding) / density
                    val caps = ReferenceQwertyGeometry.row(allowedWidth / density + 2 * outerPadding, r)
                    rowKeys.forEachIndexed { index, key ->
                        if (referenceLetters && key.getCode(KeyBehavior.CLICK) in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
                            val cap = caps[index]
                            val left = ((cap.left - outerPadding - ReferenceQwertyGeometry.GAP_X / 2) * density).toInt()
                            val right = ((cap.left - outerPadding + cap.width + ReferenceQwertyGeometry.GAP_X / 2) * density).toInt()
                            key.x = left
                            key.width = right - left
                        }
                        key.y = (r * rowHeight * density).toInt()
                        key.height = ((r + 1) * rowHeight * density).toInt() - key.y
                        key.extraWidthLeft = 0
                        key.extraWidthRight = 0
                    }
                    // Fill every visual gap with an unambiguous neighboring hit area.
                    rowKeys.forEachIndexed { i, key ->
                        key.extraWidthLeft = if (i == 0) key.x else
                            (key.x - rowKeys[i - 1].x - rowKeys[i - 1].width + 1) / 2
                        key.extraWidthRight = if (i == rowKeys.lastIndex) allowedWidth - key.x - key.width else
                            (rowKeys[i + 1].x - key.x - key.width) / 2
                    }
                }
                // Reflow installed theme copies too: 123 and emoji match Shift,
                // Return gets one fifth of the row; Space fills the remaining span.
                val actionKeys = mKeys.filter { it.row == 3 }
                if (actionKeys.size == 4) {
                    val leftWidth = mShiftKey?.width ?: (15f * oneWeightWidthPx).toInt()
                    val rightWidth = (20f * oneWeightWidthPx).toInt()
                    val widths = listOf(leftWidth, leftWidth, allowedWidth - 2 * leftWidth - rightWidth, rightWidth)
                    var actionX = 0
                    actionKeys.forEachIndexed { index, key ->
                        key.x = actionX
                        key.width = widths[index]
                        key.extraWidthLeft = 0
                        key.extraWidthRight = 0
                        actionX += key.width
                    }
                }
                var nextY = (3 * rowHeight * density).toInt()
                mKeys.filter { it.row >= 3 }.groupBy { it.row }.toSortedMap().values.forEach { rowKeys ->
                    rowKeys.forEach { it.y = nextY }
                    nextY += rowKeys.first().height
                }
                height = nextY
                keyboardHeight = height
                minWidth = allowedWidth
                }
            }

            mKeys.forEachIndexed { index, key ->
                key.index = index
                if (key.column == 0) key.edgeFlags = key.edgeFlags or EDGE_LEFT
                if (key.row == 0) key.edgeFlags = key.edgeFlags or EDGE_TOP
                if (key.row == row) key.edgeFlags = key.edgeFlags or EDGE_BOTTOM
            }

            if (!showFooterBar) dropFooterRow()
        }
    }

    /**
     * 九宫格样式数字页的几何：四行数字格 + 底排，总高与横排数字页完全一致。
     *
     * 横排数字页是「三行 + 操作行 + 功能栏」，总高 = 参考键盘正文高度 + 功能栏高度；
     * 九宫格页多一行，于是把数字区（总高减底排）四等分，底排保持操作行高度，总高不变。
     * 主题里的该页若被改成别的行数，这里不接管，留给通用布局引擎。
     */
    private fun applyT9NumericGeometry() {
        val digitRows = 4
        if (mKeys.maxOfOrNull { it.row } != digitRows) return
        val density = context.resources.displayMetrics.density
        val bodyPx = (com.liyu.ime.smart.SmartInputPrefs(context).referenceKeyboardHeight * density).toInt()
        // 与横排数字页同一口径：正文高度 + 最后一行（地球/语音）在通用缩放下得到的高度。
        // 横排页的行原始高是四行 53 dp 加 36 dp 功能行，功能行按同一个 scale 缩放；
        // scale 已经是「像素 / 原始行高单位」，所以这里不能再乘 density。
        val scale = keyboardHeight.toFloat() / REFERENCE_NUMBER_PAGE_RAW_HEIGHT
        val footerPx = (ReferenceQwertyGeometry.FOOTER_HEIGHT * scale).toInt()
        val total = bodyPx + footerPx
        val actionPx = context.dp(ReferenceQwertyGeometry.ACTION_HEIGHT.toInt())
        val gridBottom = total - actionPx
        val rowPx = gridBottom / digitRows
        for (index in 0 until digitRows) {
            val top = index * rowPx
            val bottom = if (index == digitRows - 1) gridBottom else (index + 1) * rowPx
            mKeys.filter { it.row == index }.forEach { key ->
                key.y = top
                key.height = bottom - top
            }
        }
        mKeys.filter { it.row == digitRows }.forEach { key ->
            key.y = gridBottom
            key.height = actionPx
        }
        // 视觉间隙不吞触摸：左右各补一半，首尾键延伸到屏幕边缘。
        mKeys.groupBy { it.row }.forEach { (_, rowKeys) ->
            rowKeys.forEachIndexed { index, key ->
                key.extraWidthLeft = if (index == 0) key.x else
                    (key.x - rowKeys[index - 1].x - rowKeys[index - 1].width + 1) / 2
                key.extraWidthRight = if (index == rowKeys.lastIndex) allowedWidth - key.x - key.width else
                    (rowKeys[index + 1].x - key.x - key.width) / 2
            }
        }
        height = total
        keyboardHeight = total
        minWidth = allowedWidth
    }

    /**
     * Removes the dedicated globe/voice row when the footer bar is switched off.
     *
     * The row is dropped here, before any [KeyboardView] turns [mKeys] into views,
     * so no hidden or zero-height key survives. Both [height] and [keyboardHeight]
     * lose exactly that row, which shortens the keyboard instead of letting the
     * remaining rows scale back up to the old height.
     *
     * Keyboards without such a row (T9, landscape variants, custom themes) are
     * untouched: the predicate below only matches a row made of nothing but the
     * language-switch and voice keys.
     */
    private fun dropFooterRow() {
        val lastRow = mKeys.maxOfOrNull { it.row } ?: return
        val rowKeys = mKeys.filter { it.row == lastRow }
        if (rowKeys.isEmpty()) return
        if (!isDedicatedFooterRow(rowKeys.map { it.getCode(KeyBehavior.CLICK) })) return

        val rowHeight = rowKeys.maxOf { it.height }
        mKeys.removeAll(rowKeys.toSet())
        // Keys register themselves here while being constructed; drop the stale
        // references so appearance updates never index a removed key.
        appearanceStateKeys.removeAll(rowKeys.toSet())

        val newLastRow = mKeys.maxOfOrNull { it.row }
        mKeys.forEachIndexed { index, key ->
            key.index = index
            if (newLastRow != null && key.row == newLastRow) {
                key.edgeFlags = key.edgeFlags or EDGE_BOTTOM
            }
        }
        mKeys.lastOrNull()?.edgeFlags = mKeys.lastOrNull()?.edgeFlags?.or(EDGE_RIGHT) ?: 0

        height = (height - rowHeight).coerceAtLeast(0)
        keyboardHeight = (keyboardHeight - rowHeight).coerceAtLeast(0)
    }

    /**
     * 分割形态的底排改造：**左右两半各得一条空格**，并把 123 / 表情 收窄。
     *
     * 主题的底排是「123 15 · 表情 15 · 空格 50 · 回车 20」。分割时这一行会被按权重
     * 从中间切开：左半只有 123 与表情两枚（权重 30），却被撑满整块面板，于是看起来
     * 比右半的空格还胖；同时空格只在右半，左手够不到。
     *
     * 这里把底排改成「123 12 · 表情 12 · 空格 26 · 空格 26 · 回车 24」：
     * 前两枚 + 第一条空格正好 50，缝因此落在两条空格之间——左手得到一条 26 权重的
     * 空格，右手也有一条，两半都被自己的键填满，不再有哪一枚被横向放大。
     *
     * 只在主题确实写了这四枚键时生效（其它主题/页面原样返回），也不改动其它行。
     */
    private fun splitBottomRow(source: List<TextKeyboard.TextKey>): List<TextKeyboard.TextKey> {
        fun token(key: TextKeyboard.TextKey): String? =
            (key.click as? KeyActionToken.Plain)?.token

        val numbersIndex = source.indexOfLast { token(it) == "ReferenceNumbers" }
        val emojiIndex = source.indexOfLast { token(it) == "ReferenceEmoji" }
        val spaceIndex = source.indexOfLast { token(it) == "space" }
        val returnIndex = source.indexOfLast { token(it) == "Return" }
        // 四枚缺一不动：宁可保持原样，也不要改坏别的主题的底排。
        if (minOf(numbersIndex, emojiIndex, spaceIndex, returnIndex) < 0) return source
        if (!(numbersIndex < emojiIndex && emojiIndex < spaceIndex && spaceIndex < returnIndex)) {
            return source
        }

        val result = ArrayList<TextKeyboard.TextKey>(source.size + 1)
        source.forEachIndexed { index, key ->
            when (index) {
                numbersIndex, emojiIndex -> result.add(key.copy(width = SPLIT_NUMERIC_WEIGHT))
                spaceIndex -> {
                    // 第一条空格收窄、第二条同宽克隆：两条合起来仍是主题原来的 50+ 权重，
                    // 整行总权重保持 100，右半因此不会被挤压。
                    result.add(key.copy(width = SPLIT_SPACE_WEIGHT))
                    result.add(key.copy(width = SPLIT_SPACE_WEIGHT))
                }

                returnIndex -> result.add(key.copy(width = SPLIT_RETURN_WEIGHT))
                else -> result.add(key)
            }
        }
        return result
    }

    fun setModifierKey(
        c: Int,
        key: Key?,
    ) {
        when (c) {
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> {
                mShiftKey = key
            }

            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> {
                mCtrlKey = key
            }

            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> {
                mMetaKey = key
            }

            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> {
                mAltKey = key
            }

            KeyEvent.KEYCODE_SYM -> {
                mSymKey = key
            }
        }
    }

    val keys: List<Key>
        get() = mKeys

    private fun setModifier(
        mask: Int,
        value: Boolean,
    ): Boolean {
        if (modifier.hasFlag(mask) == value) return false
        modifier = if (value) modifier or mask else modifier and mask.inv()
        return true
    }

    val isShifted: Boolean
        get() = modifier.hasFlag(KeyEvent.META_SHIFT_ON) || mShiftKey?.isOn == true

    val isOnlyShiftOn: Boolean
        get() =
            isShifted &&
                !modifier.hasFlag(KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON or KeyEvent.META_SYM_ON or KeyEvent.META_META_ON)

    /**
     * 设置Shift键状态（用于自动大写）
     *
     * @param on 是否锁定Shift键
     * @param shifted 是否按下Shift键
     * @return Shift键状态是否改变
     */
    fun setShifted(
        on: Boolean,
        shifted: Boolean,
    ): Boolean {
        mShiftKey?.setOn(on)
        return setModifier(KeyEvent.META_SHIFT_ON, shifted)
    }

    /**
     * 设置修饰键的状态
     *
     * @param on 是否锁定修饰键
     * @param keycode 修饰键的 KeyEvent 掩码
     * @return 修饰键状态是否改变
     */
    fun clickModifierKey(
        on: Boolean,
        keycode: Int,
    ): Boolean {
        val keyDown = !modifier.hasFlag(keycode)
        val modifierKey =
            when (keycode) {
                KeyEvent.META_SHIFT_ON -> mShiftKey
                KeyEvent.META_ALT_ON -> mAltKey
                KeyEvent.META_CTRL_ON -> mCtrlKey
                KeyEvent.META_META_ON -> mMetaKey
                KeyEvent.KEYCODE_SYM -> mSymKey
                else -> null
            }
        val keepOn = modifierKey?.setOn(on) ?: on
        return if (on) setModifier(keycode, keepOn) else setModifier(keycode, keyDown)
    }

    fun resetShift() {
        mShiftKey?.setOn(false)
        setModifier(KeyEvent.META_SHIFT_ON, false)
    }

    fun refreshModifier(): Boolean {
        // 这里改为了一次性重置全部修饰键状态并返回TRUE刷新UI，可能有bug
        var result = false
        if (mShiftKey != null && !mShiftKey!!.isOn) result = result || setModifier(KeyEvent.META_SHIFT_ON, false)
        if (mAltKey != null && !mAltKey!!.isOn) result = result || setModifier(KeyEvent.META_ALT_ON, false)
        if (mCtrlKey != null && !mCtrlKey!!.isOn) result = result || setModifier(KeyEvent.META_CTRL_ON, false)
        if (mMetaKey != null && !mMetaKey!!.isOn) result = result || setModifier(KeyEvent.META_META_ON, false)
        if (mSymKey != null && !mSymKey!!.isOn) result = result || setModifier(KeyEvent.KEYCODE_SYM, false)
        return result
    }

    private fun computeNearestNeighbors() {
        // Round-up so we don't have any pixels outside the grid
        mCellWidth = (minWidth + GRID_WIDTH - 1) / GRID_WIDTH
        mCellHeight = (height + GRID_HEIGHT - 1) / GRID_HEIGHT
        gridNeighbors = arrayOfNulls(GRID_SIZE)
        val indices = IntArray(mKeys.size)
        val gridWidth = GRID_WIDTH * mCellWidth
        val gridHeight = GRID_HEIGHT * mCellHeight
        var x = 0
        while (x < gridWidth) {
            var y = 0
            while (y < gridHeight) {
                var count = 0
                for (i in mKeys.indices) {
                    val key = mKeys[i]
                    if (key.squaredDistanceFrom(x, y) < proximityThreshold ||
                        key.squaredDistanceFrom(x + mCellWidth - 1, y) < proximityThreshold ||
                        (
                            key.squaredDistanceFrom(x + mCellWidth - 1, y + mCellHeight - 1)
                                < proximityThreshold
                            ) ||
                        key.squaredDistanceFrom(x, y + mCellHeight - 1) < proximityThreshold ||
                        key.isInside(x, y) ||
                        key.isInside(x + mCellWidth - 1, y) ||
                        key.isInside(x + mCellWidth - 1, y + mCellHeight - 1) ||
                        key.isInside(x, y + mCellHeight - 1)
                    ) {
                        indices[count++] = i
                    }
                }
                val cell = IntArray(count)
                System.arraycopy(indices, 0, cell, 0, count)
                gridNeighbors?.set(y / mCellHeight * GRID_WIDTH + x / mCellWidth, cell)
                y += mCellHeight
            }
            x += mCellWidth
        }
    }

    /**
     * Returns the indices of the keys that are closest to the given point.
     *
     * @param x the x-coordinate of the point
     * @param y the y-coordinate of the point
     * @return the array of integer indices for the nearest keys to the given point. If the given
     * point is out of range, then an array of size zero is returned.
     */
    fun getNearestKeys(
        x: Int,
        y: Int,
    ): IntArray? {
        if (gridNeighbors == null) computeNearestNeighbors()
        if (x in 0 until minWidth && y in 0 until height) {
            val index = y / mCellHeight * GRID_WIDTH + x / mCellWidth
            if (index < GRID_SIZE) {
                return gridNeighbors!![index]
            }
        }
        return IntArray(0)
    }

    val isLabelUppercase: Boolean
        get() = labelTransform == TextKeyboard.LabelTransform.UPPERCASE

    companion object {
        const val EDGE_LEFT = 0x01
        const val EDGE_RIGHT = 0x02
        const val EDGE_TOP = 0x04
        const val EDGE_BOTTOM = 0x08
        private const val GRID_WIDTH = 10
        private const val GRID_HEIGHT = 5
        private const val GRID_SIZE = GRID_WIDTH * GRID_HEIGHT
        private const val MAX_TOTAL_WEIGHT = 100

        /** 分割底排的权重：123 / 表情各 12，两条空格各 26，回车 24，合计 100。 */
        private const val SPLIT_NUMERIC_WEIGHT = 12f
        private const val SPLIT_SPACE_WEIGHT = 26f
        private const val SPLIT_RETURN_WEIGHT = 24f

        /** 横排数字页的原始行高之和：四行 53 dp + 36 dp 功能行；功能行按同一比例缩放。 */
        private const val REFERENCE_NUMBER_PAGE_RAW_HEIGHT = 4 * 53f + 36f

        /** Number of key widths from current touch point to search for nearest keys.  */
        const val SEARCH_DISTANCE = 1.4f
    }
}

/**
 * Whether a row of click codes is the dedicated globe/voice footer row.
 *
 * Only a row built from the language-switch and voice keys (and the non-clickable
 * spacers between them, which never reach [Keyboard.keys]) qualifies. A mixed row
 * that merely contains one of them is a normal row and must never be dropped.
 */
internal fun isDedicatedFooterRow(clickCodes: List<Int>): Boolean {
    if (clickCodes.isEmpty()) return false
    val languageSwitches = clickCodes.count { it == KeyEvent.KEYCODE_LANGUAGE_SWITCH }
    val voiceKeys = clickCodes.count { it == KeyEvent.KEYCODE_VOICE_ASSIST }
    return languageSwitches > 0 && voiceKeys > 0 && clickCodes.size == languageSwitches + voiceKeys
}

