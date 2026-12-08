/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** 横屏键盘形态：普通 / 悬浮 / 分割。 */
enum class LandscapeShape(val prefValue: String, val label: String) {
    NORMAL("normal", "普通"),
    FLOATING("floating", "悬浮"),
    SPLIT("split", "分割"),
    ;

    companion object {
        fun fromPref(value: String?): LandscapeShape =
            entries.firstOrNull { it.prefValue == value } ?: NORMAL
    }
}

/**
 * 一枚按键的几何快照。
 *
 * 只用整数和自有类型，[LandscapeShapeGeometry] 因此可以在 JVM 单测里直接跑，
 * 不必拉起 Android 运行时；[KeyboardShapeGeometry] 负责把结果写回 [Key]。
 */
data class KeyBox(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val extraLeft: Int = 0,
    val extraRight: Int = 0,
) {
    val hitLeft: Int get() = x - extraLeft
    val hitRight: Int get() = x + width + extraRight
}

/**
 * 分割键盘的一组几何量，宽度坐标与传入 [LandscapeShapeGeometry.splitGeometry] 的一致。
 *
 * [gap] 是中间缝宽，两块面板各 [panelWidth] 并贴住两侧：`gap + 2 * panelWidth <= width`，
 * 最多差 1px 的取整误差。
 */
data class SplitGeometry(
    val gap: Int,
    val panelWidth: Int,
)

/**
 * 横屏三种形态的纯几何：面板宽度、分割空隙、高度预算与按键矩形换算。
 *
 * 形态只改渲染与命中区域，不碰键位定义、候选栏内容与主题配色，所以这里全部是
 * 「给定屏幕尺寸与现有按键矩形，算出新矩形」，没有任何 Android 依赖。
 */
object LandscapeShapeGeometry {
    /**
     * 悬浮面板的基准宽度占屏宽的比例。
     *
     * 取 35%：2400 px 横屏上是 840 px，再由 [FLOATING_WIDTH_DP]（278 dp = 834 px）封顶，
     * 面板宽度因此是 834 px。10 列键距约 83 px。
     */
    const val FLOATING_WIDTH_PERCENT = 35

    /**
     * 悬浮面板的宽度上限（dp）。
     *
     * 278 dp = 834 px：微信输入法同机实测的悬浮面板宽度，按主题 32 dp 键帽（微信实测 30 dp）
     * 同比放大一档。百分比在小屏上仍然决定宽度，大屏由这一档封顶，
     * 面板不会跟着屏宽继续变胖（键位是按竖屏 10 列设计的）。
     */
    const val FLOATING_WIDTH_DP = 278

    /** 悬浮面板缩放下限：再小按键就按不准了。 */
    const val FLOATING_SCALE_MIN = 0.7f

    /** 悬浮面板缩放上限：再大就不像「悬浮」了。 */
    const val FLOATING_SCALE_MAX = 1.6f

    /** 悬浮形态候选字号在基准宽度上的系数（见 [floatingCandidateScale]）。 */
    const val FLOATING_CANDIDATE_SCALE_BASE = 0.62f

    /** 悬浮形态候选字号的下限系数：再小就影响阅读了。 */
    const val FLOATING_CANDIDATE_SCALE_MIN = 0.5f

    /**
     * 分割中缝在**两块键帽之间**的视觉宽度（dp）。
     *
     * 145 dp = 435 px（密度 3.0）：微信输入法同机实测中缝约 407 px（2.84 密度）≈ 143 dp，
     * 两半各 5 列键帽浮在屏幕两侧，中间是一条很宽的灰通道。旧值按「键盘宽度的 7%」算，
     * 2400 屏上只有 157 px，两半几乎顶在一起。
     *
     * 注意这是**键帽到键帽**的宽度：面板之间那条缝要再扣掉相邻两枚键帽各自缩进的
     * horizontalGap/2（见 [Keyboard.splitGap]），键帽内边距因此只算一次。
     */
    const val SPLIT_GAP_DP = 145

    /** 设置里「空格分割比例」的取值范围上限（%）。 */
    const val SPLIT_PERCENT_MAX = 200

