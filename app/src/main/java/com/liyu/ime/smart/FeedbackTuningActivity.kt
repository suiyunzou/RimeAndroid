// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.prefs.PreferenceDelegate
import com.liyu.ime.keyboard.KeyboardHaptics
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsDialogs
import com.liyu.ui.settingskit.SettingsKitActivity
import com.liyu.ui.settingskit.SettingsTopBar
import com.liyu.ui.settingskit.SliderStyle

/** Light counterpart of the reference's grouped sound/haptics page. */
class FeedbackTuningActivity : SettingsKitActivity() {
    private val prefs by lazy { FeedbackTuningPrefs(this) }
    private var backspace = false
    private var picker = false
    private var favoriteOnly = false
    private var toneCategory = 0
    private var previewGeneration = 0

    /** Which row is auditioning right now, its control, and the pending auto-reset. */
    private val auditionHandler = Handler(Looper.getMainLooper())
    private var auditionKey: String? = null
    private var auditionName: String = ""
    private var auditionControl: TextView? = null
    private var auditionReset: Runnable? = null

    override fun onCreate(state: Bundle?) {
        backspace = state?.getBoolean("backspace") ?: false
        picker = state?.getBoolean("picker") ?: false
        favoriteOnly = state?.getBoolean("favoriteOnly") ?: false
        FeedbackTuningRuntime.prepare(applicationContext)
        super.onCreate(state)
        refreshTopBar()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("backspace", backspace)
        out.putBoolean("picker", picker)
        out.putBoolean("favoriteOnly", favoriteOnly)
    }

    override fun onStop() {
        previewGeneration++
        stopAudition()
        super.onStop()
    }

