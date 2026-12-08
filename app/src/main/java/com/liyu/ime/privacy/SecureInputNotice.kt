/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.privacy

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.graphics.ColorUtils
import com.liyu.data.theme.ThemeScope
import com.liyu.ime.R
import com.liyu.ime.smart.OfflinePrivacyPolicy
import splitties.dimensions.dp

/**
 * 「安全输入」提示条。
 *
 * 只在 [OfflinePrivacyPolicy.sensitiveEditor] 为真时出现，钉在键盘顶部、与输入栏同一格位。
 * 它是一层覆盖（不是占位），所以：
 *
 * - 不改变键盘高度；
 * - 摆着候选行时，这一格的触摸被挡下——看不见的地方不该还能点到候选上屏；
 *   工具栏那一格不挡，隐藏键盘与应用图标照常可用；
 * - 格位以外的键盘区域完全不受影响，按键照常工作；
 * - 换输入框时由宿主调 [refresh] 重新判定，退出敏感框立即 [hide]。
 *
 * 宿主约定见 [com.liyu.ime.core.InputView]：构造后 [attach] 到键盘根布局，
 * 每次 `startInput` 调 [refresh]，键盘收起调 [hide]，主题换色调 [refreshColors]。
 */
class SecureInputNotice(
    private val context: Context,
    private val scope: ThemeScope,
    /** 输入栏相对键盘根布局的高度（px）；0 表示用户关掉了输入栏，改画成一个小胶囊。 */
    private val barHeightPx: () -> Int,
    /** 输入栏相对键盘根布局的上边距（px）；iOS 风格下预编辑格在输入栏上面。 */
    private val barTopPx: () -> Int,
    /** 被盖住的那一格此刻是否摆着可点的候选行。 */
    private val barHasCandidates: () -> Boolean,
) {
    private var overlay: FrameLayout? = null
    private var pill: LinearLayout? = null
    private var blocker: View? = null
    private var lock: ImageView? = null
    private var label: TextView? = null
    private var compact = false

    private val ink: Int get() = scope.colors.keyTextColor
    private val board: Int get() = scope.colors.keyboardBackColor

    /** 把提示条铺到 [host]（键盘根布局）上；重复调用先撤掉旧的。 */
    fun attach(host: ViewGroup) {
        detach()
        val overlay = FrameLayout(context).apply {
            isClickable = false
            isFocusable = false
            // 容器本身不进无障碍树，只留里面那行文字的完整描述。
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setWillNotDraw(true)
            visibility = View.GONE
        }
        val pill = buildPill()
        overlay.addView(pill, pillLayoutParams())
        // 提示条盖住的那一格不能再点到下面的候选：看不到的地方能被点中，等于在密码框里
        // 悄悄上屏一条候选。工具栏那一格不挡，隐藏键盘/应用图标照常可用。
        val blocker = TouchBlocker(context, barHasCandidates)
        overlay.addView(blocker, pillLayoutParams())
        host.addView(overlay, overlayLayoutParams(host))
        this.overlay = overlay
        this.pill = pill
        this.blocker = blocker
        applyColors()
        applyGeometry()
    }

    /** 视图销毁时撤掉覆盖层。 */
    fun detach() {
        overlay?.let { overlay -> (overlay.parent as? ViewGroup)?.removeView(overlay) }
        overlay = null
        pill = null
        blocker = null
        lock = null
        label = null
    }

    /** 按当前编辑器重新判定：敏感就显示，否则立即收起。 */
    fun refresh() {
        if (!OfflinePrivacyPolicy.sensitiveEditor) {
            hide()
            return
        }
        val overlay = overlay ?: return
        applyGeometry()
        overlay.visibility = View.VISIBLE
        // 视图树还没量过时拿到的高度是 0；量完再校一次，提示条不会停在错的格位上。
        overlay.post { applyGeometry() }
    }

    /** 键盘收起：提示条跟着收起，但不改变敏感判定本身。 */
    fun hide() {
        overlay?.visibility = View.GONE
    }

    /** 主题 / 配色切换后刷新颜色，深浅主题都取主题自己的墨色与底色。 */
    fun refreshColors() {
        if (overlay == null) return
        applyColors()
    }

    private fun buildPill(): LinearLayout {
        val lock = ImageView(context).apply {
            setImageResource(R.drawable.ic_baseline_lock_24)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val label = TextView(context).apply {
            text = LABEL
            textSize = 12f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            contentDescription = DESCRIPTION
            // 提示条是状态变化，读屏应当自己播报一次。
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setPadding(context.dp(TEXT_PADDING_DP), 0, context.dp(TEXT_PADDING_DP), 0)
            addView(
                lock,
                LinearLayout.LayoutParams(context.dp(LOCK_SIZE_DP), context.dp(LOCK_SIZE_DP)).apply {
                    marginEnd = context.dp(LOCK_GAP_DP)
                },
            )
            addView(
                label,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        this.lock = lock
        this.label = label
        return pill
    }

    private fun applyColors() {
        val inkColor = ink
        val background = ColorUtils.blendARGB(board, inkColor, TINT_ALPHA)
        pill?.background = GradientDrawable().apply {
            setColor(background)
            cornerRadius = context.dp(if (compact) COMPACT_ROUND_DP else BAR_ROUND_DP).toFloat()
        }
        label?.setTextColor(inkColor)
        lock?.imageTintList = ColorStateList.valueOf(inkColor)
    }

    private fun applyGeometry() {
        val bar = barHeightPx().coerceAtLeast(0)
        // 用户关掉输入栏时没有那一格可覆盖，退化成顶部居中的小胶囊，仍然不占高度。
        val compactMode = bar <= 0
        if (compactMode != compact) {
            compact = compactMode
            applyColors()
        }
        val width = if (compactMode) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        val height = if (compactMode) context.dp(COMPACT_HEIGHT_DP) else bar
        val gravity = if (compactMode) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.TOP
        val topMargin = if (compactMode) context.dp(COMPACT_TOP_MARGIN_DP) else barTopPx().coerceAtLeast(0)
        for (view in listOfNotNull(pill, blocker)) {
            val params = view.layoutParams as? FrameLayout.LayoutParams ?: continue
            if (params.width == width && params.height == height &&
                params.gravity == gravity && params.topMargin == topMargin
            ) {
                continue
            }
            params.width = width
            params.height = height
            params.gravity = gravity
            params.topMargin = topMargin
            view.layoutParams = params
        }
        // 小胶囊是压在首行键帽上的：那一格仍要能打字，所以只在占满输入栏格位时挡触摸。
        blocker?.visibility = if (compactMode) View.GONE else View.VISIBLE
    }

    private fun pillLayoutParams(): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.TOP)

    /**
     * 只在「那一格真的摆着候选」时吞掉触摸。
     *
     * 一次手势只在 ACTION_DOWN 时判一次：返回 false 会让上层把后续事件交给键盘按键，
     * 所以 MOVE/UP 必须沿用 DOWN 的结论，不能中途改主意。
     */
    private class TouchBlocker(
        context: Context,
        private val hasCandidates: () -> Boolean,
    ) : View(context) {
        private var consume = false

        init {
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) consume = hasCandidates()
            return consume
        }
    }

    private fun overlayLayoutParams(host: ViewGroup): ViewGroup.LayoutParams =
        when (host) {
            is ConstraintLayout ->
                ConstraintLayout.LayoutParams(
                    ConstraintLayout.LayoutParams.MATCH_CONSTRAINT,
                    ConstraintLayout.LayoutParams.MATCH_CONSTRAINT,
                ).apply {
                    topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                    bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                    startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                    endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                }

            is FrameLayout ->
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )

            is LinearLayout ->
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )

            else -> ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

    private companion object {
        /** 与候选栏的 notice 文案同一档字号的短句，不是技术术语。 */
        const val LABEL = "安全输入 · 不学习 · 不记录"

        /** 读屏用的完整句子。 */
        const val DESCRIPTION = "当前为安全输入状态，不学习、不记录"

        const val LOCK_SIZE_DP = 13
        const val LOCK_GAP_DP = 6
        const val TEXT_PADDING_DP = 14

        /** 墨色叠在键盘底色上的比例，深浅主题都靠主题自己的墨色保证对比。 */
        const val TINT_ALPHA = 0.10f

        const val BAR_ROUND_DP = 0
        const val COMPACT_ROUND_DP = 12
        const val COMPACT_HEIGHT_DP = 24
        const val COMPACT_TOP_MARGIN_DP = 4
    }
}
