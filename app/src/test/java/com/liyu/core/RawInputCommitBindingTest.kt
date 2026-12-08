package com.liyu.core

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class RawInputCommitBindingTest : FunSpec({
    test("stock express Return uses native raw commit") {
        RawInputCommitBinding.resolve(listOf("speller", "express_editor"), null, emptyList()) shouldBe 0xff0d
        RawInputCommitBinding.resolve(listOf("express_editor"), "commit_raw_input", listOf("Control+Return", "KP_Enter")) shouldBe 0xff0d
    }

    test("custom Return and other editor types are not treated as raw commit") {
        RawInputCommitBinding.resolve(listOf("fluid_editor"), "commit_raw_input", emptyList()) shouldBe null
        RawInputCommitBinding.resolve(listOf("express_editor"), "commit_composition", emptyList()) shouldBe null
        RawInputCommitBinding.resolve(listOf("express_editor"), null, listOf(" Return ")) shouldBe null
        RawInputCommitBinding.resolve(emptyList(), null, emptyList()) shouldBe null
    }
})
