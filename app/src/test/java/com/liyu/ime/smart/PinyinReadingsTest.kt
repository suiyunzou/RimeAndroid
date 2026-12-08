// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.File

/**
 * 导入词库的「码 ↔ 词语」校验。
 *
 * 动机：`LocalDictionaryParser` 只检查码的字符集，列错位的词包能把任意字挂到
 * `nihaoma` 这类常用码上；导入通道的 quality 基数远高于正常词条，一旦放进去就会
 * 压过正确候选。设备侧曾出现「输入 nihaoma 却得到 你看好吗 / 嗯 / 呱 / 叽」。
 */
class PinyinReadingsTest : FunSpec({
    val asset = File("src/main/assets/candidate-policy/pinyin-readings.txt")
    val readings: PinyinReadings = asset.bufferedReader(Charsets.UTF_8).use {
        PinyinReadings.parse(it.readLines().asSequence())
    }

    test("shipped readings table covers the characters the dictionaries use") {
        asset.exists() shouldBe true
        readings.size shouldBe 20912
        readings.readingsOf('你').shouldNotBeNull() shouldContain "ni"
        readings.readingsOf('长').shouldNotBeNull().containsAll(listOf("chang", "zhang")) shouldBe true
        readings.readingsOf('呱').shouldNotBeNull().containsAll(listOf("gu", "gua")) shouldBe true
        readings.readingsOf('叽').shouldNotBeNull() shouldContain "ji"
        // 嗯 在 zi 词库里是 ǹ / ǹg 两族，去声调后分别是 n 与 ng。
        readings.readingsOf('嗯').shouldNotBeNull().containsAll(listOf("n", "ng")) shouldBe true
    }

    test("pinyin normalization agrees on tone marks, digits and apostrophes") {
        for (raw in listOf("nǐ hǎo ma", "ni3 hao3 ma", "ni'hao'ma", "NI HAO MA", "  ni hao ma  ")) {
            PinyinReadings.normalizeCode(raw) shouldBe "ni hao ma"
        }
        PinyinReadings.normalizeCode("nǚ ér") shouldBe "nv er"
        PinyinReadings.normalizeCode("lü4") shouldBe "lv"
    }

    test("a word whose reading cannot produce it is rejected") {
        // 音节数对不上：1 个汉字配 3 个音节，正是列错位词包的形态。
        readings.mismatch("呱", "ni hao ma") shouldBe "音节数 3 与词语的读音单元数 1 不符"
        // 4 个汉字配 3 个音节。
        readings.mismatch("你看好吗", "ni hao ma") shouldBe "音节数 3 与词语的读音单元数 4 不符"
        // 音节数一致，但「呱」读不出 ni。
        val single = readings.mismatch("呱", "ni").orEmpty()
        single.startsWith("「呱」的读音不含 ni") shouldBe true
    }

    test("correct words pass, including multi-reading characters and latin runs") {
        readings.mismatch("你好吗", "ni hao ma") shouldBe null
        readings.mismatch("你号码", "ni hao ma") shouldBe null
        readings.mismatch("长", "chang") shouldBe null
        readings.mismatch("长", "zhang") shouldBe null
        readings.mismatch("A股", "a gu") shouldBe null
        readings.mismatch("WiFi密码", "wifi mi ma") shouldBe null
        // 表里没有的字放行，避免误杀生僻字词条。
        readings.mismatch("𠀀", "he") shouldBe null
    }

    test("parse drops mismatched rows, keeps the rest and reports the line numbers") {
        val tsv = buildString {
            appendLine("你好吗\tni hao ma\t100")
            appendLine("呱\tnihaoma\t900")
            appendLine("坏码\t123")
            appendLine("你看好吗\tni hao ma")
        }
        val result = LocalDictionaryParser.parse(tsv.toByteArray(), readings)
        result.entries.map { it.text } shouldBe listOf("你好吗")
        result.readingMismatch shouldBe 2
        result.invalid shouldBe 1
        result.readingProblems.size shouldBe 2
        result.readingProblems.first().startsWith("第 2 行 呱：「呱」的读音不含 nihaoma") shouldBe true
    }

    test("a file with no valid row fails loudly instead of importing nothing silently") {
        val tsv = "呱\tnihaoma\t900\n你看好吗\tni hao ma\n"
        io.kotest.assertions.throwables.shouldThrow<IllegalArgumentException> {
            LocalDictionaryParser.parse(tsv.toByteArray(), readings)
        }.message.orEmpty().startsWith("词库的拼音与词语对不上，未导入。") shouldBe true
    }

    test("without a readings table only the structural check runs") {
        val result = LocalDictionaryParser.parse("呱\tnihaoma\t900\n".toByteArray())
        result.entries.single().text shouldBe "呱"
        result.readingMismatch shouldBe 0
    }

    // 「我的词条」放宽：用户写 jian'pin 也得能存。导入通道保持逐字比对，两者互不干扰。
    test("manual entry accepts full pinyin, abbreviations and mixed spellings") {
        readings.manualEntryProblem("李健", "li jian") shouldBe null
        readings.manualEntryProblem("李健", "lj") shouldBe null
        readings.manualEntryProblem("李健", "l j") shouldBe null
        readings.manualEntryProblem("李健", "li j") shouldBe null
        readings.manualEntryProblem("星河工作室", "xhgzs") shouldBe null
        readings.manualEntryProblem("A股", "a gu") shouldBe null
        // 导入通道不受影响：同样的简拼仍然报错。
        (readings.mismatch("李健", "lj") != null) shouldBe true
    }

    test("manual entry still explains a wrong syllable count in plain Chinese") {
        val problem = readings.manualEntryProblem("李健", "li jian xin").orEmpty()
        problem.contains("3 段") shouldBe true
        problem.contains("2 个字") shouldBe true
        problem.contains("读音单元") shouldBe false
        // 每字分开写时，「李」读不出 jian 仍然要说清楚。
        readings.manualEntryProblem("李健", "jian li").orEmpty().startsWith("「李」读不出 jian") shouldBe true
    }

    test("an abbreviated code gets a full-pinyin companion so both spellings work") {
        val entry = LocalDictionaryParser.Entry("李健", "lj")
        LocalDictionaryCodes.expand(entry, readings).map { it.code } shouldBe listOf("lj", "li jian")
        // 用户自己写了多段就照原样存，不再派生。
        val spaced = LocalDictionaryParser.Entry("李健", "li jian")
        LocalDictionaryCodes.expand(spaced, readings).map { it.code } shouldBe listOf("li jian")
        // 读音表拼不出来时不猜：只留用户写的那条。
        LocalDictionaryCodes.expand(entry, PinyinReadings.EMPTY).map { it.code } shouldBe listOf("lj")
    }
})
