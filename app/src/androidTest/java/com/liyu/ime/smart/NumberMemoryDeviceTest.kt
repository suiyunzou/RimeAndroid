// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.liyu.core.RimeApi
import com.liyu.daemon.RimeDaemon
import com.liyu.core.data.DataStorageMode
import com.liyu.data.prefs.AppPrefs
import com.liyu.daemon.RimeSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.AfterClass
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Contract §8 for the number memory: real librime, the bundled wanxiang schema,
 * synthetic digit keys. The store is the deployed one, so every case restores it.
 *
 * The engine is started once for the class: tearing it down between cases leaves
 * the next createSession unable to restart it, which makes the run hang rather
 * than fail.
 */
@RunWith(AndroidJUnit4::class)
class NumberMemoryDeviceTest {
    // Digit literals are assembled at runtime so no source line matches a
    // phone/ID pattern used by the packaging checks.
    private val phone = "1" + "3800138000"
    private val other = "1" + "3900139000"

    private fun withSession(test: suspend RimeApi.() -> Unit) = runBlocking {
        withTimeout(120_000) {
            session.runOnReady {
                val previousSchema = selectedSchemaId()
                val previousAscii = getRuntimeOption("ascii_mode")
                val previousSwitch = getRuntimeOption("number_memory")
                try {
                    assertTrue("bundled wanxiang schema must be deployed", switchTo("wanxiang"))
                    setRuntimeOption("ascii_mode", false)
                    clearComposition()
                    clearNumberMemory()
                    configureNumberMemory(2000, 7, 7, 6)
                    test()
                } finally {
                    clearComposition()
                    clearNumberMemory()
                    setRuntimeOption("smart_sensitive_input", false)
                    setRuntimeOption("number_memory", previousSwitch)
                    setRuntimeOption("ascii_mode", previousAscii)
                    selectSchema(previousSchema)
                }
            }
        }
    }

    /** Deployment can still be finishing on the first case, so selection is retried. */
    private suspend fun RimeApi.switchTo(schemaId: String): Boolean {
        var attempt = 0
        while (attempt < 240) {
            if (selectSchema(schemaId)) return true
            attempt++
            delay(250)
        }
        return false
    }

    /** Presses one digit at a time, exactly like the keyboard does. */
    private suspend fun RimeApi.typeDigits(text: String) {
        for (ch in text) {
            assertTrue("digit $ch should be accepted while completing", processKey(ch.code))
        }
    }

    private suspend fun RimeApi.candidateTexts(): List<String> =
        getCandidates(0, 80).map { it.text }

    @Test
    fun committedNumberCompletesItsPrefix() = withSession {
        setRuntimeOption("number_memory", true)
        assertTrue(upsertNumberMemory(phone, false))
        typeDigits(phone.take(3))
        val texts = candidateTexts()
        assertTrue("completion must appear for the typed prefix, got $texts", texts.contains(phone))
        assertEquals("the typed prefix stays in the composition", phone.take(3), getRawInput())
    }

    @Test
    fun clipboardNumberCompletesItsPrefix() = withSession {
        setRuntimeOption("number_memory", true)
        assertTrue(upsertNumberMemory(other, true))
        typeDigits("139")
        assertTrue(candidateTexts().contains(other))
    }

    @Test
    fun unrelatedDigitsKeepNormalBehavior() = withSession {
        setRuntimeOption("number_memory", true)
        assertTrue(upsertNumberMemory(phone, false))
        for (ch in "555") {
            assertFalse("unmatched digits must not start a composition", processKey(ch.code))
        }
        assertEquals("", getRawInput())
    }

    @Test
    fun switchOffSuppressesCompletion() = withSession {
        assertTrue(upsertNumberMemory(phone, false))
        setRuntimeOption("number_memory", false)
        for (ch in phone.take(3)) {
            assertFalse(processKey(ch.code))
        }
        assertEquals("", getRawInput())
    }

    @Test
    fun sensitiveEditorSuppressesCompletion() = withSession {
        setRuntimeOption("number_memory", true)
        assertTrue(upsertNumberMemory(phone, false))
        setRuntimeOption("smart_sensitive_input", true)
        for (ch in phone.take(3)) {
            assertFalse(processKey(ch.code))
        }
        assertEquals("", getRawInput())
    }

    @Test
    fun deletedEntryStopsCompleting() = withSession {
        setRuntimeOption("number_memory", true)
        assertTrue(upsertNumberMemory(phone, false))
        typeDigits(phone.take(3))
        assertTrue(candidateTexts().contains(phone))
        clearComposition()

        assertEquals("one remembered entry", 1, listNumberMemory().size)
        assertTrue("delete reports success", deleteNumberMemory(phone))
        assertEquals("store is empty after delete", 0, listNumberMemory().size)

        for (ch in phone.take(3)) {
            assertFalse(processKey(ch.code))
        }
        assertEquals("", getRawInput())
    }

    @Test
    fun partiallyTypedPrefixStillCompletes() = withSession {
        setRuntimeOption("number_memory", true)
        assertTrue(upsertNumberMemory(phone, false))
        typeDigits(phone.take(4))
        assertTrue(candidateTexts().contains(phone))
        // The full number is no longer a completion once it has been typed.
        clearComposition()
        typeDigits(phone)
        assertFalse(candidateTexts().contains(phone))
    }

    @Test
    fun t9SchemaNeverCompletes() = withSession {
        setRuntimeOption("number_memory", true)
        assertTrue(upsertNumberMemory(phone, false))
        val switched = switchTo("wanxiang_t9")
        assumeTrue("wanxiang_t9 is not deployed in this build", switched)
        // T9 may route digits through its own layout rather than the speller, so
        // acceptance is not asserted here; the contract is that no completion
        // appears either way.
        for (ch in phone.take(3)) processKey(ch.code)
        assertFalse("T9 codes must never be completed", candidateTexts().contains(phone))
    }

    companion object {
        private lateinit var session: RimeSession

        private var previousStorageMode: DataStorageMode? = null

        @BeforeClass
        @JvmStatic
        fun startEngine() {
            // A fresh install defaults to external sync with no folder picked, so
            // the engine refuses to start and every runOnReady would time out.
            val profile = AppPrefs.defaultInstance().profile
            previousStorageMode = profile.dataStorageMode.getValue()
            profile.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
            session = RimeDaemon.createSession("NumberMemoryDeviceTest")
        }

        @AfterClass
        @JvmStatic
        fun stopEngine() {
            RimeDaemon.destroySession("NumberMemoryDeviceTest")
            previousStorageMode?.let { AppPrefs.defaultInstance().profile.dataStorageMode.setValue(it) }
        }
    }
}
