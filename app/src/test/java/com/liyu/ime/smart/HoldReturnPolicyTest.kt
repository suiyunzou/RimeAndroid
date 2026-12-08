// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** 「长按回车换行」的接管判定：只有开关开、键是回车、且主题没配长按动作时才接管。 */
class HoldReturnPolicyTest : FunSpec({
    test("默认配置下回车由换行接管") {
        HoldReturnPolicy.takesOver(
            holdReturnEnabled = true,
            smartFeaturesEnabled = true,
            isReturnKey = true,
            hasThemeLongPress = false,
        ) shouldBe true
    }

    test("开关关掉后回车回到原样") {
        HoldReturnPolicy.takesOver(true, true, true, false) shouldBe true
        HoldReturnPolicy.takesOver(false, true, true, false) shouldBe false
    }

    test("非回车键不受影响") {
        HoldReturnPolicy.takesOver(true, true, isReturnKey = false, hasThemeLongPress = false) shouldBe false
    }

    test("主题给回车配了长按动作时让给主题") {
        HoldReturnPolicy.takesOver(true, true, true, hasThemeLongPress = true) shouldBe false
    }

    test("智能键盘特性关闭时不接管") {
        HoldReturnPolicy.takesOver(true, smartFeaturesEnabled = false, isReturnKey = true, hasThemeLongPress = false) shouldBe false
    }
})
