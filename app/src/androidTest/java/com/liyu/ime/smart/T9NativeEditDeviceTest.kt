// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.liyu.core.RimeApi
import com.liyu.core.RimeMessage
import com.liyu.daemon.RimeDaemon
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator regression: uses real librime and the bundled public dictionary, with synthetic input. */
@RunWith(AndroidJUnit4::class)
class T9NativeEditDeviceTest {
    private fun withEngine(test: suspend RimeApi.() -> Unit) = runBlocking {
        val name = "T9NativeEditDeviceTest"
        val session = RimeDaemon.createSession(name)
        try {
            withTimeout(120_000) { session.runOnReady {
                val previousSchema = selectedSchemaId()
                val previousAscii = getRuntimeOption("ascii_mode")
                try {
                    assertTrue("bundled wanxiang schema must be deployed", selectSchema("wanxiang"))
                    setRuntimeOption("ascii_mode", false)
                    clearComposition()
                    test()
                } finally {
                    clearComposition()
                    selectSchema(previousSchema)
                    setRuntimeOption("ascii_mode", previousAscii)
                }
            } }
        } finally { RimeDaemon.destroySession(name) }
    }

    @Test
    fun selectedPrefixSurvivesAdditionalDigitsAndSyllableLock() = withEngine {
        val state = T9InputState()
        for (digit in "64426") assertTrue(editT9Input(state, T9InputEdit.Append(digit)).accepted)
        val index = getCandidates(0, 100).indexOfFirst { it.text == "你" }
        assertTrue("expected a partial 你 candidate for nihao", index >= 0)
        assertTrue(selectCandidate(index, true))
        val before = editT9Input(state, T9InputEdit.Refresh)
        assertTrue("partial selection should leave input", before.input.isNotEmpty())
        val after = editT9Input(state, T9InputEdit.Append('3'))
        Log.i("T9NativeEditDeviceTest", "partial before=${before.input}/${before.preedit}; after=${after.input}/${after.preedit}")
        assertTrue(after.accepted)
        if (before.preedit.startsWith("你")) assertTrue("confirmed 你 must remain native", after.preedit.startsWith("你"))
        else assertTrue("already committed prefix must not be replayed", !after.input.startsWith("ni"))
        after.choices.firstOrNull { it.spelling == "hao" }?.let { choice ->
            val locked = editT9Input(state, T9InputEdit.Lock(choice))
            assertTrue(locked.accepted)
            if (before.preedit.startsWith("你")) assertTrue(locked.preedit.startsWith("你"))
        }
    }