    /** 缝最多占键盘宽度的比例：再大两半就没地方放按键了（50% 是理论上限，留 2% 余量）。 */
    const val SPLIT_GAP_MAX_PERCENT = 48

    /**
     * 横屏键盘整体高度上限，占屏高比例。
     *
     * 这是**默认**上限，不是硬约束：它只在「用户高度」比它更高时起作用（把面板压回 55%），
     * 真正的边界永远是屏幕里剩下的可用空间（见 [bodyBudget]）。历史上这里被当成硬上限且
     * 在可用空间为负时回退成整屏 55%，会出现面板比屏高还高的溢出 bug。
     */
    const val MAX_PANEL_HEIGHT_PERCENT = 55

    /** 单行按键高度的理想值，占屏高比例（需求：8–10%）。 */
    const val ROW_HEIGHT_PERCENT = 9

    /**
     * 悬浮面板的圆角（dp）。
     *
     * 18dp：面板比 V1.0.10 更矮更窄，圆角偏小会显得四角「发尖」；四角用同一个值，
     * 与顶部灰条（[FloatingGripView] 画在面板上沿内侧）的视觉半径协调。
     */
    const val FLOATING_CORNER_DP = 14

    /**
     * 悬浮面板整块高度上限，占屏高比例。
     *
     * 42%：对齐微信输入法的悬浮键盘——横屏 1080 高时面板（候选栏 + 按键区 + 底部留白）
     * 不超过 453 px。V1.0.10 沿用普通形态的 55%（594 px），面板又长又低，压住大半屏幕。
     */
    const val FLOATING_MAX_PANEL_HEIGHT_PERCENT = 42

    /** 悬浮形态放宽后的上限（45%）：42% 装不下 18 dp 键帽时用，见 [floatingBodyBudget]。 */
    const val FLOATING_RELAXED_PANEL_HEIGHT_PERCENT = 45

    /** 手动放大后允许的面板高度上限（屏高百分比）：默认档仍受 42/45% 约束。 */
    const val FLOATING_MAX_SCALED_HEIGHT_PERCENT = 70

    /** 悬浮形态按键区的下限（dp）：与顶栏 69 dp 合计 233 dp = 663 px（真机 2.84 密度）。 */
    const val FLOATING_MIN_KEY_AREA_DP = 164

    /**
     * 悬浮面板的整高（dp）：236 dp = 708 px。
     *
     * 顶栏 69 dp + 4 行键帽 4×32 dp + 3 条行缝 3×7.6 dp + 面板内底部留白 16 dp。
     * 与全宽面板（主题 `keyboard_height_land` 224 dp）同一个「面板高度 → 按键区」算式，
     * 只是顶栏更高、底部留白换成了面板自己的圆角内留白（不占系统导航栏）。
     */
    const val FLOATING_PANEL_HEIGHT_DP = 236

    /**
     * 悬浮面板内部的底部留白（dp）：16 dp = 48 px。
     *
     * 面板底边就是屏幕上的面板边（不像全宽形态那样还要让开导航栏），这一格是圆角 +
     * 底排键帽之间的视觉呼吸，也让 236 dp 的面板扣掉顶栏后正好剩「4×32 + 3×7.6」。
     */
    const val FLOATING_BOTTOM_INSET_DP = 16

    /**
     * 悬浮面板底边与屏幕底边之间至少留的空隙（dp）。
     *
     * 74dp = 2400×1080 真机上的 210 px（微信输入法同机实测值；本机密度 2.84）。这一格含手势条/导航栏，
     * 面板因此「浮」在屏幕下方之外，不再贴着底边；这一条空隙必须是全透明的
     * （见 [com.liyu.ime.core.InputView] 的窗口底色说明）。
     */
    const val FLOATING_BOTTOM_GAP_DP = 74

    /** 悬浮面板顶边与状态栏之间至少留的空隙（dp），纵向拖到最上也压不到状态栏。 */
    const val FLOATING_STATUS_GAP_DP = 8

