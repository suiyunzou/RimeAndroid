// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class CorrectionContextAppSwitchTest : FunSpec({
    test("first valid package establishes the baseline without reset") {
        val tracker = CorrectionContextAppSwitch()

        tracker.observe(null) shouldBe false
        tracker.observe("com.example.first") shouldBe false
        tracker.observe("com.example.first") shouldBe false
    }

    test("only a different valid package requests one reset") {
        val tracker = CorrectionContextAppSwitch()

        tracker.observe("com.example.first") shouldBe false
        tracker.observe("com.example.second") shouldBe true
        tracker.observe("com.example.second") shouldBe false
        tracker.observe("com.example.first") shouldBe true
    }

    test("blank and malformed names leave the previous baseline intact") {
        val tracker = CorrectionContextAppSwitch()

        tracker.observe("com.example.first") shouldBe false
        tracker.observe(null) shouldBe false
        tracker.observe("") shouldBe false
        tracker.observe("   ") shouldBe false
        tracker.observe(ExplodingPackageName()) shouldBe false
        tracker.observe("com.example.first") shouldBe false
        tracker.observe("com.example.second") shouldBe true
    }
})

private class ExplodingPackageName : CharSequence {
    override val length: Int
        get() = error("malformed package name")

    override fun get(index: Int): Char =
        error("malformed package name")

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        error("malformed package name")

    override fun toString(): String =
        error("malformed package name")
}
