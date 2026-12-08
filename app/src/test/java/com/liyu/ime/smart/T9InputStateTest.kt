// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import com.osfans.trime.core.ContextProto
import com.osfans.trime.core.CompositionProto

class T9InputStateTest : FunSpec({
    test("a full phrase allows explicitly locking each ambiguous syllable") {
        val state = T9InputState()
        "64426".forEach { state.append(it) }
        state.spelling shouldBe "nihao"
        val ni = T9PinyinEngine.Choice("ni", 2)
        state.choices shouldContain ni
        state.lock(ni) shouldBe true
        state.pending shouldBe "426"
        state.spelling shouldBe "ni'hao"
        state.lock(T9PinyinEngine.Choice("hao", 3)) shouldBe true
        state.spelling shouldBe "ni'hao"
        state.pending shouldBe ""
    }
    test("locking an alternative changes actual spelling and can be undone") {
        val state = T9InputState()
        "64".forEach { state.append(it) }
        state.lock(T9PinyinEngine.Choice("mi", 2)) shouldBe true
        state.spelling shouldBe "mi"
        state.unlock() shouldBe true
        state.pending shouldBe "64"
        state.lock(T9PinyinEngine.Choice("ni", 2)) shouldBe true
        state.backspace() shouldBe true
        state.pending shouldBe "6"
    }
    test("单音节改拼只换这一节，长度与其它音节不动") {
        val state = T9InputState()
        "64426".forEach { state.append(it) }
        state.spelling shouldBe "nihao"
        state.lock(T9PinyinEngine.Choice("ni", 2)) shouldBe true
        state.lock(T9PinyinEngine.Choice("hao", 3)) shouldBe true
        state.spelling shouldBe "ni'hao"
        // 同码拼法：hao(426) 的另一种写法与它等长。
        val alternatives = state.alternatives(1)
        alternatives.isEmpty() shouldBe false
        alternatives.all { it.length == "hao".length } shouldBe true
        state.retarget(1, "gao") shouldBe true
        state.spelling shouldBe "ni'gao"
        state.syllables().map { it.spelling } shouldBe listOf("ni", "gao")
        state.syllables().map { it.digits } shouldBe listOf("64", "426")
    }
    test("改拼只接受同一数字码下的拼法") {
        val state = T9InputState()
        "64426".forEach { state.append(it) }
        state.lock(T9PinyinEngine.Choice("ni", 2)) shouldBe true
        state.lock(T9PinyinEngine.Choice("hao", 3)) shouldBe true
        // 长度不同 / 数字码不同的拼法都拒绝。
        state.retarget(1, "haoo") shouldBe false
        state.retarget(1, "ni") shouldBe false
        state.retarget(9, "gao") shouldBe false
        state.spelling shouldBe "ni'hao"
    }
    test("没显式选过的音节也能改拼：前一段按默认拼法定下来") {
        val state = T9InputState()
        "64426".forEach { state.append(it) }
        state.syllables().map { it.spelling } shouldBe listOf("ni", "hao")
        state.retarget(1, "gao") shouldBe true
        state.spelling shouldBe "ni'gao"
        state.pending shouldBe ""
        state.syllables().map { it.digits } shouldBe listOf("64", "426")
        // 只改第二节，前面的 ni 与剩余数字都不受影响。
        state.retarget(0, "mi") shouldBe true
        state.spelling shouldBe "mi'gao"
    }
    test("改拼后剩下的数字仍留在未确定区") {
        val state = T9InputState()
        "644269".forEach { state.append(it) }
        state.syllables().map { it.spelling } shouldBe listOf("ni", "hao", "w")
        state.retarget(0, "mi") shouldBe true
        state.syllables().first().spelling shouldBe "mi"
        state.pending shouldBe "4269"
        state.spelling shouldBe "mi'haow"
    }
    test("退格先撤回改拼，连续退格才删字母") {
        val state = T9InputState()
        "64426".forEach { state.append(it) }
        state.lock(T9PinyinEngine.Choice("ni", 2)) shouldBe true
        state.lock(T9PinyinEngine.Choice("hao", 3)) shouldBe true
        state.retarget(1, "gao") shouldBe true
        state.spelling shouldBe "ni'gao"
        // 与 T9Window 的退格路径一致：UndoRetarget 撤不动时才删字母。
        (state.undoRetarget() || state.backspace()) shouldBe true
        state.spelling shouldBe "ni'hao"
        state.syllables().size shouldBe 2
        // 再退一格：撤不动改拼了就按数字删，末节退回未确定区再少一位。
        (state.undoRetarget() || state.backspace()) shouldBe true
        state.spelling shouldBe "ni'ga"
    }
    test("撤回改拼不碰后续输入") {
        val state = T9InputState()
        "64426".forEach { state.append(it) }
        state.retarget(1, "gao") shouldBe true
        state.append('9')
        state.undoRetarget() shouldBe true
        // 撤回只把那一节放回未确定区，后来敲的 9 原样留下。
        state.pending shouldBe "644269"
        state.spelling shouldBe "nihaow"
        state.syllables().map { it.spelling } shouldBe listOf("ni", "hao", "w")
    }
    test("选过一部分之后，左栏拼法与改拼都从剩余部分算") {
        val state = T9InputState()
        "64426".forEach { state.append(it) }
        state.markSubmitted("nihao")
        // 部分上屏：引擎只留下 hao。
        state.synchronize("hao")
        state.spelling shouldBe "hao"
        state.syllables().map { it.digits } shouldBe listOf("426")
        state.alternatives(0) shouldContain "gao"
        state.retarget(0, "gao") shouldBe true
        state.spelling shouldBe "gao"
        state.undoRetarget() shouldBe true
        state.spelling shouldBe "hao"
    }
    test("按住空格左右拖：按拼音行横向比例选中音节") {
        val nihao = T9PinyinEngine.segment("64426").map { T9Syllable(it.digits, it.spelling) }
        // ni 占前两个字母、hao 占后三个：左 40% 落在 ni，右边落在 hao。
        T9SyllableLocator.syllableAtFraction(nihao, 0f) shouldBe 0
        T9SyllableLocator.syllableAtFraction(nihao, 0.1f) shouldBe 0
        T9SyllableLocator.syllableAtFraction(nihao, 0.39f) shouldBe 0
        T9SyllableLocator.syllableAtFraction(nihao, 0.4f) shouldBe 1
        T9SyllableLocator.syllableAtFraction(nihao, 1f) shouldBe 1
        // 越界的比例不能选到不存在的音节。
        T9SyllableLocator.syllableAtFraction(nihao, -1f) shouldBe 0
        T9SyllableLocator.syllableAtFraction(nihao, 9f) shouldBe 1
        T9SyllableLocator.syllableAtFraction(emptyList(), 0.5f) shouldBe -1
        // 三节时左端第一节、右端最后一节，与「按住不动＝最后一节」互补。
        val three = T9PinyinEngine.segment("644269").map { T9Syllable(it.digits, it.spelling) }
        T9SyllableLocator.syllableAtFraction(three, 0f) shouldBe 0
        T9SyllableLocator.syllableAtFraction(three, 0.99f) shouldBe 2
    }
    test("拼音行字母位置能换算成音节序号") {
        val three = T9PinyinEngine.segment("64426").map { T9Syllable(it.digits, it.spelling) }
        T9SyllableLocator.syllableAtLetter(three, 0) shouldBe 0
        T9SyllableLocator.syllableAtLetter(three, 1) shouldBe 0
        T9SyllableLocator.syllableAtLetter(three, 2) shouldBe 1
        T9SyllableLocator.syllableAtLetter(three, 4) shouldBe 1
        T9SyllableLocator.syllableAtLetter(three, 9) shouldBe 1
        T9SyllableLocator.syllableAtLetter(three, -1) shouldBe -1
        T9SyllableLocator.syllableAtLetter(emptyList(), 0) shouldBe -1
        // 行首还有三字母的已确认长拼音前缀时，要按整行位置回推。
        T9SyllableLocator.syllableAtLineLetter(three, 0, 8) shouldBe -1
        T9SyllableLocator.syllableAtLineLetter(three, 3, 8) shouldBe 0
        T9SyllableLocator.syllableAtLineLetter(three, 5, 8) shouldBe 1
    }
    test("数字串按同一套规则切段") {
        T9PinyinEngine.segment("64426").map { it.spelling } shouldBe listOf("ni", "hao")
        T9PinyinEngine.segment("64426").map { it.digits } shouldBe listOf("64", "426")
        T9PinyinEngine.segment("646426").map { it.spelling } shouldBe listOf("ming", "an")
        T9PinyinEngine.segment("646426").map { it.digits } shouldBe listOf("6464", "26")
        // 切不动的单键退化成声母字母，绝不吐数字。
        T9PinyinEngine.segment("12x").isEmpty() shouldBe true
        T9PinyinEngine.segment("3").map { it.spelling } shouldBe listOf("d")
        // 切段的拼法拼起来必须与送进引擎的拼写完全一致。
        listOf("64426", "944844", "2426", "94326").forEach {
            T9PinyinEngine.segment(it).joinToString("") { segment -> segment.spelling } shouldBe T9PinyinEngine.spell(it)
        }
    }
    test("single digits remain initials and prefix choices remain available") {
        T9PinyinEngine.spell("3") shouldBe "d"
        T9PinyinEngine.leadingChoices("3") shouldContain T9PinyinEngine.Choice("de", 1)
        T9PinyinEngine.leadingChoices("94") shouldContain T9PinyinEngine.Choice("zhong", 2)
    }
    test("candidate commit clears old digits before the next word") {
        val state = T9InputState()
        "64".forEach { state.append(it) }
        state.markSubmitted("ni")
        state.synchronize("")
        "96".forEach { state.append(it) }
        state.spelling shouldBe "wo"
    }
    test("partial candidate commit preserves only the engine's remaining spelling") {
        val state = T9InputState()
        "64426".forEach { state.append(it) }
        state.markSubmitted("nihao")
        state.synchronize("hao")
        state.spelling shouldBe "hao"
        state.append('6')
        state.spelling shouldBe "hao'm"
    }
    test("a stale syllable tap cannot overwrite newer digits") {
        val state = T9InputState()
        "96".forEach { state.append(it) }
        state.lock(T9PinyinEngine.Choice("ni", 2)) shouldBe false
        state.spelling shouldBe "wo"
    }
    test("a confirmed Han prefix is preserved even while the native raw input still includes it") {
        val state = T9InputState()
        "64426".forEach { state.append(it) }
        state.markSubmitted("nihao")
        state.synchronize(ContextProto(input = "nihao", composition = CompositionProto(preedit = "你 hǎo")))
        state.pending shouldBe "426"
        state.append('3')
        state.spelling shouldBe "nihaod"
        state.lock(T9PinyinEngine.Choice("hao", 3)) shouldBe true
        state.spelling shouldBe "nihao'd"
    }
    test("confirmed prefix mapping handles explicit separators and unknown projections conservatively") {
        T9ConfirmedPrefix.length(ContextProto(input = "ni'hao", composition = CompositionProto(preedit = "你 hǎo‸"))) shouldBe 3
        T9ConfirmedPrefix.length(ContextProto(input = "nihao", composition = CompositionProto(preedit = "nǐ hǎo"))) shouldBe 0
        T9ConfirmedPrefix.length(ContextProto(input = "xianv", composition = CompositionProto(preedit = "下 nǚ"))) shouldBe 3
        T9ConfirmedPrefix.length(ContextProto(input = "wozhidao", composition = CompositionProto(preedit = "🙋‍♀️"))) shouldBe 8
    }
    test("invalid or oversized input never escapes as digits") {
        T9PinyinEngine.spell("12x") shouldBe ""
        val state = T9InputState()
        repeat(48) { state.append('6') shouldBe true }
        state.append('6') shouldBe false
        state.append('0') shouldBe false
        state.spelling.any { it.isDigit() } shouldBe false
    }
})