    /**
     * 悬浮面板宽度：屏宽的 [FLOATING_WIDTH_PERCENT] 与「竖屏键盘宽度」取小。
     *
     * 键位是按竖屏 10 列设计的，横屏把面板拉得比竖屏还宽，多出来的宽度只会摊到每枚
     * 按键上（键更胖），一列也多不出来；所以面板最宽就到竖屏键盘那么宽
     * （屏短边 + 两侧留白），再宽的屏幕留给下层应用。
     *
     * @param screenWidth 当前屏宽（px）
     * @param screenHeight 当前屏高（px）：横屏时就是竖屏的屏宽
     * @param sidePadding 面板两侧留白（px）：与按键区同一份留白，键距因此仍接近竖屏
     */
    fun floatingPanelWidth(
        screenWidth: Int,
        screenHeight: Int,
        sidePadding: Int,
        maxWidthPx: Int = Int.MAX_VALUE,
    ): Int {
        val byPercent = max(1, screenWidth * FLOATING_WIDTH_PERCENT / 100)
        val upright = minOf(screenWidth, screenHeight).coerceAtLeast(1) + 2 * sidePadding.coerceAtLeast(0)
        return minOf(minOf(byPercent, upright), maxWidthPx.coerceAtLeast(1)).coerceAtLeast(1)
    }

    /**
     * 悬浮面板按用户缩放后的宽度（px）。
     *
     * 只在 [floatingPanelWidth] 的基准宽度上乘一个比例，不重新按屏宽算：比例由用户拖
     * 四角得到，夹在 [FLOATING_SCALE_MIN]–[FLOATING_SCALE_MAX]，最后不超出屏宽。
     */
    fun floatingScaledWidth(baseWidth: Int, scale: Float, screenWidth: Int): Int {
        val clamped = scale.coerceIn(FLOATING_SCALE_MIN, FLOATING_SCALE_MAX)
        val width = (baseWidth * clamped).roundToInt()
        return width.coerceIn(1, max(1, screenWidth))
    }

    /** 悬浮面板的按键区高度：与宽度同比例缩放，整块键盘等比放大/缩小。 */
    fun floatingScaledHeight(baseHeight: Int, scale: Float): Int {
        val clamped = scale.coerceIn(FLOATING_SCALE_MIN, FLOATING_SCALE_MAX)
        return max(1, (baseHeight * clamped).roundToInt())
    }

    /**
     * 悬浮面板底边与屏幕底边之间留的空隙（px）。
     *
     * 取 [FLOATING_BOTTOM_GAP_DP] 与「导航栏留白 + 一小格」的较大值：手势条/三键导航
     * 再高也不会把面板压到系统手势区上。
     */
    fun floatingBottomGap(navInset: Int, density: Float): Int {
        val base = max(1, (FLOATING_BOTTOM_GAP_DP * density).toInt())
        val withNav = navInset.coerceAtLeast(0) + (FLOATING_STATUS_GAP_DP * density).toInt()
        return max(base, withNav)
    }

    /**
     * 悬浮形态的候选字号系数（1 = 主题原值）。
     *
     * 悬浮面板只有屏宽的 42%，候选条沿用普通形态的字号时一行只能放下两三枚词。这里按面板
     * 相对基准宽度的比例收敛：基准宽度（用户缩放 1.0）取 [FLOATING_CANDIDATE_SCALE_BASE]
     * （0.62），面板更窄时按 0.35 次幂继续收，更宽时回升，但不超过主题原值，也不低于
     * [FLOATING_CANDIDATE_SCALE_MIN]，保证字仍然读得清。
     */
    fun floatingCandidateScale(panelWidth: Int, baseWidth: Int): Float {
        if (panelWidth <= 0 || baseWidth <= 0) return 1f
        val ratio = panelWidth.toFloat() / baseWidth
        val scaled = FLOATING_CANDIDATE_SCALE_BASE * ratio.toDouble().pow(0.35).toFloat()
        return scaled.coerceIn(FLOATING_CANDIDATE_SCALE_MIN, 1f)
    }

