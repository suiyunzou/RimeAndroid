/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 横屏键盘形态的记忆与广播。
 *
 * 形态按横屏单独记忆（竖屏恒为普通，不读写这里的值）：旋转回横屏时恢复上次形态，
 * 冷启动时 [load] 会把上次的选择读回来。读写在同一个 SharedPreferences 文件里，
 * 与主题/皮肤无关，因此第三方主题也能用。
 */
object LandscapeShapeState {
    private const val PREFS_NAME = "landscape_shapes"
    private const val KEY_SHAPE = "shape"
    private const val KEY_FLOATING_OFFSET = "floating_offset"
    private const val KEY_FLOATING_OFFSET_Y = "floating_offset_y"
    private const val KEY_FLOATING_SCALE = "floating_scale"

    /** 悬浮面板的默认位置：横向居中、纵向贴底。 */
    const val DEFAULT_FLOATING_RATIO = 0.5f
    const val DEFAULT_FLOATING_RATIO_Y = 0f

    private val _shape = MutableStateFlow(LandscapeShape.NORMAL)
    val shape: StateFlow<LandscapeShape> = _shape.asStateFlow()

    /**
     * 横屏按键区的高度预算（px），0 表示不限制。
     *
     * 由 [com.liyu.ime.core.InputView] 按「面板不超过屏高 55%」算出；全键盘和九宫格
     * 都按它压自己的板高，两边的按键行高才不会一个高一个矮。
     */
    @Volatile
    var bodyBudgetPx: Int = 0

    /**
     * 悬浮形态的候选字号系数（1 = 主题原值），只影响横屏悬浮。
     *
     * 候选行是动态构建的，字号在 bind 时读取；把「当前形态要不要缩字」放在这里，
     * [com.liyu.ime.candidates.CandidateItemUi] 就不必认识形态与屏宽，换形态后
     * 下一次 bind 自动用新系数。非悬浮形态恒为 1。
     */
    @Volatile
    var candidateTextScale: Float = 1f

    /**
     * 九宫格键面字号的收敛系数（1 = 主题原值），只影响横屏悬浮。
     *
     * T9 的键帽比 26 键大得多，主题字号是按 26 键定的，套到 9 键上几乎填满键帽、与面板
     * 比例失衡。由 [com.liyu.ime.core.InputView] 按形态写入，键面绘制时乘上；键帽尺寸不变。
     */
    @Volatile
    var t9TextScale: Float = 1f

    /**
     * 横屏顶栏此刻是否整行交给候选行（与工具行同槽位互斥）。
     *
     * 微信输入法同机实测：横屏有候选时整行变成候选行——左端应用图标与右端圆钮一起让位，
     * 候选行首枚是白胶囊 + 绿字。这个开关由
     * [com.liyu.ime.bar.InputBarDelegate] 按「横屏主键盘 + 有候选」写入，
     * [com.liyu.ime.candidates.CandidateItemUi] 在 bind 时读它，换状态后下一次 bind 生效。
     */
    @Volatile
    var landscapeCandidateRow: Boolean = false

    /**
     * 横屏键面字号系数（1 = 主题 per-key 值，悬浮 0.8 = 16/20）。
     *
     * 只由 [com.liyu.ime.core.InputView] 按形态写入，[com.liyu.ime.keyboard.KeyView] 绘制时
     * 乘上；竖屏恒为 1，所以不影响竖屏字号。
     */
    @Volatile
    var keyTextScale: Float = 1f

    /**
     * 横屏候选字号的绝对 sp 值（0 = 跟主题）。全宽 18 sp、悬浮 15 sp。
     *
     * 用绝对值而不是主题相对系数：主题候选字号是竖屏 22 sp 的排版，横屏要按微信实测收一档，
     * 且悬浮再收一档，同时**不连带改竖屏**。
     */
    @Volatile
    var candidateTextSizeSp: Float = 0f

    /** 悬浮面板的横向位置：0 = 贴左、0.5 = 居中、1 = 贴右。 */
    private val _floatingOffset = MutableStateFlow(DEFAULT_FLOATING_RATIO)
    val floatingOffset: Float get() = _floatingOffset.value

    /**
     * 悬浮面板的纵向位置：0 = 贴底、1 = 能到的最高处。
     *
     * 与横向分开存：横屏屏高很浅，纵向只需要记忆「抬起来多少」，默认贴底时行为与改造前一致。
     */
    private val _floatingOffsetY = MutableStateFlow(DEFAULT_FLOATING_RATIO_Y)
    val floatingOffsetY: Float get() = _floatingOffsetY.value

