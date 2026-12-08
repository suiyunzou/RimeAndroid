// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.liyu.core.RimeApi
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.BuildConfig
import com.osfans.trime.core.CandidateProto
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StrictPinyinEdgeDeviceTest {
    @Test
    fun shortCompatibilityAndExactPhraseKeepNaturalFirstCandidate() = withEngine {
        for ((input, expected) in listOf("nh" to "你好", "nih" to "你好", "fanyide" to "翻译的", EXACT to TARGET)) {
            val candidates = type(input)
            assertEquals("first candidate for $input", expected, candidates.firstOrNull()?.text)
            assertFalse("literal input $input must not show a repair", candidates.any(::isRepair))
        }
    }

    @Test
    fun adjacentAlternativeReachesNativeWithoutChangingTypedLetters() = withEngine {
        val withoutHint = type(TYPO)
        assertNotNull("ordinary candidate for the typo", withoutHint.firstOrNull())
        assertFalse("target repair requires edge evidence", withoutHint.any(::isTargetRepair))

        val withHint = type(TYPO, withBoundaryHint = true)
        assertEquals("the ordinary first candidate must stay ahead of the repair", withoutHint.first(), withHint.firstOrNull())
        val repairIndex = withHint.indexOfFirst(::isTargetRepair)
        assertTrue("offset 7 j→h must produce a marked alternative after the first candidate", repairIndex > 0)
        assertEquals("repair search must preserve actual keys", TYPO, getRawInput())

        processPinyinLetters("n")
        assertEquals(TYPO + "n", getRawInput())
        processKey(0xff08)
        assertEquals(TYPO, getRawInput())
        assertFalse("backspace must invalidate earlier evidence before refreshing candidates",
            getCandidates(0, 16).any(::isTargetRepair))

        val afterClear = type(TYPO)
        assertFalse("edge evidence must not enter a new composition", afterClear.any(::isTargetRepair))
    }

    private suspend fun RimeApi.type(input: String, withBoundaryHint: Boolean = false): Array<CandidateProto> {
        clearComposition()
        assertEquals("", getRawInput())
        for ((index, letter) in input.withIndex()) {
            if (withBoundaryHint && index == 6) {
                assertEquals('j', letter)
                processPinyinLetterWithEdge(letter, 'h')
            } else {
                processPinyinLetters(letter.toString())
            }
            assertEquals("raw input after letter ${index + 1}", input.take(index + 1), getRawInput())
        }
        return getCandidates(0, 16)
    }

    private fun isRepair(candidate: CandidateProto): Boolean = candidate.comment.startsWith(CORRECTION_MARKER)

    private fun isTargetRepair(candidate: CandidateProto): Boolean =
        candidate.text == TARGET && candidate.comment.startsWith("$CORRECTION_MARKER$TYPO|")

    private fun withEngine(test: suspend RimeApi.() -> Unit) = runBlocking<Unit> {
        assertTrue("use an isolated debug build", BuildConfig.DEBUG)
        assertFalse("use a non-sensitive test editor", OfflinePrivacyPolicy.sensitiveEditor)
        val preferences = AppPrefs.defaultInstance().profile.dataStorageMode
        val previousStorage = preferences.getValue()
        val name = StrictPinyinEdgeDeviceTest::class.java.simpleName
        preferences.setValue(DataStorageMode.APP_STORAGE)
        try {
            val session = RimeDaemon.createSession(name)
            withTimeout(180_000) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) delay(50)
                    val previousSchema = selectedSchemaId()
                    val testOptions = mapOf(
                        "ascii_mode" to false,
                        "traditionalization" to false,
                        "emoji" to false,
                        "smart_correction" to true,
                        "smart_sensitive_input" to false,
                        "strict_local_repair_disabled" to false,
                    )
                    val previousOptions = testOptions.keys.associateWith { getRuntimeOption(it) }
                    try {
                        assertTrue("the strict prototype's wanxiang schema must be deployed", selectSchema("wanxiang"))
                        for ((option, value) in testOptions) setRuntimeOption(option, value)
                        test()
                    } finally {
                        clearComposition()
                        selectSchema(previousSchema)
                        for ((option, value) in previousOptions) setRuntimeOption(option, value)
                    }
                }
            }
        } finally {
            RimeDaemon.destroySession(name)
            preferences.setValue(previousStorage)
        }
    }

    private companion object {
        const val EXACT = "daonizhelimaiyige"
        const val TYPO = "daonizjelimaiyige"
        const val TARGET = "到你这里买一个"
        const val CORRECTION_MARKER = "\u2063local:correction|"
    }
}