    /**
     * 分割键盘的缝宽与面板宽度，按键布局和面板边界**只认这一个函数**。
     *
     * [Keyboard] 用它算每行让出的缝与一枚权重键的基准宽度；[KeyboardWindow] 拿同一个缝宽经
     * [splitPanelWidth] 算左右面板；[com.liyu.ime.core.InputView] 画中间缺口时读窗口透出的那
     * 一个值。三处都从同一次计算取数，设置里的比例改一次，缝、面板与缺口一起变，不会再出现
     * 「内容按一个比例缩、背景按另一个比例摆」的空白。
     *
     * @param width 键盘可用宽度（px）。按键布局传键盘自己的 `allowedWidth`，窗口传面板坐标
     *   里的宽度；两者是同一块区域的等效宽度。
     * @param percent 设置里的「空格分割比例」（0–[SPLIT_PERCENT_MAX]）。0 表示不分。
     * @param baseGapPx 比例 100% 时**两块面板之间**的缝宽（px）。调用方传
     *   `dp(SPLIT_GAP_DP) − horizontalGap`：视觉上键帽之间的通道比面板缝宽出两侧键帽
     *   各自缩进的那半个间距，见 [Keyboard.splitGap]。
     */
    fun splitGeometry(
        width: Int,
        percent: Int,
        baseGapPx: Int,
    ): SplitGeometry {
        if (width <= 0) return SplitGeometry(0, 1)
        val clampedPercent = percent.coerceIn(0, SPLIT_PERCENT_MAX)
        val raw = baseGapPx.coerceAtLeast(0).toLong() * clampedPercent / 100L
        val limit = width.toLong() * SPLIT_GAP_MAX_PERCENT / 100
        val gap = raw.coerceIn(0L, limit.coerceAtLeast(0L)).toInt()
        // 每半至少留 1px：屏幕极窄时也不会算出 0 宽面板。
        val panelWidth = max(1, (width - gap) / 2)
        return SplitGeometry(gap, panelWidth)
    }

    /** 兼容入口：只要缝宽（[baseGapPx] 含义同 [splitGeometry]）。 */
    fun splitGap(
        width: Int,
        percent: Int,
        baseGapPx: Int,
    ): Int = splitGeometry(width, percent, baseGapPx).gap

    /**
     * 横屏按键区的高度（px）= 面板高度 − 顶栏 − 底部留白。
     *
     * 这是横屏高度方程的唯一出处：
     * - 全宽：224 dp 面板（672 px）− 52 dp 顶栏（156 px）− 24 dp 导航留白（72 px）= 444 px，
     *   444 = 4 行 32 dp 键帽（384）+ 3 条行缝（60，每条 20 px）；
     * - 悬浮：236 dp 面板（708 px）− 69 dp 顶栏（207 px）− 16 dp 面板留白（48 px）= 453 px，
     *   453 = 4 行键帽（384）+ 3 条行缝（69，每条 23 px）。
     *
     * 键帽高度由主题每行 `height` 固定，行缝只吸收余数，所以横屏不存在第二个缩放系数。
     */
    fun bodyHeight(
        panelPx: Int,
        barPx: Int,
        bottomPaddingPx: Int,
    ): Int = (panelPx - barPx - bottomPaddingPx.coerceAtLeast(0)).coerceAtLeast(0)

    fun splitPanelWidth(screenWidth: Int, gap: Int): Int =
        max(1, (screenWidth - gap) / 2)

    /** 悬浮面板居中时的左边距。 */
    fun floatingPanelLeft(screenWidth: Int, panelWidth: Int): Int =
        ((screenWidth - panelWidth) / 2).coerceAtLeast(0)

    /**
     * 悬浮面板纵向可移动的距离（px）：面板顶边以下、状态栏与 [keepGap] 之上。
     *
     * 面板默认贴底（translationY = 0），往上最多能走这么远；屏幕放不下时给 0，
     * 于是纵向拖不动但也不会把面板拖出屏幕。
     */
    fun floatingVerticalRange(
        panelTop: Int,
        statusBarInset: Int,
        keepGap: Int,
    ): Int = (panelTop - statusBarInset - keepGap).coerceAtLeast(0)

    /** 记忆里的纵向比例（0 = 贴底，1 = 最高）换算成 translationY（≤ 0）。 */
    fun floatingTranslationY(ratio: Float, range: Int): Float =
        -ratio.coerceIn(0f, 1f) * range.coerceAtLeast(0)

    /** 把当前 translationY 折回 0..1 的纵向比例，用于持久化。 */
    fun floatingRatioY(translationY: Float, range: Int): Float =
        if (range <= 0) 0f else (-translationY / range).coerceIn(0f, 1f)

