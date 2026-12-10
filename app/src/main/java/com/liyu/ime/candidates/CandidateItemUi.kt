/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.candidates

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import com.osfans.trime.core.CandidateProto
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeScope
import com.liyu.data.theme.model.GeneralStyle
import com.liyu.core.CandidateSelection
import com.liyu.ime.keyboard.GestureFrame
import com.liyu.ime.keyboard.LandscapeShapeState
import com.liyu.ime.core.AutoScaleTextView
import com.liyu.ime.smart.SmartInputPrefs
import com.liyu.ime.smart.CorrectionPresentation
import com.liyu.ime.smart.CorrectionStyle
import com.liyu.ime.smart.CorrectionStyleSpans
import com.liyu.util.roundedRippleDrawable
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.baselineToBaselineOf
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.bottomToTopOf
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerInParent
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.endToStartOf
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.startToEndOf
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.constraintlayout.topToBottomOf
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.gravityCenter
import splitties.views.horizontalPadding
import kotlin.math.roundToInt

class CandidateItemUi(
    override val ctx: Context,
    private val scope: ThemeScope,
    private val compact: Boolean = false,
) : Ui {
    private val theme: Theme
        get() = scope.theme

    private val textSize = theme.style.candidateTextSize

    /**
     * 候选条一格的高度（dp）。
     *
     * 横屏顶栏压到 48 dp 后，候选格比主题值矮 4 dp，空出来的由格的居中留白给出：
     * 这样「候选带 ↔ 键帽」才有 ≥4 dp 的间隙（旧版贴到 1 px）。
     */
    private val candidateItemHeightDp: Int
        get() {
            val base = theme.style.candidateViewHeight
            if (compact && theme.isIosStyle) return (base - 6).coerceAtLeast(26)
            val landscape =
                ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            return if (landscape) (base - 4).coerceAtLeast(20) else base
        }
    private val commentSize = theme.style.commentTextSize

    /**
     * 正文格实际高度（px）：横屏整行候选行的白胶囊会把它改成 29.5 dp。
     *
     * 与 [commentVisible] 一起决定 [itemHeightPx]。
     */
    private var textRowHeightPx: Int = 0

    /** 当前这一枚是否真的画出了注释；注释被隐藏/为空时为 false。 */
    var commentVisible: Boolean = false
        private set

    /**
     * 这一枚候选真正需要的高度（px）：正文格 + **只在实际画出注释时**多出的注释带。
     *
     * 展开候选窗用它给 Flexbox 条目定高（[com.liyu.ime.candidates.unrolled.window.FlexboxUnrolledCandidateWindow]）：
     * 没有注释的候选不再留出注释那一行，行与行之间就不会出现一条与内容无关的空白。
     */
    val itemHeightPx: Int
        get() = CandidateRowHeight.itemHeightPx(
            textRowPx = textRowHeightPx.takeIf { it > 0 } ?: ctx.dp(candidateItemHeightDp),
            commentPx = ctx.dp(theme.style.commentHeight),
            commentDrawn = commentVisible,
        )

    // Read at use time so a scheme switch re-binds rows with the new colors.
    private val textColor: Int get() = scope.colors.candidateTextColor
    private val commentColor: Int get() = scope.colors.commentTextColor
    private val hlCommentColor: Int get() = scope.colors.hilitedCommentTextColor
    private val hlTextColor: Int get() = scope.colors.hilitedCandidateTextColor
    private val hlBackColor: Int get() = scope.colors.hilitedCandidateBackColor

    private val commentPosition = theme.style.commentPosition
    private val commentVerticalBias = theme.style.commentVerticalBias
    private val candidateTextVerticalBias = theme.style.candidateTextVerticalBias
    private val displayPrefs = SmartInputPrefs(ctx)

    /** dp 浮点值 → px（.5 档的米制量不能先截成整数 dp，否则 29.5 dp 会变成 29 dp）。 */
    private fun px(dpValue: Float): Int =
        (dpValue * ctx.resources.displayMetrics.density).roundToInt()

    private val text =
        view(::AutoScaleTextView) {
            id = View.generateViewId()
            this.textSize = this@CandidateItemUi.textSize
            typeface = theme.fonts.candidate
            isSingleLine = true
            gravity = gravityCenter
            scaleMode = AutoScaleTextView.Mode.Proportional
        }

    private val comment =
        view(::AutoScaleTextView) {
            id = View.generateViewId()
            this.textSize = commentSize
            typeface = theme.fonts.comment
            isSingleLine = true
            gravity = gravityCenter
            scaleMode = AutoScaleTextView.Mode.Proportional
        }

    private val content = constraintLayout {
        horizontalPadding = dp(theme.style.candidatePadding)
        when (commentPosition) {
            GeneralStyle.CommentPosition.RIGHT -> {
                add(
                    text,
                    lParams(wrapContent, wrapContent) {
                        centerVertically()
                        startOfParent()
                        endToStartOf(comment)
                        horizontalChainStyle = ConstraintLayout.LayoutParams.CHAIN_PACKED
                    },
                )
                add(
                    comment,
                    lParams(wrapContent, wrapContent) {
                        startToEndOf(text, ctx.dp(1))
                        endOfParent()
                        baselineToBaselineOf(text)
                        horizontalChainStyle = ConstraintLayout.LayoutParams.CHAIN_PACKED
                    },
                )
            }

            GeneralStyle.CommentPosition.TOP -> {
                add(
                    text,
                    lParams(wrapContent, matchConstraints) {
                        centerHorizontally()
                        bottomOfParent()
                        topToBottomOf(comment)
                    },
                )
                add(
                    comment,
                    lParams(wrapContent, matchConstraints) {
                        matchConstraintPercentHeight = 0.4f
                        topOfParent()
                        centerHorizontally()
                        bottomToTopOf(text)
                    },
                )
            }

            GeneralStyle.CommentPosition.OVERLAY -> {
                add(
                    text,
                    lParams(wrapContent, wrapContent) {
                        centerInParent()
                        verticalBias = candidateTextVerticalBias
                    },
                )
                add(
                    comment,
                    lParams(wrapContent, wrapContent) {
                        centerInParent()
                        verticalBias = commentVerticalBias
                    },
                )
            }
        }
    }

    /**
     * candidate long press feedback is handled by `showCandidateActionMenu`
     */
    private val touchRoot = view(::CandidateTouchFrame) {
        add(
            content,
            lParams(wrapContent, dp(candidateItemHeightDp)) {
                gravity = gravityCenter
            },
        )
    }

    override val root: GestureFrame get() = touchRoot

    internal fun bindSelection(value: CandidateSelection?) = touchRoot.bindSelection(value)
    internal fun bindDirectCommit(value: LocalCommit?) = touchRoot.bindDirectCommit(value)
    internal fun selectionForAction(): CandidateSelection? = touchRoot.selectionForAction()
    internal fun directCommitForAction(): LocalCommit? = touchRoot.directCommitForAction()
    internal fun cancelSelection() = touchRoot.cancelSelection()

    /**
     * [allowAccent] is decided once per response by the surrounding adapter:
     * the emphasis color is only used when the whole correction/sentence group
     * is contiguous in engine order. An interleaved group falls back to the
     * ordinary colors, so rows never alternate blue/black.
     *
     * [firstInRow] 是「候选行整行接管顶栏」时的那一枚（横屏首候选）：它带白胶囊底和强调绿
     * 正文，位置与工具行完全互斥（见 [LandscapeShapeState.landscapeCandidateRow]）。
     */
    @SuppressLint("UseKtx")
    fun update(
        item: CandidateProto,
        highlighted: Boolean,
        allowAccent: Boolean = true,
        firstInRow: Boolean = false,
        correctionTag: String? = null,
    ) {
        // 横屏「整行候选行」：行高、内边距、首枚白胶囊与绿字都按微信同机实测值走，
        // 其余形态仍是主题原样。
        val pillRow = LandscapeShapeState.landscapeCandidateRow
        val rowHeightPx =
            if (pillRow) px(PILL_ROW_HEIGHT_DP) else ctx.dp(candidateItemHeightDp)
        // 0 = follow the theme; other values snap to the unified 小/标准/大 tiers.
        // 横屏悬浮面板只有屏宽的四成出头，沿用主题字号一行只放得下两三枚词：按面板宽度
        // 收敛字号（系数由 InputView 写进 LandscapeShapeState），非悬浮形态系数恒为 1。
        val shapeScale = LandscapeShapeState.candidateTextScale.coerceIn(0.4f, 1f)
        val themedSize =
            SmartInputPrefs.snapCandidateSize(displayPrefs.candidateSize).takeIf { it > 0 }?.toFloat()
                ?: textSize
        // 横屏按绝对 sp 给字号（全宽 18 sp / 悬浮 15 sp）；竖屏仍是主题值 × 系数。
        val absoluteSp = LandscapeShapeState.candidateTextSizeSp
        if (absoluteSp > 0f) {
            text.textSize = absoluteSp
            comment.textSize = (commentSize * shapeScale).coerceAtMost(absoluteSp)
        } else {
            text.textSize = themedSize * shapeScale
            comment.textSize = commentSize * shapeScale
        }
        // 窄面板连留白一起收紧：固定 8 dp × 2 的内边距在 42% 面板里比一个汉字还宽，
        // 按同一系数缩，多出来的宽度才用来多放几枚完整候选。
        // 横屏偶到「整行候选行」时改为微信实测的 11.4 dp（胶囊左右内边距）。
        content.horizontalPadding =
            if (pillRow) {
                ctx.dp(PILL_PADDING_DP.toInt())
            } else {
                ctx.dp((theme.style.candidatePadding * shapeScale).roundToInt().coerceAtLeast(2))
            }
        if (pillRow) {
            content.updateLayoutParams { height = rowHeightPx }
        }
        textRowHeightPx = rowHeightPx
        // 每枚候选的最小宽度也按系数缩：adapter 给的固定 40 dp 下限会吃掉半个词的位置。
        touchRoot.minimumWidth = ctx.dp((MIN_ITEM_WIDTH_DP * shapeScale).roundToInt().coerceAtLeast(16))
        text.typeface = Typeface.create(theme.fonts.candidate, if (displayPrefs.candidateBold) Typeface.BOLD else Typeface.NORMAL)
        val correction = CorrectionPresentation.parse(item.comment)
        val accent = allowAccent && CandidatePresentation.classify(item).isEmphasisGroup
        val firstOfRow = pillRow && firstInRow
        val tColor = if (firstOfRow) {
            PILL_TEXT_COLOR
        } else if (accent) {
            EMPHASIS_TEXT_COLOR
        } else if (highlighted) {
            hlTextColor
        } else {
            textColor
        }
        val cColor = if (highlighted) hlCommentColor else commentColor
        val cornerRadius: Float =
            if (pillRow) rowHeightPx / 2f else ctx.dp(theme.style.candidateCornerRadius)
        val contentColor = if (firstOfRow) {
            PILL_BACKGROUND_COLOR
        } else if (accent && highlighted) {
            EMPHASIS_BACK_COLOR
        } else if (highlighted) {
            hlBackColor
        } else {
            Color.TRANSPARENT
        }

        content.background = roundedRippleDrawable(hlBackColor, cornerRadius, contentColor)
        text.text = item.text
        text.setTextColor(tColor)

        val showBadge = com.liyu.ime.smart.TypingBlackBox.showCandidateSourceBadge
        val badgeText = if (showBadge) "[${com.liyu.ime.smart.CandidateSourceClassifier.badgeOf(item)}]" else ""
        val baseCommentText = if (theme.isIosStyle) "" else if (correction == null) item.comment else if (correction.sentence) "整句"
            else "${correction.original} → ${correction.corrected}"
        val commentText = when {
            badgeText.isEmpty() -> baseCommentText
            baseCommentText.isEmpty() -> badgeText
            else -> "$badgeText $baseCommentText"
        }
        // 层号后缀（L1/L2）：让用户看得出这条是修出来的。层本身不改变正文与几何，
        // 只给注释带多一段文字（见 `docs/specs/candidate-layering.md`）。
        val tag = correctionTag.orEmpty()
        if (!theme.isIosStyle && correction != null && !correction.sentence) {
            val rendered = CorrectionStyleSpans.render(
                CorrectionStyle.plan(correction.original, correction.corrected, CorrectionStyleSpans.selected(ctx)),
            )
            comment.text = when {
                badgeText.isNotEmpty() -> android.text.TextUtils.concat(
                    "$badgeText ",
                    rendered,
                    if (tag.isEmpty()) "" else " $tag",
                )
                tag.isEmpty() -> rendered
                else -> android.text.TextUtils.concat(rendered, " $tag")
            }
        } else {
            // iOS 风格整体不画注释，层标也一并遵守，否则纠错行会成为唯一的注释。
            val visibleTag = if (theme.isIosStyle) "" else tag
            comment.text = when {
                visibleTag.isEmpty() -> commentText
                commentText.isEmpty() -> visibleTag
                else -> "$commentText $visibleTag"
            }
        }
        comment.setTextColor(cColor)
        // 窄面板（悬浮形态缩过字号）只留正文：注释/拼音/纠错说明/来源徽标会把一枚候选
        // 撑到半个面板宽，隐藏后同屏能多放两枚完整候选，也不会出现半枚字被裁掉。
        val hideComment = pillRow || shapeScale < COMPACT_COMMENT_SCALE
        if (hideComment) comment.text = ""
        // 只看最终文本：带层号后缀的纠错行即使注释正文为空（iOS 风格）也要露出来。
        // 行高（`itemHeightPx`）与显示共用同一个判定，没画出来的注释不再占注释带。
        commentVisible = !hideComment && comment.text.isNotEmpty()
        comment.isVisible = commentVisible
    }

    private companion object {
        /** Shared accent for a contiguous correction/sentence group. */
        val EMPHASIS_TEXT_COLOR = Color.rgb(38, 111, 209)
        val EMPHASIS_BACK_COLOR = Color.argb(24, 38, 111, 209)

        /** 每枚候选的最小宽度基准（dp），按候选字号系数同比缩放。 */
        const val MIN_ITEM_WIDTH_DP = 40

        /** 字号系数低于这个值（= 窄面板）时不再显示注释，只留候选正文。 */
        const val COMPACT_COMMENT_SCALE = 0.95f

        /** 横屏「整行候选行」的行高（dp）：微信同机实测 29.5 dp（83 px）。 */
        const val PILL_ROW_HEIGHT_DP = 29.5f

        /** 胶囊左右内边距（dp）：微信同机实测 11.4 dp（32 px）。 */
        const val PILL_PADDING_DP = 11.4f

        /** 首候选胶囊底色（白）。 */
        val PILL_BACKGROUND_COLOR = Color.WHITE

        /** 首候选强调绿：微信同机实测 #51A96D。 */
        val PILL_TEXT_COLOR = Color.rgb(0x51, 0xA9, 0x6D)
    }
}