    @Test
    fun eachRewriteEmitsOnlyItsFinalCandidateState() = withEngine {
        val state = T9InputState()
        editT9Input(state, T9InputEdit.Append('6'))
        var updates = 0
        val received = CompletableDeferred<Unit>()
        val collector = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            messageFlow.collect { if (it is RimeMessage.BulkCandidatesMessage || it is RimeMessage.PagedCandidatesMessage) {
                updates++; received.complete(Unit)
            } }
        }
        try {
            val result = editT9Input(state, T9InputEdit.Append('4'))
            assertTrue(result.accepted)
            assertEquals("ni", result.input)
            withTimeout(5_000) { received.await() }
            assertEquals("no intermediate m/empty/n candidate frames", 1, updates)
        } finally { collector.cancelAndJoin() }
    }

    @Test
    fun emptyBackspaceCompletesBeforeFollowingInput() = withEngine {
        val state = T9InputState()
        editT9Input(state, T9InputEdit.Backspace)
        val result = editT9Input(state, T9InputEdit.Append('6'))
        assertTrue(result.accepted)
        assertEquals("m", result.input)
        assertEquals("m", getRawInput())
    }

    /** 九宫格主路径：连续数字必须累积成一条组合，绝不逐键上屏。 */
    @Test
    fun digitsAccumulateIntoOneComposition() = withEngine {
        val state = T9InputState()
        for (digit in "64426") {
            val step = editT9Input(state, T9InputEdit.Append(digit))
            assertTrue("digit $digit must be accepted", step.accepted)
        }
        assertEquals("nihao", state.spelling)
        assertEquals("nihao", getRawInput())
        assertTrue("single composition must stay open", getRawInput().isNotEmpty())
        // 组合还在：再敲一位应该接在同一串后面，而不是先上屏再开新组合。
        val more = editT9Input(state, T9InputEdit.Append('4'))
        assertTrue(more.accepted)
        assertEquals(6, more.input.count { it in 'a'..'z' })
        assertEquals(more.input, getRawInput())
    }

    /** 单音节改拼：只重写选中的那一节，输入长度与其它音节都不动。 */
    @Test
    fun retargetedSyllableKeepsLengthAndOtherSyllables() = withEngine {
        val state = T9InputState()
        for (digit in "64426") assertTrue(editT9Input(state, T9InputEdit.Append(digit)).accepted)
        assertEquals(listOf("ni", "hao"), state.syllables().map { it.spelling })
        val retarget = editT9Input(state, T9InputEdit.Retarget(1, "gao"))
        assertTrue("engine must accept the rewritten spelling", retarget.accepted)
        // 引擎会去掉多余的音节分隔符，比较时按字母比。
        assertEquals("nigao", retarget.input.replace("'", ""))
        assertEquals(listOf("ni", "gao"), retarget.syllables.map { it.spelling })
        // 撤回改拼：拼回原拼法，而不是删字母。
        val undo = editT9Input(state, T9InputEdit.UndoRetarget)
        assertTrue(undo.accepted)
        assertEquals("nihao", undo.input.replace("'", ""))
        assertEquals(listOf("ni", "hao"), undo.syllables.map { it.spelling })
    }

    /** 拖动改拼：拖到第一节就该改第一节（定位 + 真引擎改写 + 一次退格撤回）。 */
    @Test
    fun dragToFirstSyllableRetargetsNi() = withEngine {
        val state = T9InputState()
        for (digit in "64426") assertTrue(editT9Input(state, T9InputEdit.Append(digit)).accepted)
        val snapshot = editT9Input(state, T9InputEdit.Refresh)
        assertEquals(listOf("ni", "hao"), snapshot.syllables.map { it.spelling })
        // 拼音行 ni'hao 共 5 个字母。手指落在行上第 0 个字母、或按住空格横向拖到最左（比例 0），
        // 两种定位都必须落在第一节 ni。
        assertEquals(0, T9SyllableLocator.syllableAtLetter(snapshot.syllables, 0))
        assertEquals(0, T9SyllableLocator.syllableAtFraction(snapshot.syllables, 0f))
        assertEquals("ni", snapshot.syllables[0].spelling)
        // 给 ni 选同码拼法 mi：只改第一节，长度不变。
        val retarget = editT9Input(state, T9InputEdit.Retarget(0, "mi"))
        assertTrue("engine must accept the rewritten spelling", retarget.accepted)
        assertEquals("mihao", retarget.input.replace("'", ""))
        assertEquals(listOf("mi", "hao"), retarget.syllables.map { it.spelling })
        // 真设备链路：一次退格先撤回改拼，而不是删字母。
        val undo = editT9Input(state, T9InputEdit.UndoRetarget)
        assertTrue(undo.accepted)
        assertEquals("nihao", undo.input.replace("'", ""))
        assertEquals(listOf("ni", "hao"), undo.syllables.map { it.spelling })
    }

    /** 部分选择（先上屏「你」）之后，改拼只作用在剩余那一节。 */
    @Test
    fun retargetWorksOnRemainingSyllableAfterPartialSelection() = withEngine {
        val state = T9InputState()
        for (digit in "64426") assertTrue(editT9Input(state, T9InputEdit.Append(digit)).accepted)
        val index = getCandidates(0, 100).indexOfFirst { it.text == "你" }
        assertTrue("expected a partial 你 candidate", index >= 0)
        assertTrue(selectCandidate(index, true))
        val remaining = editT9Input(state, T9InputEdit.Refresh)
        assertEquals(listOf("426"), remaining.syllables.map { it.digits })
        val retarget = editT9Input(state, T9InputEdit.Retarget(0, "gao"))
        assertTrue(retarget.accepted)
        // 改拼只重写剩下的那一节；已确认的「你」那一段原样留在原生输入串里。
        assertEquals(listOf("gao"), retarget.syllables.map { it.spelling })
        assertEquals("nigao", retarget.input.replace("'", ""))
    }
}
