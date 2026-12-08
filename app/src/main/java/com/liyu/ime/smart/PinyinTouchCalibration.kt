// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.core.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Local profiles plus the single active calibration editor in this app process. */
internal object PinyinTouchCalibration {
    private const val ROW_COUNT = 3
    private const val STORE_VERSION = 1
    private const val MAX_PROFILES = 12
    private const val OPTION_PREFIX = "com.liyu.ime.pinyinTouchCalibration:"
    private val targetRows = listOf("qpywroteui", "algkfhjsda", "zmvcbxnnzm")
    private val targets = targetRows.first().indices.flatMap { index -> targetRows.map { it[index] } }
    private val profileIdPattern = Regex("[0-9a-f]{64}")

    data class State(
        val token: String? = null,
        val target: Char? = null,
        val completed: Int = 0,
        val total: Int = 0,
        val ready: Boolean = false,
    )

    data class Prompt(val token: String, val completed: Int)

    private class Session(val token: String) {
        var layoutId: String? = null
        var accumulator = PinyinTouchAccumulator(ROW_COUNT)
        var completed = 0
    }

    private data class Store(
        val enabled: Boolean = true,
        val profiles: Map<String, List<PinyinTouchOffset>> = emptyMap(),
    )

    private val lock = Any()
    @Volatile private var store: Store? = null
    private var session: Session? = null
    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()
    @Volatile var displayedPrompt: Prompt? = null
        private set

    fun preload(context: Context) {
        currentStore(context)
    }

    fun isEnabled(context: Context): Boolean = currentStore(context).enabled

    fun hasProfiles(context: Context): Boolean = currentStore(context).profiles.isNotEmpty()

    fun setEnabled(context: Context, enabled: Boolean): Boolean = synchronized(lock) {
        val previous = currentStore(context)
        if (previous.enabled != enabled && !save(context, previous.copy(enabled = enabled))) return@synchronized false
        if (!enabled) clearSession()
        true
    }

    fun reset(context: Context): Boolean = synchronized(lock) {
        if (!save(context, currentStore(context).copy(profiles = emptyMap()))) return@synchronized false
        clearSession()
        true
    }

    fun allowsAlternate(
        context: Context,
        layout: PinyinTouchLayout,
        primary: Int,
        alternate: Int,
        x: Float,
        y: Float,
    ): Boolean {
        val current = currentStore(context)
        if (!current.enabled) return true
        return PinyinTouchModel.allowsAlternate(layout, current.profiles[layout.id], primary, alternate, x, y)
    }

    /**
     * 逐字母证据（1..100 = 一个修复点的百分之一），0 = 不发。
     *
     * 与 [allowsAlternate] 的差别只在「不启用怎么办」：门控不启用要放行（沿用旧行为），
     * 证据不启用只能沉默——校准关掉时没有行偏移可用，猜一个代价就是凭空造证据。
     */
    fun evidence(
        context: Context,
        layout: PinyinTouchLayout,
        primary: Int,
        alternate: Int,
        x: Float,
        y: Float,
    ): Int {
        val current = currentStore(context)
        if (!current.enabled) return 0
        return PinyinTouchModel.evidence(layout, current.profiles[layout.id], primary, alternate, x, y)
    }

    fun begin(): String = synchronized(lock) {
        val started = Session(UUID.randomUUID().toString())
        session = started
        displayedPrompt = null
        publish(started)
        started.token
    }

    fun privateImeOptions(token: String): String = OPTION_PREFIX + token

    fun isCalibrationEditor(context: Context, editor: EditorInfo?): Boolean {
        val token = state.value.token ?: return false
        return store?.enabled != false && matchesEditor(context, editor, token)
    }

    fun markPromptDisplayed(token: String, completed: Int) = synchronized(lock) {
        val active = session ?: return@synchronized
        if (active.token == token && active.completed == completed && completed < targets.size && displayedPrompt == null) {
            displayedPrompt = Prompt(token, completed)
        }
    }

    private fun matchesEditor(context: Context, editor: EditorInfo?, token: String): Boolean =
        editor != null && editor.packageName == context.packageName && editor.privateImeOptions == privateImeOptions(token) &&
            !OfflinePrivacyPolicy.isSensitive(editor.inputType, editor.imeOptions)

