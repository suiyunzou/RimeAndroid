package com.liyu.ime.smart

import com.liyu.data.theme.ThemeTestSupport
import com.liyu.data.theme.model.KeyActionToken
import com.liyu.data.theme.model.TextKeyboard
import com.liyu.data.theme.model.orAbsent
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.math.abs

/**
 * Ties the shipped theme numbers to the reference geometry the keyboard actually draws.
 *
 * The portrait letter rows are rebuilt from [ReferenceQwertyGeometry] (not from the YAML),
 * so the two sources must agree: the theme's `key_height`/`keyboard_height` describe the same
 * 53 dp pitch, and its gaps are the gaps the letter rows and the action/footer rows use.
 */
class ShippedThemeGeometryTest : FunSpec({
    val theme = ThemeTestSupport.decodeThemeFile("src/main/assets/shared/liyu-reference.trime.yaml")

    fun rowsOf(keyboard: TextKeyboard): List<Float> {
        // Same wrap rule as Keyboard: the next key starts a row when the column limit or
        // the allowed width is reached.
        val maxColumns = if (keyboard.columns == -1) Int.MAX_VALUE else keyboard.columns
        val rows = mutableListOf<Float>()
        var total = 0f
        var column = 0
        for (key in keyboard.keys) {
            val weight = if (key.width != 0f) key.width else if (key.click.orAbsent != null) keyboard.width else 0f
            if (column >= maxColumns || total + weight > 100.0001f) {
                rows.add(total)
                total = 0f
                column = 0
            }
            total += weight
            if (key.click.orAbsent != null) column++
        }
        rows.add(total)
        return rows
    }

    test("style carries the reference gaps, key pitch and bottom spacer") {
        with(theme.style) {
            keyboardPadding shouldBe 3
            horizontalGap shouldBe 4
            verticalGap shouldBe 7
            keyHeight shouldBe 53
            keyboardHeight shouldBe 248
            keyboardHeightLand shouldBe 200
            symbolTextSize shouldBe 12f
            keyboardPaddingBottom shouldBe 19
        }
    }

    test("the theme's key pitch equals the reference row pitch and renders a 46 dp keycap") {
        val pitch = theme.style.keyHeight.toFloat()
        pitch shouldBe ReferenceQwertyGeometry.rowHeight(ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT.toFloat())
        (pitch - theme.style.verticalGap) shouldBe ReferenceQwertyGeometry.capHeight(
            ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT.toFloat(),
        )
        (pitch - theme.style.verticalGap) shouldBe 46f
    }

    test("the theme's row gap is the gap the letter rows and the action rows are padded with") {
        theme.style.verticalGap.toFloat() shouldBe ReferenceQwertyGeometry.GAP_Y
        theme.style.horizontalGap.toFloat() shouldBe ReferenceQwertyGeometry.GAP_X
    }

    test("every row of every shipped keyboard fills 100 weight units") {
        for (name in listOf("default", "qwerty", "number")) {
            val rows = rowsOf(theme.presetKeyboards.getValue(name))
            rows.forEachIndexed { index, total ->
                withClue("$name row $index weight $total") { (abs(total - 100f) < .05f) shouldBe true }
            }
        }
    }

    test("each shipped keyboard's declared height equals its key rows plus the footer row") {
        for (name in listOf("default", "qwerty", "number")) {
            val keyboard = theme.presetKeyboards.getValue(name)
            val footer = keyboard.keys.firstOrNull { it.height > 0f }?.height ?: 0f
            val rows = rowsOf(keyboard).size
            ((rows - 1) * keyboard.height + footer).toInt() shouldBe keyboard.keyboardHeight
        }
    }

    test("space keeps 45-50% of the bottom row and the sides stay narrower") {
        for (name in listOf("default", "qwerty", "number")) {
            val keyboard = theme.presetKeyboards.getValue(name)
            val space = keyboard.keys.first { (it.click.orAbsent as? KeyActionToken.Plain)?.token == "space" }
            withClue("$name space width ${space.width}") {
                (space.width >= 45f && space.width <= 50f) shouldBe true
            }
            val sides = keyboard.keys.filter {
                (it.click.orAbsent as? KeyActionToken.Plain)?.token in
                    setOf("ReferenceNumbers", "ReferenceEmoji", "Keyboard_default", "Reference_symbols", "Return")
            }
            sides.forEach { key -> (key.width < space.width) shouldBe true }
        }
    }
})
