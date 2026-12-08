// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import com.liyu.daemon.RimeDaemon
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsDialogs
import com.liyu.ui.settingskit.SettingsKitActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class FlypySettingsActivity : SettingsKitActivity() {
    private val prefs by lazy { FlypyPrefs(this) }
    private val tasks = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessionName = "flypy-settings-${System.identityHashCode(this)}"
    private val session by lazy { RimeDaemon.createSession(sessionName) }
    private var schema = ""
    private var busy = false
    private var message = ""
    private val mapOnly get() = intent.getBooleanExtra("keymap", false)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (!mapOnly) tasks.launch {
            try { schema = session.runOnReady { selectedSchemaId() } }
            catch (error: Exception) { if (error is CancellationException) throw error; message = "暂时无法读取当前方案" }
            if (!isDestroyed) rerender()
        }
    }

    override fun pageTitle() = if (mapOnly) "小鹤键位图" else "小鹤双拼"

    override fun buildPage(builder: SettingsBuilder) {
        if (mapOnly) {
            builder.body.addView(FlypyKeyboardMap(this, palette) { prefs.hintStyle }, LinearLayout.LayoutParams(-1, dp(200)))
            builder.row(builder.group(), "开始练习", summary = "声母韵母各按一次，零声母双写") { startActivity(Intent(this, FlypyPracticeActivity::class.java)) }
            return
        }
        builder.section("输入方案")
        val schemes = builder.group()
        builder.row(schemes, "万象全拼", if (schema == FlypyLayout.FULL_PINYIN_SCHEMA_ID) "已选" else "") {
            chooseSchema(FlypyLayout.FULL_PINYIN_SCHEMA_ID)
        }
        builder.row(schemes, "小鹤双拼", if (schema == FlypyLayout.SCHEMA_ID) "已选" else "", summary = "全键盘，每个音节两键") {
            chooseSchema(FlypyLayout.SCHEMA_ID)
        }
        if (busy || message.isNotEmpty()) builder.note(if (busy) "正在准备方案，请稍候…" else message)
        builder.section("键盘显示")
        val display = builder.group()
        builder.row(display, "编码显示", if (prefs.fullPinyin) "完整拼音" else "双拼编码") {
            SettingsDialogs.choose(this, "编码显示", listOf("完整拼音", "双拼编码"), if (prefs.fullPinyin) 0 else 1) {
                prefs.fullPinyin = it == 0
                rerender()
                tasks.launch {
                    runCatching { session.runOnReady { moveCursorPos(getRawCaret()) } }
                }
            }
        }
        builder.toggle(display, "显示声韵母", prefs.showFinals) { prefs.showFinals = it; rerender() }
        if (prefs.showFinals) {
            val labels = listOf("下方小字", "韵母为主", "四角标注")
            builder.row(display, "提示样式", labels[FlypyPrefs.STYLES.indexOf(prefs.hintStyle)]) {
                SettingsDialogs.choose(this, "声韵母提示", labels, FlypyPrefs.STYLES.indexOf(prefs.hintStyle)) {
                    prefs.hintStyle = FlypyPrefs.STYLES[it]
                    rerender()
                }
            }
            builder.body.addView(FlypyKeyboardMap(this, palette) { prefs.hintStyle }, LinearLayout.LayoutParams(-1, dp(180)))
        }
        val learning = builder.group()
        builder.row(learning, "键位图") { startActivity(Intent(this, FlypySettingsActivity::class.java).putExtra("keymap", true)) }
        builder.row(learning, "两键练习", "20 组") { startActivity(Intent(this, FlypyPracticeActivity::class.java)) }
        builder.row(learning, "更多公开输入方案", "来源、安装与管理") { startActivity(Intent(this, SchemaCatalogActivity::class.java)) }
    }

    private fun chooseSchema(target: String) {
        if (busy) return
        busy = true
        message = ""
        rerender()
        tasks.launch {
            val layout = SmartInputPrefs(this@FlypySettingsActivity)
            val oldLayout = layout.layout
            var selectedTarget = false
            try {
                val changed = session.runOnReady {
                    val selected = enabledSchemata().map { it.id }
                    if (target !in selected) {
                        check(setEnabledSchemata((selected + target).distinct().toTypedArray())) { "无法启用方案" }
                        deploy()
                    }
                    if (target == FlypyLayout.SCHEMA_ID) layout.layout = "qwerty"
                    check(selectSchema(target)) { "方案尚未部署完成，请稍后重试" }
                    check(selectedSchemaId() == target) { "方案尚未切换，请重试" }
                    selectedTarget = true
                    clearComposition()
                    setRuntimeOption("ascii_mode", false)
                    SmartLanguageOptions.apply(this, SmartInputPrefs(this@FlypySettingsActivity))
                    selectedSchemaId()
                }
                schema = changed
                message = if (target == FlypyLayout.SCHEMA_ID && oldLayout == "t9") "已切换到小鹤双拼与全键盘" else "已切换"
            } catch (error: Exception) {
                if (!selectedTarget) layout.layout = oldLayout
                if (error is CancellationException) throw error
                message = error.message ?: "切换失败，请稍后重试"
            } finally {
                busy = false
                if (!isDestroyed) rerender()
            }
        }
    }

    override fun onDestroy() {
        tasks.cancel()
        RimeDaemon.destroySession(sessionName)
        super.onDestroy()
    }
}
