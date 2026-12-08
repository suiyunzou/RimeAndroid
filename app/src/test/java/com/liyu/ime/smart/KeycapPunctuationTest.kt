package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.io.File

class KeycapPunctuationTest : FunSpec({
    test("a period is shown and committed verbatim, with no Chinese/English mode") {
        // The cap and the commit path read one authored mark: display() takes no mode at all,
        // so the "." a Chinese-mode key writes is the "." it shows and the "." it commits,
        // exactly as in English mode.
        KeycapPunctuation.display(".") shouldBe "."
        KeycapPunctuation.isFullwidthMark(".") shouldBe false
        KeycapPunctuation.isHandDrawnMark('.') shouldBe true
        KeyBindingLabels.defaultHint("n") shouldBe "!"
        KeyBindingLabels.defaultHint("c") shouldBe "#"
    }

    test("a single mark is shown exactly as the key commits it, opening or closing half alike") {
        // Each half of a pair has its own keycap now, so folding a lone ")" into "(" would
        // print the same glyph on two keys and make the caps lie about what they commit.
        listOf(
            '.', ',', '!', '?', ':', ';', '(', ')', '[', ']', '{', '}', '"', '\'', '<', '>',
            '，', '。', '！', '？', '：', '；', '（', '）', '【', '】', '｛', '｝',
            '“', '”', '‘', '’', '《', '》', '〉', '」', '』', '〕', '］', '、', '…',
        ).forEach { raw ->
            KeycapPunctuation.display(raw.toString()) shouldBe raw.toString()
        }
    }

    test("two-character pairs collapse to their opening half") {
        mapOf(
            "“”" to "“", "\"\"" to "\"", "''" to "'", "<>" to "<", "《》" to "《",
            "「」" to "「", "『』" to "『", "()" to "(", "（）" to "（",
        ).forEach { (raw, expected) ->
            KeycapPunctuation.display(raw) shouldBe expected
        }
    }

    test("texts that are not exactly one pair stay unchanged") {
        listOf("ab", "...", "，。", "““", "」「", "abc", "。。").forEach { raw ->
            KeycapPunctuation.display(raw) shouldBe raw
        }
        KeycapPunctuation.display("") shouldBe ""
    }

    test("only ASCII single marks are pen-drawn and only full-width marks use the font") {
        "!?:;.,-+_/()\"'".forEach { KeycapPunctuation.isHandDrawnMark(it) shouldBe true }
        listOf('，', '。', '！', '？', '：', '；', '（', '）', '【', '】', '“', '”', '…', '、')
            .forEach { KeycapPunctuation.isHandDrawnMark(it) shouldBe false }
        KeycapPunctuation.isFullwidthMark("，") shouldBe true
        KeycapPunctuation.isFullwidthMark("“") shouldBe true
        KeycapPunctuation.isFullwidthMark(",") shouldBe false
        KeycapPunctuation.isFullwidthMark("...") shouldBe false
        KeycapPunctuation.isFullwidthMark("完成") shouldBe false
    }

    test("the shipped reference themes bind no full-width mark to a key label or commit") {
        // The panel owns the full-width marks; a key corner may only advertise what it commits,
        // so a binding that hard-codes "，" or "。" would reintroduce the mode split by data.
        val fullwidth = "，。？！：；、（）【】「」《》"
        listOf(
            "src/main/assets/shared/liyu-reference.trime.yaml",
        ).forEach { path ->
            val file = File(path)
            check(file.isFile) { "theme not found: $path (cwd=${File(".").absolutePath})" }
            file.readLines()
                .filter { it.trimStart().startsWith("label_symbol:") || it.trimStart().startsWith("commit:") }
                .filter { line -> fullwidth.any { it in line.substringAfter(':') } }
                .forEach { line -> throw AssertionError("$path binds a full-width mark: $line") }
        }
    }
})
