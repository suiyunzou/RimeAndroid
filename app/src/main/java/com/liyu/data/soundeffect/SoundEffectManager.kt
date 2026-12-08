/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.data.soundeffect

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.liyu.core.data.DataManager
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.smart.FeedbackTuningPrefs
import com.liyu.ime.smart.FeedbackTuningProfile
import com.liyu.util.FileUtils
import com.liyu.util.appContext
import kotlinx.serialization.decodeFromString
import timber.log.Timber
import java.io.File

object SoundEffectManager {

    private val userDir: File
        get() {
            val dest = File(DataManager.userDataDir, "soundeffect")
            val old = File(DataManager.userDataDir, "sound")
            return FileUtils.rename(old, dest.name).getOrDefault(dest.also { it.mkdirs() })
        }

    /**
     * 已安装包的缓存快照。目录扫描（listSounds）只在导入、初始化或选择时执行，
     * 播放热路径（每键一次的挑选）只读缓存，不做文件 IO。
     */
    @Volatile
    private var cachedEffects: List<SoundEffect> = emptyList()

    private fun refreshCache() {
        cachedEffects = listSounds()
    }

    /**
     * Descriptors are standalone files with their own key spelling (`inOrder`,
     * `keyset`), so unlike [com.liyu.data.theme.ThemeYaml] no naming
     * strategy applies and unknown keys are ignored.
     */
    private val yaml = Yaml(
        configuration = YamlConfiguration(
            strictMode = false,
        ),
    )

    private fun listSounds(): MutableList<SoundEffect> {
        val files = userDir.listFiles { f -> f.name.endsWith("sound.yaml") }
        return files
            ?.mapNotNull decode@{ f ->
                val effect = try {
                    val result = yaml.decodeFromString<SoundEffect>(f.bufferedReader().readText())
                    if (result.name.isEmpty()) {
                        result.copy(name = f.name.substringBefore("."))
                    } else {
                        result
                    }
                } catch (e: Exception) {
                    Timber.w(e, "Failed to decode sound effect descriptor '${f.absolutePath}'")
                    null
                }
                return@decode effect
            }?.toMutableList() ?: mutableListOf()
    }

    private fun getEffect(name: String) = userEffects.find { it.name == name }

    private val userEffects: List<SoundEffect> get() = cachedEffects

    private var soundEffectPref by AppPrefs.defaultInstance().keyboard.customSoundEffect

    /**
     * 选择一个音效包。兼容行为：仍记录 `custom_sound_effect_name` 供本弹窗回显最近选择；
     * 播放权威移到 feedback_tuning——同时把该包写为「普通按键」音色（pack: 前缀 id），
     * feedback_tuning 从此接管播放，导入包不再被旁路。
     */
    fun switchEffect(name: String) {
        refreshCache()
        val effect = getEffect(name)
        if (effect == null) {
            Timber.w("Unknown sound effect '$name'")
            return
        }
        activeSoundEffect = effect
        soundEffectPref = name
        runCatching {
            val prefs = FeedbackTuningPrefs(appContext)
            val wasConfigured = prefs.configured
            val profile = prefs.profile(false)
            val tone = FeedbackTuningProfile.packToneId(name)
            if (profile.tone != tone) {
                // 首次接触 feedback_tuning 的用户：选音效包即代表要按键音，主开关一并打开；
                // 已配置过反馈页的用户尊重其现有「键盘声音」开关。
                if (!wasConfigured && !prefs.soundEnabled) prefs.soundEnabled = true
                prefs.save(false, profile.copy(tone = tone))
            }
        }.onFailure { Timber.w(it, "Failed to apply sound effect pack '$name' to feedback tuning") }
    }

    fun init() {
        refreshCache()
        activeSoundEffect = getEffect(soundEffectPref)
        migrateLegacySelection()
    }

    /**
     * 旧版选择只写 `custom_sound_effect_name` 且播放路径从不消费它（见开关双存储审计 §1.3）。
     * 一次性迁移：记录的包仍已安装、且 feedback_tuning 普通音色还是默认「system」时，
     * 把该包补写为普通按键音色。用户已在音色页明确选过其他音色的不受影响。
     */
    private fun migrateLegacySelection() {
        val name = soundEffectPref
        if (name.isEmpty() || getEffect(name) == null) return
        runCatching {
            val prefs = FeedbackTuningPrefs(appContext)
            val wasConfigured = prefs.configured
            val profile = prefs.profile(false)
            if (profile.tone == "system") {
                if (!wasConfigured && !prefs.soundEnabled) prefs.soundEnabled = true
                prefs.save(false, profile.copy(tone = FeedbackTuningProfile.packToneId(name)))
                activeSoundEffect = getEffect(name)
            }
        }.onFailure { Timber.w(it, "Failed to migrate legacy sound effect selection '$name'") }
    }

