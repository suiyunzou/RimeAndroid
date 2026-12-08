// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.util

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class SliderAccentTest : FunSpec({
    test("green thumb stays visible on both light and dark cards") {
        // 滑杆滑块压在卡片底上：浅色卡片白底、深色卡片 #262628。
        listOf(0xFFFFFFFF.toInt(), 0xFF262628.toInt()).forEach { card ->
            val dot = SliderAccent.greenOn(card)
            // WCAG 对比度 ≥ 3 才叫「一眼看见」；绿色在两种底色上都超过 3。
            (SliderAccent.contrastRatio(dot, card) >= 3.0) shouldBe true
            // 明确不是黑色/近黑：绿色分量必须明显高于红蓝。
            val green = (dot shr 8) and 0xFF
            val red = (dot shr 16) and 0xFF
            val blue = dot and 0xFF
            (green > red && green > blue) shouldBe true
        }
    }

    test("light and dark themes get their own green and track") {
        SliderAccent.green(false) shouldBe SliderAccent.GREEN_LIGHT
        SliderAccent.green(true) shouldBe SliderAccent.GREEN_DARK
        SliderAccent.track(false) shouldBe SliderAccent.TRACK_LIGHT
        SliderAccent.track(true) shouldBe SliderAccent.TRACK_DARK
        // 深色底上选亮一档的绿，浅色底上选深一档的绿。
        SliderAccent.greenOn(0xFF262628.toInt()) shouldBe SliderAccent.GREEN_DARK
        SliderAccent.greenOn(0xFFFFFFFF.toInt()) shouldBe SliderAccent.GREEN_LIGHT
    }

    test("track is distinguishable from the card background") {
        listOf(0xFFFFFFFF.toInt(), 0xFF262628.toInt()).forEach { card ->
            val track = SliderAccent.track(SliderAccent.isDark(card))
            (SliderAccent.contrastRatio(track, card) > 1.1) shouldBe true
        }
    }
})
