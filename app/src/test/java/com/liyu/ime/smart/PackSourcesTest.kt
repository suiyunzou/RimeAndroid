// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class PackSourcesTest : FunSpec({
    test("official manifest is the only default source") {
        PackSources.candidates(null) shouldBe listOf(PackSources.OFFICIAL)
        PackSources.candidates("") shouldBe listOf(PackSources.OFFICIAL)
        PackSources.candidates("   ") shouldBe listOf(PackSources.OFFICIAL)
    }

    test("a custom https manifest is tried before the official one") {
        val custom = "https://example.com/my/manifest.json"
        PackSources.candidates(custom) shouldBe listOf(custom, PackSources.OFFICIAL)
    }

    test("the official manifest is not listed twice") {
        PackSources.candidates(PackSources.OFFICIAL) shouldBe listOf(PackSources.OFFICIAL)
    }

    test("only https manifest urls are accepted") {
        PackSources.normalize("http://example.com/manifest.json") shouldBe null
        PackSources.normalize("ftp://example.com/manifest.json") shouldBe null
        PackSources.normalize("file:///sdcard/manifest.json") shouldBe null
        PackSources.normalize("example.com/manifest.json") shouldBe null
        PackSources.normalize("https:///manifest.json") shouldBe null
        PackSources.normalize("https://example.com") shouldBe "https://example.com"
        PackSources.normalize(" https://example.com/m.json ") shouldBe "https://example.com/m.json"
    }

    test("credentials and embedded whitespace are rejected") {
        PackSources.normalize("https://user:" + "pw@example.com/m.json") shouldBe null
        PackSources.normalize("https://example.com/m anifest.json") shouldBe null
        PackSources.normalize("https://example.com/m.json\n") shouldBe "https://example.com/m.json"
    }

    test("an over-long url is rejected instead of truncated") {
        val long = "https://example.com/" + "a".repeat(PackSources.MAX_URL)
        PackSources.normalize(long) shouldBe null
    }

    test("clearing the custom source restores the official default") {
        PackSources.normalize(null) shouldBe ""
        PackSources.candidates(PackSources.normalize(null)) shouldBe listOf(PackSources.OFFICIAL)
    }
})
