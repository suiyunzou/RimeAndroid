// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/** Independent settings for ordinary keys and Backspace. Zero strength means no vibration. */
data class FeedbackTuningProfile(
    val tone: String = "system", val volume: Int = 65,
    val pressStrength: Int = DEFAULT_PRESS_STRENGTH, val pressDuration: Int = DEFAULT_PRESS_DURATION,
    val releaseStrength: Int = 0, val releaseDuration: Int = 6,
    val releaseSound: Boolean = false,
    val hapticStyle: String = "crisp",
) {
    fun bounded() = copy(tone = tone.takeIf { it in TONES || isPackTone(it) } ?: "system", volume = volume.coerceIn(0,100),
        pressStrength = pressStrength.coerceIn(0,255), pressDuration = pressDuration.coerceIn(1,40),
        releaseStrength = releaseStrength.coerceIn(0,255), releaseDuration = releaseDuration.coerceIn(1,40),
        hapticStyle = hapticStyle.takeIf { it in HAPTICS } ?: "crisp")
    companion object {
        const val DEFAULT_PRESS_STRENGTH = 160
        const val DEFAULT_PRESS_DURATION = 16

        /**
         * 用户导入的音效包并入音色列表时的 id 前缀（`pack:<包显示名>`）。
         * 内置音色 id 不含冒号，前缀保证两侧永不冲突；包的增删是动态的，
         * 因此 id 合法性只在这里按前缀判断，包是否存在由 [FeedbackTuningRuntime] 播放时兜底。
         */
        const val PACK_PREFIX = "pack:"
        fun isPackTone(id: String) = id.startsWith(PACK_PREFIX)
        fun packToneId(name: String) = PACK_PREFIX + name
        fun packToneName(id: String) = if (isPackTone(id)) id.removePrefix(PACK_PREFIX) else id

        /** Mechvibes recordings: seven packs, each with key/space/delete/enter in both phases. */
        val RECORDINGS = linkedMapOf("mx_blue" to "Cherry MX 青轴", "mx_brown" to "Cherry MX 茶轴",
            "mx_red" to "Cherry MX 红轴", "mx_black" to "Cherry MX 黑轴", "topre" to "Topre 静电容键盘",
            "oreo" to "Everglide 奥利奥轴", "crystal" to "Everglide 水晶紫轴", "mx-black-v2" to "Cherry MX 黑轴 · 新录音")

        /**
         * KBSim recordings, re-fetched from the upstream MIT repository. They cover the
         * crisp, high-frequency half of the range that the Mechvibes set does not reach.
         */
        val KBSIM = linkedMapOf(
            "buckling-spring" to "Buckling Spring 弹簧键", "alps-blue" to "Alps SKCM 蓝轴",
            "kailh-box-navy" to "Kailh Box Navy 海军蓝", "cream" to "NK Cream 奶油轴",
            "alpaca" to "Durock Alpaca 羊驼轴", "gateron-black-ink" to "Gateron 黑墨 V2",
            "gateron-red-ink" to "Gateron 红墨 V2", "turquoise" to "JWK 青绿轴",
            "holy-panda" to "Holy Panda",
        )

        /** Every pack that has per-role files on disk. */
        val ALL_PACKS: Map<String, String> = linkedMapOf<String, String>().apply { putAll(RECORDINGS); putAll(KBSIM) }

        val TONES = linkedMapOf("system" to "系统").apply {
            putAll(ALL_PACKS)
            // 合成音（crisp/soft/deep）已剔除：质量不如录音包，且与「试听音色」重复占位。
        }
        val HAPTICS = linkedMapOf("crisp" to "清脆", "soft" to "柔和", "double" to "双击", "solid" to "厚实")
        fun shouldPlay(enabled: Boolean, normalRinger: Boolean, systemVolume: Int, volume: Int, release: Boolean, releaseSound: Boolean) =
            enabled && normalRinger && systemVolume > 0 && volume > 0 && (!release || releaseSound)
        fun shouldVibrate(enabled: Boolean, systemEnabled: Boolean, silent: Boolean, strength: Int, viewEnabled: Boolean) =
            enabled && systemEnabled && !silent && strength > 0 && viewEnabled
    }
}
