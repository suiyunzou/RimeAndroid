// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.ints.shouldBeLessThanOrEqual

/**
 * The keyboard body height used to be a fixed 212 dp, which squashed the rows on a
 * tall screen and left the candidate strip on top of the keys. These cases pin the
 * shape of the replacement rule without needing an Android context: they model the
 * same arithmetic the class applies to `DisplayMetrics`.
 */
class AdaptiveKeyboardHeightTest : FunSpec({
    // mirrors SmartInputPrefs.defaultReferenceKeyboardHeight()
    fun heightFor(widthPx: Int, heightPx: Int, density: Float): Int {
        val shortestSideDp = (minOf(widthPx, heightPx) / density).toInt()
        val screenHeightDp = (heightPx / density).toInt()
        val byHeight = (screenHeightDp * 0.255f).toInt()
        val byWidth = (shortestSideDp * 0.66f).toInt()
        return minOf(byHeight, byWidth).coerceIn(144, 320)
    }

    test("a tall phone gets a taller keyboard than the old fixed default") {
        // 1440x3200 @ 2.75 -> 523 dp wide, 1163 dp tall
        heightFor(1440, 3200, 2.75f) shouldBeGreaterThan 212
    }

    test("the result never exceeds the range the layout stays legible in") {
        val screens = listOf(
            720 to 1280, 1080 to 1920, 1080 to 2400, 1440 to 3200, 1080 to 1080, 2400 to 1080,
        )
        for ((w, h) in screens) {
            for (density in listOf(1.5f, 2f, 2.625f, 2.75f, 3.5f)) {
                heightFor(w, h, density) shouldBeInRange 144..320
            }
        }
    }

    test("a short screen does not produce a keyboard taller than the screen") {
        // 720x1280 @ 2.0 -> 640 dp tall, so the keyboard must stay well under that
        val height = heightFor(720, 1280, 2f)
        height shouldBeLessThanOrEqual 320
        height shouldBeInRange 144..320
    }

    test("narrow screens are also bounded by width so keys stay tappable") {
        val wide = heightFor(1440, 3200, 3.5f)   // 411 dp wide, 914 dp tall
        val narrow = heightFor(720, 3200, 3.5f)  // 205 dp wide, 914 dp tall
        narrow shouldBeLessThanOrEqual wide
    }
})
