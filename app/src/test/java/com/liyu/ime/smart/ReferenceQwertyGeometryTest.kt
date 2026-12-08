package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.math.abs

class ReferenceQwertyGeometryTest : FunSpec({
    test("letter caps stay symmetric and separated at supported phone widths") {
        for (width in listOf(320f, 360f, 384f, 411.43f, 600f)) {
            for (r in 0..2) {
                val caps = ReferenceQwertyGeometry.row(width, r)
                caps.size shouldBe if (r == 0) 10 else 9
                caps.forEach { (it.width > 0f && it.left >= 0 && it.left + it.width <= width) shouldBe true }
                (abs(caps.first().left - (width - caps.last().left - caps.last().width)) < .001f) shouldBe true
                caps.zipWithNext().forEach { (a, b) ->
                    (b.left - a.left - a.width >= ReferenceQwertyGeometry.GAP_X - .001f) shouldBe true
                }
            }
        }
    }
    test("calibrated phone setting renders reference-height caps without widening them") {
        val body = ReferenceQwertyGeometry.bodyHeight(null, null, 216)
        body shouldBe 229
        val density = 450f / 160
        val row = ReferenceQwertyGeometry.rowHeight(body.toFloat())
        val padding = (ReferenceQwertyGeometry.GAP_Y / 2 * density).toInt()
        for (r in 0..2) {
            val heightPx = ((r + 1) * row * density).toInt() - (r * row * density).toInt() - 2 * padding
            (heightPx in 146..147) shouldBe true
        }
        val widthPx = ReferenceQwertyGeometry.row(384f, 0).first().width * density
        (widthPx in 94f..95f) shouldBe true
    }
    test("calibration preserves relative height choices and does not apply twice") {
        ReferenceQwertyGeometry.bodyHeight(null, null, null) shouldBe 212
        ReferenceQwertyGeometry.bodyHeight(null, 258, 216) shouldBe 229
        ReferenceQwertyGeometry.bodyHeight(241, 258, 216) shouldBe 229
        ReferenceQwertyGeometry.bodyHeight(245, 258, 216) shouldBe 233
        ReferenceQwertyGeometry.bodyHeight(null, null, 220) shouldBe 233
        ReferenceQwertyGeometry.bodyHeight(null, 144, null) shouldBe 144
        ReferenceQwertyGeometry.bodyHeight(null, null, 320) shouldBe 320
    }
    test("the default body renders the 46 dp keycap face documented by the shipped theme") {
        val body = ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT.toFloat()
        (abs(ReferenceQwertyGeometry.rowHeight(body) - 53f) < .001f) shouldBe true
        (abs(ReferenceQwertyGeometry.capHeight(body) - 46f) < .001f) shouldBe true
        // 53 dp row pitch x 4 rows + the 36 dp footer row is the theme's keyboard_height.
        (ReferenceQwertyGeometry.rowHeight(body) * 4 + ReferenceQwertyGeometry.FOOTER_HEIGHT) shouldBe 248f
    }
    test("heights saved before the 7 dp row gap keep their keycap face") {
        // (241 - 53) / 3 - 11 = 51.67 dp used to be the calibrated face for a 216 dp setting;
        // the migration subtracts 3 x (11 - 7) dp so the same setting still renders 51.67 dp.
        val body = ReferenceQwertyGeometry.bodyHeight(null, null, 216)
        (abs(ReferenceQwertyGeometry.capHeight(body.toFloat()) - 51.6667f) < .01f) shouldBe true
    }
    test("small and large height settings keep positive faces and fixed footer") {
        for (body in listOf(144f, 200f, 212f, 230f, 320f)) {
            (ReferenceQwertyGeometry.rowHeight(body) > ReferenceQwertyGeometry.GAP_Y) shouldBe true
            ReferenceQwertyGeometry.FOOTER_HEIGHT shouldBe 36f
        }
    }
})
