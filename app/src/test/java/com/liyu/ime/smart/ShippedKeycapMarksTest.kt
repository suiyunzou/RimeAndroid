package com.liyu.ime.smart

import com.liyu.data.theme.ThemeTestSupport
import com.liyu.data.theme.model.KeyActionToken
import com.liyu.data.theme.model.TextKeyboard
import com.liyu.data.theme.model.orAbsent
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Locks the shipped theme's keycap marks to the reference design (微信输入法).
 *
 * Every letter key draws one mark in its top corner and commits that same mark on a
 * downward flick, so the corner can never advertise something the key does not do.
 * The marks are read from the decoded model, and the flick's committed text is resolved
 * exactly as the runtime resolves it (KeyAction.kt: an inline `{label, commit, text}`
 * behaviour commits `commit`, a plain token commits its `preset_keys` entry's `commit`,
 * and a letter's click commits a key code rather than any text).
 */
class ShippedKeycapMarksTest : FunSpec({
    val theme = ThemeTestSupport.decodeThemeFile("src/main/assets/shared/liyu-reference.trime.yaml")

    val letterBoards = listOf("default", "qwerty")
    val shippedBoards = letterBoards + "number"

    /** key -> mark, the reference's top-corner marks in ASCII. */
    val marks = mapOf(
        "q" to "1", "w" to "2", "e" to "3", "r" to "4", "t" to "5",
        "y" to "6", "u" to "7", "i" to "8", "o" to "9", "p" to "0",
        "a" to "-", "s" to "/", "d" to ":", "f" to ";", "g" to "(", "h" to ")",
        "j" to "~", "k" to "\"", "l" to "'",
        "z" to "@", "x" to ".", "c" to "#", "v" to "`", "b" to "?", "n" to "!", "m" to "…",
    )

    fun keyboard(name: String): TextKeyboard = theme.presetKeyboards.getValue(name)

    /** How KeyAction turns an authored behaviour into the string it commits. */
    fun committed(token: KeyActionToken?): String = when (val present = token.orAbsent) {
        null -> ""
        is KeyActionToken.Inline -> present.commit ?: ""
        is KeyActionToken.Plain -> theme.presetKeys[present.token]?.commit ?: ""
    }

    fun tokenText(token: KeyActionToken?): String = when (val present = token.orAbsent) {
        null -> "<none>"
        is KeyActionToken.Plain -> present.token
        is KeyActionToken.Inline -> "inline(label=${present.label}, commit=${present.commit})"
    }

    /** The mark an inline behaviour draws in the corner, i.e. what the keycap shows. */
    fun inlineLabel(token: KeyActionToken?): String? = (token.orAbsent as? KeyActionToken.Inline)?.label

    fun letterKeys(name: String): Map<String, TextKeyboard.TextKey> = keyboard(name).keys
        .mapNotNull { key ->
            val token = (key.click.orAbsent as? KeyActionToken.Plain)?.token
            if (token != null && token.length == 1 && token[0] in 'a'..'z') token to key else null
        }.toMap()

    /** The ordered (click, width, corner mark, flick commit) of every key, for equality. */
    fun projection(name: String): List<List<Any>> = keyboard(name).keys.map { key ->
        listOf<Any>(tokenText(key.click), key.width, key.labelSymbol, committed(key.swipeDown))
    }

    fun rowsOf(keyboard: TextKeyboard): List<List<TextKeyboard.TextKey>> {
        // Same wrap rule as Keyboard: the next key starts a row when the column limit or
        // the allowed width is reached.
        val maxColumns = if (keyboard.columns == -1) Int.MAX_VALUE else keyboard.columns
        val rows = mutableListOf<List<TextKeyboard.TextKey>>()
        var row = mutableListOf<TextKeyboard.TextKey>()
        var total = 0f
        var column = 0
        for (key in keyboard.keys) {
            val weight = if (key.width != 0f) key.width else if (key.click.orAbsent != null) keyboard.width else 0f
            if (column >= maxColumns || total + weight > 100.0001f) {
                rows.add(row)
                row = mutableListOf()
                total = 0f
                column = 0
            }
            row.add(key)
            total += weight
            if (key.click.orAbsent != null) column++
        }
        rows.add(row)
        return rows
    }

    test("both letter keyboards show the reference mark on every one of the 26 letters") {
        for (name in letterBoards) {
            val keys = letterKeys(name)
            withClue("$name exposes ${keys.size} letter keys") { keys.size shouldBe 26 }
            withClue("$name letter mark map") {
                keys.mapValues { it.value.labelSymbol } shouldBe marks
            }
            for ((letter, mark) in marks) {
                withClue("$name/$letter labelSymbol") {
                    keys.getValue(letter).labelSymbol shouldBe mark
                }
            }
        }
    }

    test("every letter key's downward flick commits exactly the mark its corner shows") {
        for (name in letterBoards) {
            for ((letter, key) in letterKeys(name)) {
                val down = key.swipeDown
                withClue("$name/$letter swipe_down must be an inline label/commit pair") {
                    (down is KeyActionToken.Inline) shouldBe true
                }
                withClue("$name/$letter flick commit") {
                    committed(down) shouldBe key.labelSymbol
                }
                withClue("$name/$letter flick label") {
                    (down as? KeyActionToken.Inline)?.label shouldBe key.labelSymbol
                }
            }
        }
    }

    test("every letter key centres its corner mark with key_symbol_offset_x 0") {
        for (name in letterBoards) {
            for ((letter, key) in letterKeys(name)) {
                withClue("$name/$letter key_symbol_offset_x") { key.keySymbolOffsetX shouldBe 0f }
                withClue("$name/$letter key_symbol_offset_y") { key.keySymbolOffsetY shouldBe 0f }
            }
        }
    }

    test("default and qwerty stay identical apart from their own name field") {
        withClue("key count") { keyboard("default").keys.size shouldBe keyboard("qwerty").keys.size }
        withClue("default vs qwerty (click, width, corner mark, flick commit)") {
            projection("default") shouldBe projection("qwerty")
        }
    }

    test("the number keyboard commits the reference marks, with BackSpace ending row 2") {
        val number = keyboard("number")
        val rows = rowsOf(number)
        withClue("number row count") { rows.size shouldBe 5 }
        val expected = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            listOf("-", "/", ":", "~", "(", ")", "…", "@", "\"", "'"),
            listOf(",", ".", "\\", "?", "!", ";", "[", "]"),
        )
        for (index in 0..1) {
            withClue("number row $index keys") { rows[index].size shouldBe expected[index].size }
            withClue("number row $index commits") {
                rows[index].map { committed(it.click) } shouldBe expected[index]
            }
            withClue("number row $index labels match their commits") {
                rows[index].map { inlineLabel(it.click) } shouldBe expected[index]
            }
        }
        withClue("number row 2 keeps 8 marks then BackSpace") {
            rows[2].size shouldBe 9
            rows[2].dropLast(1).map { committed(it.click) } shouldBe expected[2]
            rows[2].dropLast(1).map { inlineLabel(it.click) } shouldBe expected[2]
            tokenText(rows[2].last().click) shouldBe "BackSpace"
            rows[2].last().width shouldBe 20f
        }
    }

    test("the static hint table the editor and the preview draw matches the shipped marks") {
        // The binding editor and the settings preview cannot read a theme, so they carry their
        // own copy of this table. Comparing it here means a retargeted keycap cannot leave the
        // two previews advertising the previous mark.
        for (letter in marks.keys) {
            withClue("KeyBindingLabels.defaultHint(\"$letter\")") {
                KeyBindingLabels.defaultHint(letter) shouldBe marks.getValue(letter)
            }
        }
        KeyBindingLabels.defaultHint("shift") shouldBe "EN"
    }

    test("no shipped keycap shows or commits a full-width mark: those belong to the symbol panel") {
        val fullwidth = "，。？！：；、（）【】「」《》"
        for (name in shippedBoards) {
            for (key in keyboard(name).keys) {
                val where = "$name/${tokenText(key.click)}"
                withClue("$where label_symbol '${key.labelSymbol}'") {
                    key.labelSymbol.any { it in fullwidth } shouldBe false
                }
                withClue("$where click commit '${committed(key.click)}'") {
                    committed(key.click).any { it in fullwidth } shouldBe false
                }
                withClue("$where flick commit '${committed(key.swipeDown)}'") {
                    committed(key.swipeDown).any { it in fullwidth } shouldBe false
                }
            }
        }
    }
})