    /** Consume taps only in the private calibration editor. Use its prompt as the label. */
    fun record(context: Context, editor: EditorInfo?, layout: PinyinTouchLayout, x: Float, y: Float, prompt: Prompt?): Boolean {
        val token = state.value.token ?: return false
        if (!matchesEditor(context, editor, token)) return false
        return synchronized(lock) {
            val active = session?.takeIf { it.token == token } ?: return@synchronized false
            if (!currentStore(context).enabled) return@synchronized false
            if (layout.rowCount != ROW_COUNT) return@synchronized true
            if (active.layoutId != null && active.layoutId != layout.id) {
                active.layoutId = null
                active.accumulator = PinyinTouchAccumulator(ROW_COUNT)
                active.completed = 0
                displayedPrompt = null
                publish(active)
                return@synchronized true
            }
            // A second finger can arrive while the previous tap settles. Accept only the
            // prompt that was displayed at DOWN, including after a layout resets the count.
            if (prompt == null || prompt !== displayedPrompt || prompt.token != token || prompt.completed != active.completed) {
                return@synchronized true
            }
            val target = targets.getOrNull(active.completed) ?: return@synchronized true
            val code = KeyEvent.KEYCODE_A + (target - 'a')
            val sample = layout.sample(code, x, y) ?: return@synchronized true
            active.layoutId = layout.id
            active.accumulator.add(sample)
            active.completed++
            displayedPrompt = null
            publish(active)
            true
        }
    }

    fun apply(context: Context, token: String): Boolean = synchronized(lock) {
        val active = session?.takeIf { it.token == token && it.completed == targets.size } ?: return@synchronized false
        val id = active.layoutId ?: return@synchronized false
        val previous = currentStore(context)
        if (!previous.enabled) return@synchronized false
        val profiles = LinkedHashMap(previous.profiles)
        profiles.remove(id)
        profiles[id] = active.accumulator.offsets()
        if (profiles.size > MAX_PROFILES) profiles.remove(profiles.keys.first())
        if (!save(context, previous.copy(profiles = profiles))) return@synchronized false
        clearSession()
        true
    }

    fun cancel(token: String) = synchronized(lock) {
        if (session?.token == token) clearSession()
    }

    private fun clearSession() {
        session = null
        displayedPrompt = null
        mutableState.value = State()
    }

    private fun publish(active: Session) {
        mutableState.value = State(
            active.token, targets.getOrNull(active.completed), active.completed, targets.size, active.completed == targets.size,
        )
    }

    private fun currentStore(context: Context): Store = store ?: synchronized(lock) {
        store ?: (read(file(context)) ?: Store()).also { store = it }
    }

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "pinyin-touch-calibration"))

    private fun read(file: AtomicFile): Store? {
        return try {
            DataInputStream(file.openRead().buffered()).use { input ->
                if (input.readInt() != STORE_VERSION) return null
                val enabled = input.readBoolean()
                val size = input.readInt()
                if (size !in 0..MAX_PROFILES) return null
                val profiles = LinkedHashMap<String, List<PinyinTouchOffset>>()
                repeat(size) {
                    val id = input.readUTF()
                    if (!profileIdPattern.matches(id) || id in profiles) return null
                    profiles[id] = List(ROW_COUNT) {
                        val offset = PinyinTouchOffset(input.readFloat(), input.readFloat(), input.readInt())
                        val limit = PinyinTouchAccumulator.OFFSET_LIMIT
                        if (offset.x !in -limit..limit || offset.y !in -limit..limit || offset.samples !in 0..targets.size) {
                            return null
                        }
                        offset
                    }
                }
                if (input.read() != -1) return null
                Store(enabled, profiles)
            }
        } catch (e: IOException) {
            null
        }
    }

    private fun save(context: Context, next: Store): Boolean {
        val file = file(context)
        val stream = try {
            file.startWrite()
        } catch (e: IOException) {
            return false
        }
        try {
            val output = DataOutputStream(stream.buffered())
            output.writeInt(STORE_VERSION)
            output.writeBoolean(next.enabled)
            output.writeInt(next.profiles.size)
            for ((id, offsets) in next.profiles) {
                output.writeUTF(id)
                for (offset in offsets) {
                    output.writeFloat(offset.x)
                    output.writeFloat(offset.y)
                    output.writeInt(offset.samples)
                }
            }
            output.flush()
            file.finishWrite(stream)
        } catch (e: IOException) {
            file.failWrite(stream)
            return false
        }
        // AtomicFile reports rename failures by logging. Verify before publishing the new snapshot.
        if (read(file) != next) return false
        store = next
        return true
    }
}