    /** 记忆里的横向比例（0 = 贴左、0.5 = 居中、1 = 贴右）换算成 translationX。 */
    fun floatingTranslationX(ratio: Float, range: Int): Float =
        (ratio.coerceIn(0f, 1f) - 0.5f) * range.coerceAtLeast(0)

    /** 把当前 translationX 折回 0..1 的横向比例，用于持久化。 */
    fun floatingRatioX(translationX: Float, range: Int): Float =
        if (range <= 0) 0.5f else (translationX / range + 0.5f).coerceIn(0f, 1f)

    /**
     * 按键区高度预算：在「用户高度」与「屏幕可用空间」之间取合理值。
     *
     * 三个量依次收窄：
     * 1. `room` = 屏高 − 顶部候选栏 − 底部留白 —— 屏幕里真正放得下的高度，永远是硬边界，
     *    保证面板不会溢出屏幕、也不会压住状态栏；
     * 2. `percent` = 屏高的 [MAX_PANEL_HEIGHT_PERCENT] 再扣掉这两项 —— 默认上限；
     * 3. 两者取小，再和主题/用户算出来的 [naturalBody] 取小。
     *
     * 所以用户把键盘高度调得比 55% 更大时，结果被压回 55%；调得比 55% 更小时按用户的值，
     * 不会被放大。旧实现里 `available <= 0` 会回退成 `maxTotal`（屏高 55%），在「候选栏 +
     * 底部留白已经超过 55%」的极端配置下会让面板总高远大于 55%、把键盘顶出屏幕。
     *
     * @param naturalBody 主题/用户高度算出来的按键区高度；传 [Int.MAX_VALUE] 表示「按上限」。
     */
    fun bodyBudget(
        screenHeight: Int,
        headerHeight: Int,
        bottomPadding: Int,
        naturalBody: Int,
        maxPercent: Int = MAX_PANEL_HEIGHT_PERCENT,
    ): Int {
        if (screenHeight <= 0) return 0
        val percentLimit = maxPercent.coerceIn(1, 100)
        val fixed = headerHeight.coerceAtLeast(0) + bottomPadding.coerceAtLeast(0)
        val room = (screenHeight - fixed).coerceAtLeast(0)
        val percent = (screenHeight * percentLimit / 100 - fixed).coerceAtLeast(0)
        // 上限连候选栏都放不下时（极小屏 / 超大字号），以屏幕剩下多少为准，避免回退成整屏。
        val limit = if (percent in 1..room) percent else room
        return naturalBody.coerceIn(0, limit)
    }

    /**
     * 悬浮形态的按键区预算：先按 42% 算，装不下最小键区时放宽到 45%。
     *
     * 悬浮面板要同时满足「键帽 ≥18 dp」「候选带↔键帽 ≥4 dp」「顶栏 ≥40 dp」：42% 的
     * 453 px 在 4 行按键 + 键盘底行下装不进 18 dp 键帽（算式：4 × 82 px 键行 + 19 px
     * 底行 + 120 px 顶栏 = 467 px > 453 px），所以先按 42% 算，若得到的按键区小于
     * [minKeyArea]，就取「恰好满足最小键区」的值，并把上限放宽到
     * [FLOATING_RELAXED_PANEL_HEIGHT_PERCENT]（45% = 486 px）。
     *
     * @param minKeyArea 满足「键帽 ≥18 dp」所需的按键区高度（px）。
     */
    fun floatingBodyBudget(
        screenHeight: Int,
        headerHeight: Int,
        bottomPadding: Int,
        naturalBody: Int,
        minKeyArea: Int,
    ): Int {
        val standard = bodyBudget(
            screenHeight = screenHeight,
            headerHeight = headerHeight,
            bottomPadding = bottomPadding,
            naturalBody = naturalBody,
            maxPercent = FLOATING_MAX_PANEL_HEIGHT_PERCENT,
        )
        if (standard >= minKeyArea) return standard
        val relaxed = bodyBudget(
            screenHeight = screenHeight,
            headerHeight = headerHeight,
            bottomPadding = bottomPadding,
            naturalBody = naturalBody,
            maxPercent = FLOATING_RELAXED_PANEL_HEIGHT_PERCENT,
        )
        return minOf(minKeyArea, relaxed).coerceAtLeast(standard)
    }

