// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe

/**
 * Guards the tone catalogue against the two ways it can silently shrink:
 * a pack losing its per-role files on disk, and a pack being dropped from the
 * preference table while its files stay behind.
 */
class FeedbackToneCatalogTest : FunSpec({
    test("every advertised pack has all four roles in both phases on disk") {
        val missing = FeedbackTuningProfile.ALL_PACKS.keys.flatMap { pack ->
            listOf("key", "space", "delete", "enter").flatMap { role ->
                listOf("down", "up")
                    .filter { !assetExists("feedback-tones/$pack-$role-$it.wav") }
                    .map { "$pack-$role-$it.wav" }
            }
        }
        missing shouldBe emptyList<String>()
    }

    test("the imported KBSim packs are advertised") {
        FeedbackTuningProfile.ALL_PACKS.keys shouldContainAll listOf(
            "buckling-spring", "alps-blue", "kailh-box-navy", "cream", "alpaca",
            "gateron-black-ink", "gateron-red-ink", "turquoise", "holy-panda",
        )
    }

    test("retired synthesized tones are no longer advertised or bundled") {
        listOf("crisp", "soft", "deep").forEach { tone ->
            FeedbackTuningProfile.TONES.containsKey(tone) shouldBe false
            (tone in FeedbackTuningProfile.ALL_PACKS) shouldBe false
            assetExists("feedback-tones/$tone.wav") shouldBe false
        }
    }

    test("every selectable tone resolves to a file that exists") {
        val unresolved = FeedbackTuningProfile.TONES.keys.filter { tone ->
            when (tone) {
                "system" -> false
                in FeedbackTuningProfile.ALL_PACKS -> !assetExists("feedback-tones/$tone-key-down.wav")
                else -> !assetExists("feedback-tones/$tone.wav")
            }
        }
        unresolved shouldBe emptyList<String>()
    }
})

/** Unit tests run without an Android context, so resolve the asset from the source tree. */
private fun assetExists(relative: String): Boolean =
    listOf(
        "src/main/assets/$relative",
        "app/src/main/assets/$relative",
    ).any { java.io.File(it).isFile }