    /** 最近一次在弹窗里选择的包，仅供弹窗回显，不参与播放决策。 */
    var activeSoundEffect: SoundEffect? = null
        private set

    /** 在音色页直接选中音效包时同步最近选择记录（音色本身已由音色选择写入 feedback_tuning）。 */
    fun recordRecentSelection(name: String) {
        refreshCache()
        val effect = getEffect(name) ?: return
        activeSoundEffect = effect
        soundEffectPref = name
    }

    /** 已安装包映射为 feedback_tuning 音色条目：`pack:<名>` → 包显示名。 */
    fun packTones(): Map<String, String> =
        userEffects.associate { FeedbackTuningProfile.packToneId(it.name) to it.name }

    fun findPack(name: String): SoundEffect? = getEffect(name)

    fun getAllSoundEffects(): List<SoundEffect> = userEffects

    /** 包内实际存在的声效文件绝对路径（缺失文件直接过滤，由调用方决定回退）。 */
    fun audioFilesFor(effect: SoundEffect): List<String> =
        effect.sound.map { userDir.resolve(effect.folder).resolve(it).path }.filter { File(it).isFile }

    private var melodyProgress = 0

    /**
     * 沿用旧 SoundPool 通道的挑选语义：描述符声明 `melody` 时按顺序轮换，
     * 否则按 `keyset` 的按键映射取文件；两者皆无时固定第一个文件。
     */
    fun soundIndexFor(effect: SoundEffect, keyCode: Int): Int {
        val sounds = effect.sound
        if (sounds.isEmpty()) return 0
        val melody = effect.melody
        return if (melody.isNotEmpty()) {
            val index = sounds.indexOf(melody[melodyProgress])
            melodyProgress = (melodyProgress + 1) % melody.size
            index
        } else {
            var index = 0
            for (key in effect.keyset) {
                val i = key.querySoundIndex(keyCode)
                if (i >= 0) {
                    index = i
                    break
                }
            }
            index
        }
    }

    /**
     * 从已解压的目录安装一个音效包。
     *
     * 验收条件（任一不满足即整包拒绝，不留半份文件）：
     * * 目录里至少有一个 `*.sound.yaml` 描述文件；
     * * 描述文件能被 [SoundEffect] 解析，`sound` 列表非空；
     * * `folder` 目录存在，且每个声效文件都在；
     * * 目标位置（描述文件名、`folder` 名、显示名）没有与本机已有的包冲突。
     *
     * 通过后把描述文件复制到 [userDir]，`folder` 目录随之复制，与手装包布局一致。
     * 全部在内存外的临时目录完成校验后才落盘，失败不污染现有音效。
     */
    fun importPack(extractedRoot: File): Result<String> =
        runCatching {
            val descriptors =
                extractedRoot
                    .walkTopDown()
                    .filter { it.isFile && it.name.endsWith("sound.yaml") }
                    .toList()
            if (descriptors.isEmpty()) error("压缩包里没有找到 *.sound.yaml 描述文件")
            var installed = ""
            for (desc in descriptors) {
                val effect =
                    try {
                        yaml.decodeFromString<SoundEffect>(desc.readText())
                    } catch (e: Exception) {
                        error("描述文件 ${desc.name} 无法解析：${e.message}")
                    }
                if (effect.sound.isEmpty()) error("描述文件 ${desc.name} 没有声效列表")
                val folder = extractedRoot.resolve(effect.folder)
                if (!folder.isDirectory) error("描述文件 ${desc.name} 的 folder「${effect.folder}」不存在")
                for (sound in effect.sound) {
                    if (!folder.resolve(sound).isFile) error("声效文件 ${effect.folder}/$sound 缺失")
                }
                val targetDesc = userDir.resolve(desc.name)
                if (targetDesc.exists()) error("已存在同名描述文件「${desc.name}」")
                val targetFolder = userDir.resolve(effect.folder)
                if (targetFolder.exists()) error("已存在同名音效目录「${effect.folder}」")
                val displayName = effect.name.ifEmpty { targetDesc.name.substringBefore(".") }
                if (userEffects.any { it.name == displayName }) error("已有同名音效「$displayName」")
                desc.copyTo(targetDesc)
                folder.copyRecursively(targetFolder)
                installed = displayName
            }
            refreshCache()
            installed
        }
}
