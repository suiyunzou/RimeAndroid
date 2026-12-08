// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import com.liyu.data.soundeffect.SoundEffectManager
import com.liyu.ime.keyboard.KeyboardHaptics
import java.util.concurrent.ConcurrentHashMap
import java.util.Collections
import java.util.ArrayList
import timber.log.Timber

/** Bundled recordings, synthesized tones and user-imported sound packs. Playback never needs network access. */
object FeedbackTuningRuntime {
    /** How many recent stream ids a preview may need to stop. */
    private const val MAX_REMEMBERED_STREAMS = 8

    private var pool: SoundPool? = null
    private val ids = ConcurrentHashMap<String,Int>()
    private val ready = Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    private val loadFailed = Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    /** 音效包按需载入的 soundId，键为 `<包名>#<文件序号>`；-1 表示该文件载入失败。 */
    private val packIds = ConcurrentHashMap<String,Int>()
    /** 当前驻留内存的音效包；切换包时卸载旧包，避免包数量增长拖垮内存。 */
    @Volatile private var loadedPackName: String? = null
    @Synchronized fun prepare(context: Context) {
        if (pool != null) return
        runCatching {
            val p = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
            pool = p
            p.setOnLoadCompleteListener { source,id,status ->
                if (source !== pool) return@setOnLoadCompleteListener
                if (status == 0) ready.add(id) else loadFailed.add(id)
            }
            // 合成音（crisp/soft/deep）已从音色列表剔除，不再随进程加载。
            for (tone in FeedbackTuningProfile.ALL_PACKS.keys) for (kind in listOf("key", "space", "delete", "enter")) {
                for (phase in listOf("down", "up")) {
                    val name = "$tone-$kind-$phase"
                    context.assets.openFd("feedback-tones/$name.wav").use { ids[name] = p.load(it, 1) }
                }
            }
        }.onFailure { destroy() }
    }
    fun sound(context: Context, keyCode: Int, released: Boolean = false, previewTone: String? = null): Boolean {
        val prefs = FeedbackTuningPrefs(context)
        // Disabled feedback is a hot path too. Do not query AudioService for
        // every press/release when nothing can be played.
        if (!prefs.soundEnabled) return false
        val profile = prefs.profile(keyCode == KeyEvent.KEYCODE_DEL)
        if (profile.volume <= 0 || (released && !profile.releaseSound)) return false
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        if (!FeedbackTuningProfile.shouldPlay(prefs.soundEnabled, audio.ringerMode == AudioManager.RINGER_MODE_NORMAL,
                audio.getStreamVolume(AudioManager.STREAM_SYSTEM), profile.volume, released, profile.releaseSound)) return false
        val tone = previewTone ?: profile.tone
        return runCatching {
            val volume = profile.volume / 100f * if (released) .65f else 1f
            val stream = when {
                tone == "system" -> {
                    playSystemEffect(audio, keyCode, volume)
                    0
                }
                tone in FeedbackTuningProfile.ALL_PACKS -> {
                    prepare(context)
                    val kind = when (keyCode) { KeyEvent.KEYCODE_DEL -> "delete"; KeyEvent.KEYCODE_SPACE -> "space"; KeyEvent.KEYCODE_ENTER -> "enter"; else -> "key" }
                    val id = ids["$tone-$kind-${if(released)"up" else "down"}"]
                    if (id == null || id !in ready) 0 else (pool?.play(id,volume,volume,0,0,1f) ?: 0)
                }
                FeedbackTuningProfile.isPackTone(tone) -> {
                    prepare(context)
                    playPackStream(audio, tone, keyCode, volume)
                }
                else -> 0
            }
            if (stream != 0) rememberStream(stream)
            stream != 0
        }.getOrDefault(false)
    }

    /** Streams started by the most recent playbacks, so a preview can stop what it replaced. */
    private val recentStreams = Collections.synchronizedList(ArrayList<Int>())

    private fun rememberStream(stream: Int) {
        recentStreams.add(stream)
        while (recentStreams.size > MAX_REMEMBERED_STREAMS) recentStreams.removeAt(0)
    }

    /**
     * Stops every stream this process started recently.
     *
     * Only the settings preview calls this, so the audio it cuts is always a one-shot tick; a real
     * keystroke is a few tens of milliseconds long and ends before the call can reach it.
     */
    @Synchronized
    fun stopPlayback() {
        val p = pool ?: return
        recentStreams.forEach { runCatching { p.stop(it) } }
        recentStreams.clear()
    }

    /** 「系统」音色，也是音效包缺失或损坏时的回退目标。 */
    private fun playSystemEffect(audio: AudioManager, keyCode: Int, volume: Float): Boolean {
        val effect = when(keyCode) { KeyEvent.KEYCODE_DEL -> AudioManager.FX_KEYPRESS_DELETE
            KeyEvent.KEYCODE_SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR; KeyEvent.KEYCODE_ENTER -> AudioManager.FX_KEYPRESS_RETURN
            else -> AudioManager.FX_KEYPRESS_STANDARD }
        audio.playSoundEffect(effect, volume); return true
    }

