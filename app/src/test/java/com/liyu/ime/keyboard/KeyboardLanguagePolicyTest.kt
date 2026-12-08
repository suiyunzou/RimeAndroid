package com.liyu.ime.keyboard

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class KeyboardLanguagePolicyTest : FunSpec({
    test("reference pages retain one language within the same editor") {
        KeyboardLanguagePolicy.preservePageLanguage(true, false, "number", "default", false, true) shouldBe true
        KeyboardLanguagePolicy.preservePageLanguage(true, false, "default", "qwerty", false, true) shouldBe true
        KeyboardLanguagePolicy.preservePageLanguage(true, false, "default", "number", false, true) shouldBe true
    }

    test("editor transitions retain the existing restoration path") {
        KeyboardLanguagePolicy.preservePageLanguage(true, false, "number", "default", false, false) shouldBe false
        KeyboardLanguagePolicy.preservePageLanguage(true, true, "number", "default", false, true) shouldBe false
        KeyboardLanguagePolicy.preservePageLanguage(true, true, "default", "number", false, true) shouldBe false
    }

    test("explicit reset custom pages and other themes keep their own policy") {
        KeyboardLanguagePolicy.preservePageLanguage(true, false, "number", "default", true, true) shouldBe false
        KeyboardLanguagePolicy.preservePageLanguage(true, false, "settings", "default", false, true) shouldBe false
        KeyboardLanguagePolicy.preservePageLanguage(false, false, "number", "default", false, true) shouldBe false
        KeyboardLanguagePolicy.preservePageLanguage(true, false, "default", "number", true, false) shouldBe true
    }
})