    override fun pageTitle(): String = if (picker) "音色" else "声音与触感"

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (picker) {
            picker = false
            rerenderPage(scrollToTop = true)
        } else {
            finish()
        }
    }

    override fun buildPage(builder: SettingsBuilder) {
        if (picker) pickerPage(builder) else settingsPage(builder)
    }

    /** 基类顶栏在 onCreate 时固定；切换子页后重建同一组件，返回胶囊改为页面内返回。 */
    @Suppress("DEPRECATION")
    private fun refreshTopBar() {
        val content = findViewById<android.view.ViewGroup>(android.R.id.content) ?: return
        val root = content.getChildAt(0) as? LinearLayout ?: return
        val bar = SettingsTopBar.create(context = this, title = pageTitle(), palette = palette, onBack = { onBackPressed() })
        root.removeViewAt(0)
        root.addView(bar, 0, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(58)))
    }

    private fun rerenderPage(scrollToTop: Boolean = false) {
        rerender()
        refreshTopBar()
        if (scrollToTop) {
            // 基类 rerender 会保留滚动位置，切换子页时回到页首。
            val scroll = builder.body.parent as? ScrollView ?: return
            scroll.post { scroll.scrollTo(0, 0) }
        }
    }

    private fun settingsPage(builder: SettingsBuilder) {
        builder.space(7)
        val switches = builder.group()
        builder.toggle(switches, "键盘触感", prefs.hapticEnabled, summary = "静音时不震动，需系统触感") { prefs.hapticEnabled = it }
        builder.toggle(switches, "键盘声音", prefs.soundEnabled) { prefs.soundEnabled = it }
        // 按键发声/上屏朗读/按键气泡原来挂在键盘进阶页，都是手机端真实反馈，统一收到这里。
        val keyboard = AppPrefs.defaultInstance().keyboard
        keyboardToggle(switches, "按键发声", keyboard.speakOnKeyPress)
        keyboardToggle(switches, "上屏朗读", keyboard.speakOnCommit)
        keyboardToggle(switches, "按键气泡", keyboard.popupOnKeyPress)

        builder.space(20)
        builder.section("音色与音量")
        val sound = builder.group()
        sound.addView(
            builder.segmentsView(listOf("普通按键", "退格"), if (backspace) 1 else 0) {
                backspace = it == 1
                rerenderPage()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)).apply {
                setMargins(dp(10), dp(10), dp(10), dp(2))
            },
        )
        val profile = prefs.profile(backspace)
        builder.row(sound, "音色", toneLabel(profile.tone)) {
            picker = true
            favoriteOnly = false
            rerenderPage(scrollToTop = true)
        }
        slider(sound, "音量", profile.volume, 100) { prefs.save(backspace, prefs.profile(backspace).copy(volume = it)) }
        builder.row(sound, "筛选音色", "已收藏 ${prefs.favorites.size} 个") {
            picker = true
            favoriteOnly = true
            rerenderPage(scrollToTop = true)
        }
        // 自定义按键音效与音效包导入原来挂在 Virtual Keyboard 的按键声音组，去重后并入本页。
        builder.row(sound, "按键音效包", "选择与导入") {
            com.liyu.ui.main.settings.SoundEffectPickerDialog.show(this@FeedbackTuningActivity)
        }
        builder.toggle(sound, "松手声音", profile.releaseSound) {
            prefs.save(backspace, prefs.profile(backspace).copy(releaseSound = it))
        }

        builder.space(20)
        builder.section("触感")
        val haptic = builder.group()
        builder.row(haptic, "按下", "${if (backspace) "退格" else "普通按键"}独立设置")
        builder.row(haptic, "触感类型", FeedbackTuningProfile.HAPTICS[profile.hapticStyle].orEmpty()) {
            val styles = FeedbackTuningProfile.HAPTICS
            SettingsDialogs.choose(
                this,
                "触感类型",
                styles.values.toList(),
                styles.keys.indexOf(prefs.profile(backspace).hapticStyle),
            ) { index ->
                prefs.save(backspace, prefs.profile(backspace).copy(hapticStyle = styles.keys.elementAt(index)))
                rerenderPage()
            }
        }
        slider(haptic, "按下力度", profile.pressStrength * 100 / 255, 100) {
            prefs.save(backspace, prefs.profile(backspace).copy(pressStrength = it * 255 / 100))
        }
        slider(haptic, "按下时长", profile.pressDuration, 40, " ms", 1) {
            prefs.save(backspace, prefs.profile(backspace).copy(pressDuration = it))
        }
        slider(haptic, "松手力度", profile.releaseStrength * 100 / 255, 100) {
            prefs.save(backspace, prefs.profile(backspace).copy(releaseStrength = it * 255 / 100))
        }
        slider(haptic, "松手时长", profile.releaseDuration, 40, " ms", 1) {
            prefs.save(backspace, prefs.profile(backspace).copy(releaseDuration = it))
        }
        val sample = builder.row(haptic, "试听与触感预览", "▶")
        val sampleControl = sample.getChildAt(1) as? TextView
        if (sampleControl != null) {
            renderAudition(sampleControl, "当前音色", active = false)
            sample.setOnClickListener {
                toggleAudition(
                    control = sampleControl,
                    key = AUDITION_SAMPLE,
                    name = "当前音色",
                    tone = null,
                    showHapticStatus = true,
                )
            }
        }
    }

    private fun pickerPage(builder: SettingsBuilder) {
        builder.space(7)
        val filters = builder.group()
        filters.addView(
            builder.segmentsView(listOf("全部", "已收藏"), if (favoriteOnly) 1 else 0) {
                favoriteOnly = it == 1
                rerenderPage()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)).apply {
                setMargins(dp(10), dp(10), dp(10), dp(2))
            },
        )
        filters.addView(
            builder.segmentsView(listOf("全部音色", "机械轴", "键盘", "音效包"), toneCategory) {
                toneCategory = it
                rerenderPage()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)).apply {
                setMargins(dp(8), dp(8), dp(10), dp(10))
            },
        )
        // 已安装音效包以 `pack:<名>` 音色并入列表；只在「全部音色」与「音效包」两档出现。
        val packTones = com.liyu.data.soundeffect.SoundEffectManager.packTones()
        val entries =
            (FeedbackTuningProfile.TONES + packTones).filterKeys { id ->
                (!favoriteOnly || id in prefs.favorites) &&
                    when (toneCategory) {
                        1 -> id in FeedbackTuningProfile.ALL_PACKS
                        2 -> id == "system" || id == "topre"
                        3 -> id in packTones
                        else -> true
                    }
            }
        builder.space(12)
        builder.section("音色")
        val card = builder.group()
        if (entries.isEmpty()) builder.row(card, "暂无收藏")
        entries.forEach { (id, name) -> toneRow(card, id, name) }
        // 自定义按键音效与音效包导入原来挂在 Virtual Keyboard 的按键声音组，
        // 该组去重后并入本页。
        val soundCard = builder.group()
        builder.row(soundCard, "按键音效包", "选择与导入") {
            com.liyu.ui.main.settings.SoundEffectPickerDialog.show(this@FeedbackTuningActivity)
        }
    }

    /** 音色显示名：内置包查表，音效包用包名，未知回退「系统」。 */
    private fun toneLabel(id: String): String =
        if (FeedbackTuningProfile.isPackTone(id)) FeedbackTuningProfile.packToneName(id)
        else FeedbackTuningProfile.TONES[id] ?: "系统"

    /** 音色行：名称选用，▶ 试听，☆ 收藏，保持旧版三个独立点击区。 */
    private fun toneRow(
        parent: LinearLayout,
        id: String,
        name: String,
    ) {
        val row =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(8), 0)
            }
        val chosen = id == prefs.profile(backspace).tone
        val title =
            TextView(this).apply {
                text = (if (chosen) "✓ " else "") + name
                textSize = 17f
                setTextColor(palette.ink)
                gravity = Gravity.CENTER_VERTICAL
                contentDescription = "选择 $name"
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    prefs.save(backspace, prefs.profile(backspace).copy(tone = id))
                    if (FeedbackTuningProfile.isPackTone(id)) {
                        com.liyu.data.soundeffect.SoundEffectManager
                            .recordRecentSelection(FeedbackTuningProfile.packToneName(id))
                    }
                    picker = false
                    rerenderPage(scrollToTop = true)
                }
            }
        row.addView(title, LinearLayout.LayoutParams(0, dp(54), 1f))
        val play =
            TextView(this).apply {
                text = "▶"
                textSize = 19f
                setTextColor(palette.muted)
                gravity = Gravity.CENTER
                contentDescription = "试听 $name"
                isClickable = true
                isFocusable = true
                setOnClickListener { toggleAudition(this, id, name, id) }
            }
        row.addView(play, LinearLayout.LayoutParams(dp(43), dp(50)))
        // A rebuild must not lose the playing state of the row that is still auditioning.
        if (auditionKey == id) {
            auditionControl = play
            renderAudition(play, name, active = true)
        }
        val favorite = id in prefs.favorites
        val star =
            TextView(this).apply {
                text = if (favorite) "★" else "☆"
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(if (favorite) palette.ink else palette.muted)
                contentDescription = "收藏 $name"
                isSelected = favorite
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    prefs.favorites = if (favorite) prefs.favorites - id else prefs.favorites + id
                    rerenderPage()
                }
            }
        row.addView(star, LinearLayout.LayoutParams(dp(43), dp(50)))
        parent.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54)))
    }

    private fun slider(
        parent: LinearLayout,
        label: String,
        value: Int,
        max: Int,
        unit: String = "%",
        minimum: Int = 0,
        change: (Int) -> Unit,
    ) {
        val row = builder.row(parent, label, "$value$unit")
        val output = row.getChildAt(1) as? TextView
        parent.addView(
            SeekBar(this).apply {
                this.max = max - minimum
                progress = value - minimum
                contentDescription = label
                SliderStyle.apply(this, palette)
                setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(
                            bar: SeekBar?,
                            n: Int,
                            fromUser: Boolean,
                        ) {
                            if (fromUser) {
                                change(n + minimum)
                                output?.text = "${n + minimum}$unit"
                                row.contentDescription = "$label，${n + minimum}$unit"
                            }
                        }

                        override fun onStartTrackingTouch(bar: SeekBar?) {}

                        override fun onStopTrackingTouch(bar: SeekBar?) {}
                    },
                )
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(SliderStyle.TOUCH_TARGET_DP)).apply {
                setMargins(dp(12), 0, dp(12), dp(10))
            },
        )
    }

    /**
     * Starts or stops one audition and keeps exactly one row "playing".
     *
     * Starting another row first stops the audio and resets the previous icon, so two rows can
     * never look active at the same time.
     */
    private fun toggleAudition(
        control: TextView,
        key: String,
        name: String,
        tone: String?,
        showHapticStatus: Boolean = false,
    ) {
        if (auditionKey == key && auditionReset != null) {
            stopAudition()
            return
        }
        stopAudition()
        auditionKey = key
        auditionName = name
        auditionControl = control
        renderAudition(control, name, active = true)
        preview(control, tone, showHapticStatus)
        val reset = Runnable { stopAudition() }
        auditionReset = reset
        auditionHandler.postDelayed(reset, auditionWindowMs())
    }

    /** Resets the icon and releases the state; safe to call when nothing is playing. */
    private fun stopAudition() {
        auditionReset?.let(auditionHandler::removeCallbacks)
        auditionReset = null
        auditionKey = null
        auditionControl?.let { renderAudition(it, auditionName, active = false) }
        auditionControl = null
        FeedbackTuningRuntime.stopPlayback()
    }

    private fun renderAudition(
        control: TextView,
        name: String,
        active: Boolean,
    ) {
        control.text = if (active) "■" else "▶"
        control.contentDescription = if (active) "停止试听 $name" else "试听 $name"
        control.setTextColor(if (active) palette.switchOn else palette.muted)
    }

    /** 键盘偏好里的开关：委托自己读写，和键盘侧看到的永远是同一个值。 */
    private fun keyboardToggle(
        parent: LinearLayout,
        title: String,
        delegate: PreferenceDelegate<Boolean>,
    ) {
        builder.toggle(parent, title, delegate.getValue()) { checked -> delegate.setValue(checked) }
    }

    /**
     * How long the audition lasts, derived from what the preview really schedules: the release
     * tick at [RELEASE_TICK_MS] plus the longest haptic pulse this profile can produce, with a
     * small tail for the short bundled click recording.
     */
    private fun auditionWindowMs(): Long {
        val profile = prefs.profile(backspace)
        val longestPulse = maxOf(profile.pressDuration, profile.releaseDuration).toLong()
        val haptic = when {
            !prefs.hapticEnabled -> 0L
            profile.hapticStyle == "solid" -> minOf(longestPulse * 2, 80L)
            profile.hapticStyle == "double" -> longestPulse * 2 + 12L
            else -> longestPulse
        }
        return RELEASE_TICK_MS + haptic + AUDIO_TAIL_MS
    }

    private fun preview(
        view: View,
        tone: String? = null,
        showHapticStatus: Boolean = false,
    ) {
        val key = if (backspace) KeyEvent.KEYCODE_DEL else KeyEvent.KEYCODE_A
        val generation = ++previewGeneration
        FeedbackTuningRuntime.sound(this, key, previewTone = tone)
        FeedbackTuningRuntime.haptic(view, key)
        view.postDelayed(
            {
                if (generation == previewGeneration && !isFinishing && !isDestroyed) {
                    FeedbackTuningRuntime.sound(this, key, true, previewTone = tone)
                    FeedbackTuningRuntime.haptic(view, key, true)
                }
            },
            100,
        )
        val profile = prefs.profile(backspace)
        val message = when {
            !prefs.soundEnabled && !prefs.hapticEnabled -> "声音与触感均已关闭"
            !showHapticStatus -> null
            !prefs.hapticEnabled -> "请先开启键盘触感"
            !KeyboardHaptics.touchEnabled(this) -> "请在手机系统设置中开启触感反馈"
            KeyboardHaptics.silent(this) -> "当前为静音模式，未播放触感"
            profile.pressStrength == 0 && profile.releaseStrength == 0 -> "按下和松手力度均为 0"
            KeyboardHaptics.vibrator(this)?.hasVibrator() != true -> "此设备未提供震动马达"
            else -> null
        }
        message?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        /** Sentinel key for the 「试听与触感预览」 row, which plays the currently selected tone. */
        private const val AUDITION_SAMPLE = "__sample__"

        /** Delay the preview waits before its release tick. */
        private const val RELEASE_TICK_MS = 100L

        /** Margin covering the bundled click recording, which is only a few tens of ms long. */
        private const val AUDIO_TAIL_MS = 120L
    }
}