    /**
     * 用户导入的音效包（`pack:<包名>` 音色）：按包内挑选语义取文件，按需载入并复用，
     * 音量走现有 volume 链路。包被删除或文件损坏时静默回退「系统」音色并记日志。
     */
    private fun playPackStream(audio: AudioManager, tone: String, keyCode: Int, volume: Float): Int {
        val p = pool ?: return fallbackStream(audio, keyCode, volume)
        val name = FeedbackTuningProfile.packToneName(tone)
        val effect = SoundEffectManager.findPack(name)
        if (effect == null) {
            Timber.w("Sound effect pack '$name' is missing; falling back to the system tone")
            return fallbackStream(audio, keyCode, volume)
        }
        val paths = SoundEffectManager.audioFilesFor(effect)
        if (paths.isEmpty()) {
            Timber.w("Sound effect pack '$name' has no playable files; falling back to the system tone")
            return fallbackStream(audio, keyCode, volume)
        }
        loadedPackName?.takeIf { it != name }?.let { unloadPack(it) }
        loadedPackName = name
        val index = SoundEffectManager.soundIndexFor(effect, keyCode).takeIf { it in paths.indices } ?: 0
        val key = "$name#$index"
        val id = packIds[key] ?: p.load(paths[index], 1).also { loaded ->
            packIds[key] = if (loaded != 0) loaded else -1
        }
        if (id <= 0) return fallbackStream(audio, keyCode, volume)
        if (id !in ready) {
            if (id in loadFailed) {
                packIds[key] = -1
                Timber.w("Sound effect pack '$name' file ${paths[index]} failed to decode; falling back to the system tone")
                return fallbackStream(audio, keyCode, volume)
            }
            // 与内置音色一致：异步载入完成前保持静音，不阻塞按键。
            return 0
        }
        return runCatching { p.play(id, volume, volume, 0, 0, 1f) }.getOrDefault(0)
    }

    /** The system tone has no stoppable stream; it is a fire-and-forget five second clip at most. */
    private fun fallbackStream(audio: AudioManager, keyCode: Int, volume: Float): Int {
        playSystemEffect(audio, keyCode, volume)
        return 0
    }

    /** 卸载一个包的全部 soundId，释放其波形内存。 */
    private fun unloadPack(name: String) {
        val p = pool ?: return
        val prefix = "$name#"
        val stale = packIds.entries.filter { it.key.startsWith(prefix) }.map { it.key to it.value }
        val freed = mutableListOf<Int>()
        stale.forEach { (key, id) ->
            packIds.remove(key)
            if (id > 0) {
                runCatching { p.unload(id) }
                freed.add(id)
            }
        }
        ready.removeAll(freed)
        loadFailed.removeAll(freed)
    }
    fun haptic(view: View, keyCode: Int, released: Boolean = false) {
        val context = view.context
        val prefs = FeedbackTuningPrefs(context)
        if (!prefs.hapticEnabled || !view.isHapticFeedbackEnabled) return
        val p = prefs.profile(keyCode == KeyEvent.KEYCODE_DEL)
        val strength = if (released) p.releaseStrength else p.pressStrength
        val duration = if (released) p.releaseDuration else p.pressDuration
        if (strength <= 0) return
        if (!FeedbackTuningProfile.shouldVibrate(
                prefs.hapticEnabled, KeyboardHaptics.touchEnabled(context), KeyboardHaptics.silent(context),
                strength, view.isHapticFeedbackEnabled,
            )
        ) return
        runCatching {
            val vibrator = KeyboardHaptics.vibrator(context) ?: return
            if (!vibrator.hasVibrator()) return
            val pulse = if (p.hapticStyle == "solid") minOf(duration * 2, 80).toLong() else duration.toLong()
            if (Build.VERSION.SDK_INT >= 26) {
                val canScale = vibrator.hasAmplitudeControl()
                val amplitude = if (canScale) strength else VibrationEffect.DEFAULT_AMPLITUDE
                val effect = when {
                    p.hapticStyle == "double" -> VibrationEffect.createWaveform(
                        longArrayOf(0, pulse, 12, pulse), intArrayOf(0, amplitude, 0, amplitude), -1,
                    )
                    p.hapticStyle == "soft" && canScale && pulse >= 3 -> {
                        val ramp = pulse / 3
                        val edge = maxOf(1, strength / 3)
                        VibrationEffect.createWaveform(
                            longArrayOf(ramp, pulse - 2 * ramp, ramp), intArrayOf(edge, strength, edge), -1,
                        )
                    }
                    else -> VibrationEffect.createOneShot(pulse, amplitude)
                }
                KeyboardHaptics.vibrate(vibrator, effect)
            } else if (p.hapticStyle == "double") {
                KeyboardHaptics.vibrate(vibrator, longArrayOf(0, pulse, 12, pulse))
            } else {
                KeyboardHaptics.vibrate(vibrator, pulse)
            }
        }.onFailure {
            val fallback = if (released && Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_RELEASE
            else HapticFeedbackConstants.KEYBOARD_TAP
            view.performHapticFeedback(fallback)
        }
    }
    @Synchronized fun destroy() { pool?.release(); pool = null; ids.clear(); ready.clear(); loadFailed.clear(); packIds.clear(); loadedPackName = null; recentStreams.clear() }
}
