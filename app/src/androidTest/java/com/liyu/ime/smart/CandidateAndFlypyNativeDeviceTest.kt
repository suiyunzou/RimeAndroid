// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.core.CandidateContext
import com.liyu.core.CandidateSelection
import com.liyu.core.RimeApi
import com.liyu.core.RimeMessage
import com.liyu.daemon.RimeDaemon
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.core.InlinePreeditMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real librime checks against bundled resources; all input and log text is synthetic.
 * Enable Xiaohe through its settings page first, including its first-use deployment.
 */
@RunWith(AndroidJUnit4::class)
class CandidateAndFlypyNativeDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withEngine(schema: String, test: suspend RimeApi.() -> Unit) = runBlocking {
        val name = "CandidateAndFlypyNativeDeviceTest"
        val session = RimeDaemon.createSession(name)
        val inline = AppPrefs.defaultInstance().general.inlinePreeditMode
        val previousInline = inline.getValue()
        val flypy = context.getSharedPreferences("flypy", Context.MODE_PRIVATE)
        val hadFullPinyin = flypy.contains("full_pinyin")
        val previousFullPinyin = flypy.getBoolean("full_pinyin", true)
        try {
            inline.setValue(InlinePreeditMode.DISABLE)
            withTimeout(120_000) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) delay(50)
                    val previousSchema = selectedSchemaId()
                    assertTrue("bundled $schema schema must be deployed", selectSchema(schema))
                    val previousAscii = getRuntimeOption("ascii_mode")
                    val previousEmoji = getRuntimeOption("emoji")
                    try {
                        setRuntimeOption("ascii_mode", false)
                        setRuntimeOption("emoji", true)
                        clearComposition()
                        test()
                    } finally {
                        clearComposition()
                        setRuntimeOption("emoji", previousEmoji)
                        setRuntimeOption("ascii_mode", previousAscii)
                        selectSchema(previousSchema)
                    }
                }
            }
        } finally {
            inline.setValue(previousInline)
            flypy.edit().apply {
                if (hadFullPinyin) putBoolean("full_pinyin", previousFullPinyin)
                else remove("full_pinyin")
            }.commit()
            RimeDaemon.destroySession(name)
        }
    }

    private suspend fun RimeApi.assertEmojiCommit(expected: String, codes: List<String>) {
        var selection: CandidateSelection? = null
        var matchedCode = ""
        for (code in codes) {
            clearComposition()
            assertTrue("synthetic sequence must be handled: $code", simulateKeySequence(code))
            val candidates = getCandidates(0, 200)
            val index = candidates.indexOfFirst { it.text == expected }
            Log.i(TAG, "emoji probe=$code count=${candidates.size} target=${points(expected)} index=$index")
            if (index >= 0) {
                matchedCode = code
                selection = CandidateSelection(index, candidates[index].text, CandidateContext(compositionCached, schemaCached.schemaId))
                break
            }
        }
        assumeTrue("no real ${points(expected)} candidate in ${codes.joinToString()}; no synthetic candidate substituted", selection != null)
        val visible = requireNotNull(selection)

        val committed = CompletableDeferred<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            messageFlow.collect { message ->
                if (message is RimeMessage.CommitTextMessage) {
                    message.data.text?.takeIf { it.isNotEmpty() }?.let { committed.complete(it) }
                }
            }
        }
        try {
            val rawBefore = getRawInput()
            assertFalse("a snapshot missing VS16 must not select the native candidate", selectCandidateIfCurrent(visible.copy(text = expected.replace("\uFE0F", ""))))
            assertFalse("rejected snapshot must not emit a commit", committed.isCompleted)
            assertEquals(rawBefore, getRawInput())
            assertTrue("the exact displayed snapshot must select", selectCandidateIfCurrent(visible))
            val actual = withTimeout(5_000) { committed.await() }
            assertEquals("the entire displayed sequence must be committed", expected, actual)
            assertArrayEquals(expected.codePoints().toArray(), actual.codePoints().toArray())
            assertEquals("the whole emoji phrase must be consumed", "", getRawInput())
            Log.i(TAG, "emoji committed code=$matchedCode expected=${points(expected)} actual=${points(actual)}")
        } finally {
            collector.cancelAndJoin()
        }

        setRuntimeOption("emoji", false)
        clearComposition()
        assertTrue(simulateKeySequence(matchedCode))
        assertFalse("emoji off must remove this exact native emoji candidate", getCandidates(0, 200).any { it.text == expected })
    }

    @Test
    fun protectedCapitalsStayInOneNativeComposition() = withEngine("wanxiang") {
        val initialScript = getRuntimeOption("traditionalization")
        val commits = mutableListOf<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            messageFlow.collect { message ->
                if (message is RimeMessage.CommitTextMessage) {
                    message.data.text?.takeIf { it.isNotEmpty() }?.let(commits::add)
                }
            }
        }
        try {
            setRuntimeOption("traditionalization", false)
            assertTrue(simulateKeySequence("nihao"))
            assertEquals("nihao", getRawInput())
            for (letter in "ABC") assertTrue("protected key $letter", processVerbatimLetter(letter))
            assertEquals("nihaoABC", getRawInput())
            assertEquals("你好ABC", getCandidates(0, 1).single().text)
            assertTrue(simulateKeySequence("shijie"))
            assertEquals("nihaoABCshijie", getRawInput())
            assertEquals("你好ABC世界", getCandidates(0, 1).single().text)
            assertTrue(commits.isEmpty())
            assertTrue(processKey(' '.code))
            assertEquals(listOf("你好ABC世界"), commits)
            assertEquals("", getRawInput())

            assertTrue(processVerbatimLetter('Z'))
            assertTrue(simulateKeySequence("nihao"))
            assertTrue(processVerbatimLetter('Q'))
            assertEquals("ZnihaoQ", getRawInput())
            assertEquals("Z你好Q", getCandidates(0, 1).single().text)
            val backspace = 0xff08
            assertTrue(processKey(backspace))
            assertEquals("Znihao", getRawInput())
            moveCursorPos(1)
            assertTrue(processKey(backspace))
            assertEquals("nihao", getRawInput())
            moveCursorPos(5)
            assertEquals("你好", getCandidates(0, 1).single().text)
            assertEquals(listOf("你好ABC世界"), commits)

            clearComposition()
            assertTrue(simulateKeySequence("yingwen"))
            assertTrue(processVerbatimLetter('X'))
            assertTrue(simulateKeySequence("yingwen"))
            assertTrue("only the reserved position replaces 英文",
                getCandidates(0, 5).any { it.text == "英文X英文" })

            clearComposition()
            assertTrue(simulateKeySequence("qiehuan"))
            for (letter in "ENG") assertTrue(processVerbatimLetter(letter))
            assertTrue(simulateKeySequence("ban"))
            assertEquals("切换ENG版", getCandidates(0, 1).single().text)
            Log.i(TAG, "mixed native spelling=nihao~shijie commit=${commits.single()} twoSpans=Z你好Q model=切换ENG版")
        } finally {
            collector.cancelAndJoin()
            clearComposition()
            setRuntimeOption("traditionalization", initialScript)
        }
    }

    @Test
    fun scriptSwitchRefreshesTheOpenCandidateWithoutAnotherKey() = withEngine("wanxiang") {
        val initialScript = getRuntimeOption("traditionalization")
        try {
            setRuntimeOption("traditionalization", false)
            assertTrue(simulateKeySequence("zhongguo"))
            assertEquals("中国", getCandidates(0, 1).single().text)
            setRuntimeOption("traditionalization", true)
            assertEquals("zhongguo", getRawInput())
            assertEquals("中國", getCandidates(0, 1).single().text)
            assertEquals("繁", SpaceKeyLabel.script())
            setRuntimeOption("traditionalization", false)
            assertEquals("中国", getCandidates(0, 1).single().text)
            assertEquals("简", SpaceKeyLabel.script())
            Log.i(TAG, "script candidate 中国 -> 中國 -> 中国 with raw zhongguo")
        } finally {
            clearComposition()
            setRuntimeOption("traditionalization", initialScript)
        }
    }

    @Test
    fun maleRaisedHandSnapshotCommitsCompleteUnicode() = withEngine("wanxiang") {
        assertEmojiCommit("🙋‍♂️", listOf("wozhidao", "nanshengjushou", "jushou"))
    }

    @Test
    fun femaleRaisedHandSnapshotCommitsCompleteUnicode() = withEngine("wanxiang") {
        assertEmojiCommit("🙋‍♀️", listOf("nushengjushou", "jushou", "wozhidao"))
    }

    @Test
    fun pagedSnapshotRejectsPreviousPageAndCommitsTheBoundRow() = withEngine("wanxiang") {
        var latestPage: RimeMessage.PagedCandidatesMessage? = null
        val originalPaging = CompletableDeferred<Boolean>()
        val committed = CompletableDeferred<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            messageFlow.collect { message ->
                when (message) {
                    is RimeMessage.PagedCandidatesMessage -> {
                        latestPage = message
                        originalPaging.complete(true)
                    }
                    is RimeMessage.BulkCandidatesMessage -> originalPaging.complete(false)
                    is RimeMessage.CommitTextMessage -> message.data.text?.takeIf { it.isNotEmpty() }
                        ?.let { committed.complete(it) }
                    else -> Unit
                }
            }
        }
        var previousPaging = false
        try {
            moveCursorPos(0)
            previousPaging = withTimeout(5_000) { originalPaging.await() }
            setCandidatePagingMode(true)
            assertTrue(simulateKeySequence("hao"))
            val first = requireNotNull(latestPage)
            assertTrue("synthetic hao must have another candidate page", first.data.hasNextPage)
            val old = CandidateSelection(0, first.data.candidates[0].text, requireNotNull(first.context), first.data)
            assertTrue(changeCandidatePage(false))
            val second = requireNotNull(latestPage)
            assertTrue(second.data.hasPrevPage)
            assertFalse("previous page tap must not choose the same local index on this page", selectCandidateIfCurrent(old))
            assertFalse("previous page menu must not forget a word from this page", deleteCandidateIfCurrent(old))
            assertFalse(committed.isCompleted)
            val visible = CandidateSelection(0, second.data.candidates[0].text, requireNotNull(second.context), second.data)
            assertFalse("a current context does not authorize a different page snapshot", selectCandidateIfCurrent(visible.copy(page = first.data)))
            assertTrue(selectCandidateIfCurrent(visible))
            assertEquals(visible.text, withTimeout(5_000) { committed.await() })
            assertEquals("", getRawInput())
            Log.i(TAG, "paged old=${points(old.text)} committed=${points(visible.text)} localIndex=0")
        } finally {
            setCandidatePagingMode(previousPaging)
            collector.cancelAndJoin()
        }
    }

    @Test
    fun flypyFullPinyinTapsMapToRawEncodingIncludingUtf8() = withEngine(FlypyLayout.SCHEMA_ID) {
        FlypyPrefs(context).fullPinyin = true
        val cases = listOf(
            Triple("nihc", "ni'hao", listOf(0 to 0, 1 to 1, 2 to 2, 3 to 2, 4 to 3, 5 to 3, 6 to 4)),
            Triple("nver", "nü'er", listOf(0 to 0, 1 to 1, 3 to 2, 4 to 2, 5 to 3, 6 to 4)),
        )
        for ((code, display, carets) in cases) {
            clearComposition()
            assertTrue(simulateKeySequence(code))
            for ((displayByteCaret, expectedRawCaret) in carets) {
                moveCursorPos(code.length)
                val actualDisplay = compositionCached.preedit.orEmpty().replace(' ', '\'').replace('’', '\'')
                assertEquals("native full-pinyin projection for $code", display, actualDisplay)
                movePreeditCursorPos(displayByteCaret)
                assertEquals("$display byte caret $displayByteCaret", expectedRawCaret, getRawCaret())
                assertEquals("cursor movement must preserve encoded input", code, getRawInput())
            }
            Log.i(TAG, "flypy full=$display raw=$code checked=${carets.size}")
        }
    }

    @Test
    fun flypyEncodedDisplayTapsKeepRawPositions() = withEngine(FlypyLayout.SCHEMA_ID) {
        FlypyPrefs(context).fullPinyin = false
        val code = "nihc"
        assertTrue(simulateKeySequence(code))
        for (position in 0..code.length) {
            moveCursorPos(code.length)
            assertEquals("encoded display must show the actual native input", code, compositionCached.preedit)
            movePreeditCursorPos(position)
            assertEquals("encoded caret $position", position, getRawCaret())
            assertEquals(code, getRawInput())
        }
        Log.i(TAG, "flypy encoded=$code checked=${code.length + 1}")
    }

    private fun points(text: String) = text.codePoints().toArray().joinToString(" ") { "U+%04X".format(it) }

    companion object { private const val TAG = "EmojiFlypyNativeTest" }
}