    /**
     * 把整块按键区等比缩到 [targetBody] 高。
     *
     * 只在横屏且目标高度更小时调用；行高按同一比例缩放，纵向按键间距随之等比收缩，
     * 触摸命中用的是同一份 [KeyBox]，所以缩放后按键不会错位。
     */
    fun scaleHeights(boxes: List<KeyBox>, currentHeight: Int, targetBody: Int): List<KeyBox> {
        if (currentHeight <= 0 || targetBody <= 0 || targetBody >= currentHeight) return boxes
        val scale = targetBody.toFloat() / currentHeight
        return boxes.map {
            it.copy(
                y = (it.y * scale).roundToInt(),
                height = max(1, (it.height * scale).roundToInt()),
            )
        }
    }

    /**
     * 按行把键盘拆成左右两半，各自等比填满自己的面板。
     *
     * 每行以「中点左边最后一个完整按键」为分界：交界键整枚归左半，因此**不会有按键
     * 跨过中间空隙**，而每半内部的宽窄关系与键间距保持比例。两半的缩放系数各自计算，
     * 所以即使某行的权重分布不对称（例如底部功能行），两半也都能严丝合缝地贴住屏幕两侧。
     */
    fun splitRows(
        boxes: List<KeyBox>,
        keyboardWidth: Int,
        panelWidth: Int,
    ): List<KeyBox> {
        if (panelWidth <= 0 || keyboardWidth <= 0) return boxes
        val result = ArrayList<KeyBox>(boxes.size)
        boxes.groupBy { it.y }.toSortedMap().values.forEach { row ->
            val sorted = row.sortedBy { it.x }
            if (sorted.size < 2) {
                result.addAll(sorted)
                return@forEach
            }
            val middle = keyboardWidth / 2
            var splitIndex = -1
            for (i in sorted.indices) {
                if (sorted[i].hitRight <= middle) splitIndex = i
            }
            // 整行都落在右半（极窄行的极端情况）：左半留空，整行按右半处理。
            if (splitIndex < 0) splitIndex = 0
            // 至少给右半留一枚键，否则“右半”会退化成整行。
            if (splitIndex >= sorted.size - 1) splitIndex = sorted.size - 2

            val left = sorted.subList(0, splitIndex + 1)
            val right = sorted.subList(splitIndex + 1, sorted.size)

            val leftStart = left.first().hitLeft
            val leftEnd = left.maxOf { it.hitRight }
            val leftScale = scaleOf(leftStart, leftEnd, panelWidth)
            left.forEach {
                result.add(remap(it, leftStart, leftScale, 0))
            }

            val rightStart = right.first().hitLeft
            val rightEnd = right.maxOf { it.hitRight }
            val rightOffset = keyboardWidth - panelWidth
            val rightScale = scaleOf(rightStart, rightEnd, panelWidth)
            right.forEach {
                result.add(remap(it, rightStart, rightScale, rightOffset))
            }
        }
        return result
    }

    private fun scaleOf(start: Int, end: Int, panelWidth: Int): Float {
        val span = end - start
        return if (span <= 0) 1f else panelWidth.toFloat() / span
    }

    /**
     * 把一枚按键搬到缩放后的位置。
     *
     * 左右边界都由「缩放后的边界」一次性取整再反推，绝不分别对宽度与扩宽取整：相邻按键
     * 因此共享同一条像素边界，命中区域既不重叠也不留缝（分别取整会差 1px）。
     */
    private fun remap(box: KeyBox, base: Int, scale: Float, offset: Int): KeyBox {
        fun edge(value: Int): Int = ((value - base) * scale).roundToInt() + offset

        val hitLeft = edge(box.x - box.extraLeft)
        val hitRight = edge(box.x + box.width + box.extraRight)
        val visualLeft = edge(box.x)
        val visualRight = edge(box.x + box.width)
        val width = max(1, visualRight - visualLeft)
        return box.copy(
            x = visualLeft,
            width = width,
            extraLeft = visualLeft - hitLeft,
            extraRight = hitRight - (visualLeft + width),
        )
    }
}
