// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class InputPagePlanTest : FunSpec({
    test("the full keyboard lists the five reference rows in order") {
        InputPagePlan.rows("qwerty", correction = false) shouldBe listOf(
            InputPageRow.CORRECTION,
            InputPageRow.SENTENCE,
            InputPageRow.FUZZY,
            InputPageRow.GLIDE,
            InputPageRow.PINYIN_CURSOR,
        )
    }

    test("correction styles only appear while 拼音纠错 is on") {
        InputPagePlan.rows("qwerty", correction = true) shouldBe listOf(
            InputPageRow.CORRECTION,
            InputPageRow.CORRECTION_STYLES,
            InputPageRow.SENTENCE,
            InputPageRow.FUZZY,
            InputPageRow.GLIDE,
            InputPageRow.PINYIN_CURSOR,
        )
    }

    test("the nine-key keyboard only lists fuzzy pinyin and the pinyin cursor") {
        for (correction in listOf(true, false)) {
            InputPagePlan.rows("t9", correction) shouldBe
                listOf(InputPageRow.FUZZY, InputPageRow.PINYIN_CURSOR)
        }
    }

    test("only 整句候选 and 滑行输入 carry the sprout") {
        InputPageRow.entries.filter { it.advanced } shouldBe
            listOf(InputPageRow.SENTENCE, InputPageRow.GLIDE)
    }
})