    /**
     * 悬浮面板的缩放比例（1 = 基准宽度）。
     *
     * 用户拖四角把手等比放大/缩小，宽度与按键区高度一起乘这个比例；夹在
     * [LandscapeShapeGeometry.FLOATING_SCALE_MIN]–[LandscapeShapeGeometry.FLOATING_SCALE_MAX]。
     */
    private val _floatingScale = MutableStateFlow(1f)
    val floatingScale: Float get() = _floatingScale.value

    /** 面板尺寸/按键几何变化后的刷新回调，由输入视图注册。 */
    var onChanged: (() -> Unit)? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun current(): LandscapeShape = _shape.value

    fun load(context: Context): LandscapeShape {
        val stored = runCatching { prefs(context).getString(KEY_SHAPE, null) }.getOrNull()
        val value = LandscapeShape.fromPref(stored)
        _shape.value = value
        _floatingOffset.value =
            runCatching { prefs(context).getFloat(KEY_FLOATING_OFFSET, DEFAULT_FLOATING_RATIO) }
                .getOrDefault(DEFAULT_FLOATING_RATIO).coerceIn(0f, 1f)
        _floatingOffsetY.value =
            runCatching { prefs(context).getFloat(KEY_FLOATING_OFFSET_Y, DEFAULT_FLOATING_RATIO_Y) }
                .getOrDefault(DEFAULT_FLOATING_RATIO_Y).coerceIn(0f, 1f)
        _floatingScale.value =
            runCatching { prefs(context).getFloat(KEY_FLOATING_SCALE, 1f) }
                .getOrDefault(1f)
                .coerceIn(
                    LandscapeShapeGeometry.FLOATING_SCALE_MIN,
                    LandscapeShapeGeometry.FLOATING_SCALE_MAX,
                )
        return value
    }

    /**
     * 记下悬浮面板的位置：横向 0 = 贴左、0.5 = 居中、1 = 贴右；纵向 0 = 贴底、1 = 最高。
     *
     * 下次旋转或冷启动还停在这里。纵向参数默认贴底，老的横向单参数调用点行为不变。
     */
    fun saveFloatingOffset(
        context: Context,
        ratio: Float,
        ratioY: Float = DEFAULT_FLOATING_RATIO_Y,
    ) {
        val clamped = ratio.coerceIn(0f, 1f)
        val clampedY = ratioY.coerceIn(0f, 1f)
        if (clamped == _floatingOffset.value && clampedY == _floatingOffsetY.value) return
        _floatingOffset.value = clamped
        _floatingOffsetY.value = clampedY
        runCatching {
            prefs(context).edit()
                .putFloat(KEY_FLOATING_OFFSET, clamped)
                .putFloat(KEY_FLOATING_OFFSET_Y, clampedY)
                .apply()
        }
    }

    /** 记下悬浮面板的缩放比例（拖四角的结果），落盘后面板按新尺寸重建。 */
    fun saveFloatingScale(context: Context, scale: Float) {
        val clamped = scale.coerceIn(
            LandscapeShapeGeometry.FLOATING_SCALE_MIN,
            LandscapeShapeGeometry.FLOATING_SCALE_MAX,
        )
        if (clamped == _floatingScale.value) return
        _floatingScale.value = clamped
        runCatching { prefs(context).edit().putFloat(KEY_FLOATING_SCALE, clamped).apply() }
    }

    /** 复位手势：回到「横向居中、纵向贴底、原始大小」，立即落盘。 */
    fun resetFloatingOffset(context: Context) {
        saveFloatingOffset(context, DEFAULT_FLOATING_RATIO, DEFAULT_FLOATING_RATIO_Y)
        saveFloatingScale(context, 1f)
        notifyChanged()
    }

    fun select(context: Context, shape: LandscapeShape) {
        if (_shape.value == shape) {
            notifyChanged()
            return
        }
        _shape.value = shape
        runCatching { prefs(context).edit().putString(KEY_SHAPE, shape.prefValue).apply() }
        notifyChanged()
    }

    /** 循环切换：普通 → 悬浮 → 分割 → 普通。 */
    fun next(shape: LandscapeShape): LandscapeShape = when (shape) {
        LandscapeShape.NORMAL -> LandscapeShape.FLOATING
        LandscapeShape.FLOATING -> LandscapeShape.SPLIT
        LandscapeShape.SPLIT -> LandscapeShape.NORMAL
    }

    fun notifyChanged() {
        onChanged?.invoke()
    }
}
