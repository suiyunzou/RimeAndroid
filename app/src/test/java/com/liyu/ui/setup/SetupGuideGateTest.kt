// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ui.setup

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * When the first-run guide is allowed to open itself.
 *
 * 只由「本应用还不是系统默认输入法」决定，同一进程最多弹一次：默认本来就是我们时，冷启动
 * 直接进主界面；「首次设置没做完」不再单独拉起向导（数据位置仍可在「配置」页改）。
 */
class SetupGuideGateTest : FunSpec({
    test("the guide stays closed while this app is the default input method") {
        SetupPage.shouldPrompt(wrongIme = false, shown = false) shouldBe false
        SetupPage.shouldPrompt(wrongIme = false, shown = true) shouldBe false
    }

    test("another keyboard at cold start opens the guide once per process") {
        SetupPage.shouldPrompt(wrongIme = true, shown = false) shouldBe true
        // ... but only once per process.
        SetupPage.shouldPrompt(wrongIme = true, shown = true) shouldBe false
    }

    test("the guide keeps two pages") {
        SetupPage.entries.map { it.name } shouldBe listOf("Select", "Mode")
    }

    test("handing over skips the steps that are already settled") {
        // The input method is already current, so the guide hands over to the storage page.
        SetupPage.firstUndoneAfter(0, listOf(true, false)) shouldBe SetupPage.Mode
        // Storage is settled too, so there is nothing left to hand over to.
        SetupPage.firstUndoneAfter(0, listOf(false, true)) shouldBe null
    }

    test("handing over never moves backwards or off the guide") {
        SetupPage.firstUndoneAfter(SetupPage.entries.lastIndex, listOf(false, false)) shouldBe null
        SetupPage.firstUndoneAfter(0, listOf(true, true)) shouldBe null
    }
})
