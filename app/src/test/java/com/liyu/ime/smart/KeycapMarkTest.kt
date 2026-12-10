// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.data.theme.ThemeTestSupport
import com.liyu.data.theme.model.KeyActionToken
import com.liyu.data.theme.model.orAbsent
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 键面角标与拨动提交必须同源（文档原则「角标显示什么就提交什么」）。
 *
 * 回归的是这条用户报告：设置里把 26 键某个字母的角标配成中文标点（`x` → `、`），
 * 键面却还画着英文半角形式，只有按下去上屏的才是中文。根因是显示与提交各读一处——
 * 显示读主题 `label_symbol`，提交读自定义绑定 / 主题 `swipe_*` 的 `commit`。
 * 现在两者都走 [KeycapMark.resolve]。
 */
class KeycapMarkTest : FunSpec({
    test("配置的中文角标就是键面 label，压过主题的半角值") {
        KeycapMark.resolve(binding = "text:、", committedText = ".", themeMark = ".") shouldBe "、"
        KeycapMark.resolve(binding = "text:，", committedText = null, themeMark = "/") shouldBe "，"
        KeycapMark.resolve(binding = "text:？", committedText = "?", themeMark = "?") shouldBe "？"
    }

    test("没有配置时回退主题半角值") {
        KeycapMark.resolve(binding = null, committedText = null, themeMark = "/") shouldBe "/"
        KeycapMark.resolve(binding = null, committedText = "", themeMark = "EN") shouldBe "EN"
        KeycapMark.resolve(binding = null, committedText = null, themeMark = "") shouldBe ""
    }

    test("主题把角标与提交写成两种标点时，键面跟提交走") {
        // 自定义还是主题数据造成的不一致，键面都不能承诺它不提交的字：
        // 这条拨动上屏 `、`，键面就必须画 `、`，不能画主题的 `/`。
        KeycapMark.resolve(binding = null, committedText = "、", themeMark = "/") shouldBe "、"
        KeycapMark.resolve(binding = null, committedText = "。", themeMark = ".") shouldBe "。"
    }

    test("动作类绑定与「不输入」都不退回主题") {
        KeycapMark.resolve(binding = "action:cut", committedText = null, themeMark = "@") shouldBe "剪切"
        // `text:` 空内容是「不输入」：键面留空，不能显示主题角标去骗人。
        KeycapMark.resolve(binding = "text:", committedText = "@", themeMark = "@") shouldBe ""
    }

    test("拨动不提交字符时保留主题角标（Shift 的 EN）") {
        // Shift 的 swipe_down 是 Mode_switch（切中英），没有字符提交，键面继续显示 EN。
        val shiftFlick = KeycapMark.flickCommitText(FlickDirection.DOWN, upAction = null, downAction = null)
        shiftFlick shouldBe null
        KeycapMark.resolve(binding = null, committedText = shiftFlick, themeMark = "EN") shouldBe "EN"
    }

    test("拨动文字的解析与实机 smartFlick 同一条规则") {
        KeycapMark.flickCommitText(FlickDirection.DOWN, upAction = "、", downAction = ".") shouldBe "."
        KeycapMark.flickCommitText(FlickDirection.UP, upAction = "、", downAction = ".") shouldBe "、"
        // 上拨没有自己的映射时沿用下拨，和 KeyView.smartFlick 的 `?: SWIPE_DOWN` 一致。
        KeycapMark.flickCommitText(FlickDirection.UP, upAction = null, downAction = ".") shouldBe "."
        // 方向关闭：不拨，也就没有要显示的东西。
        KeycapMark.flickCommitText(FlickDirection.OFF, upAction = "、", downAction = ".") shouldBe null
        // 动作类与显式空提交都没有字符。
        KeycapMark.flickCommitText(FlickDirection.DOWN, upAction = null, downAction = null) shouldBe null
        KeycapMark.flickCommitText(FlickDirection.DOWN, upAction = null, downAction = "") shouldBe null
    }

    test("随包主题上新的取值口径与旧行为逐键一致") {
        // 随包主题每个键的 label_symbol 都与拨动提交一致（ShippedKeycapMarksTest 锁定），
        // 所以本次改动不会让任何一个已有键帽变样；这条判据防止以后改坏。
        val theme = ThemeTestSupport.decodeThemeFile("src/main/assets/shared/liyu-reference.trime.yaml")
        fun committed(token: KeyActionToken?): String = when (val present = token.orAbsent) {
            null -> ""
            is KeyActionToken.Inline -> present.commit ?: ""
            is KeyActionToken.Plain -> theme.presetKeys[present.token]?.commit ?: ""
        }
        for (name in listOf("default", "qwerty", "number")) {
            val keyboard = theme.presetKeyboards.getValue(name)
            for (key in keyboard.keys) {
                val where = "$name/${key.labelSymbol}"
                withClue("$where 角标不应因为同源解析而改变") {
                    KeycapMark.resolve(null, committed(key.swipeDown), key.labelSymbol) shouldBe key.labelSymbol
                }
            }
        }
    }
})
