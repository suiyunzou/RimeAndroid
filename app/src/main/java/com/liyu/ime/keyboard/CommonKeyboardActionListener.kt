/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

import android.app.Dialog
import android.content.Intent
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.liyu.ime.R
import com.liyu.core.KeyModifiers
import com.liyu.core.RimeApi
import com.liyu.core.Rime
import com.liyu.core.RimeConfig
import com.osfans.trime.core.RimeKeyEvent
import com.liyu.daemon.RimeSession
import com.liyu.daemon.launchOnReady
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.theme.ColorManager
import com.liyu.data.theme.Theme
import com.liyu.data.theme.ThemeManager
import com.liyu.data.theme.model.LiquidKeyboard
import com.liyu.ime.clipboard.ClipboardWindow
import com.liyu.ime.smart.*
import com.liyu.ime.segments.SegmentsWindow
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.ime.dialog.EnabledSchemaPickerDialog
import com.liyu.ime.switches.SwitchOptionWindow
import com.liyu.ime.symbol.LiquidWindow
import com.liyu.ime.window.BoardWindowManager
import com.liyu.ui.main.settings.ColorPickerDialog
import com.liyu.ui.main.settings.SoundEffectPickerDialog
import com.liyu.ui.main.settings.ThemePickerDialog
import com.liyu.util.AppUtils
import com.liyu.util.InputMethodUtils
import com.liyu.util.buildIntentFromAction
import com.liyu.util.buildIntentFromArgument
import com.liyu.util.customFormatDateTime
import com.liyu.util.isAsciiPrintable
import com.liyu.util.toast
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import splitties.systemservices.clipboardManager
import splitties.systemservices.inputMethodManager
import timber.log.Timber

class CommonKeyboardActionListener(override val di: DI) : DIAware {

    private val context: ContextThemeWrapper by instance()
    private val service: TrimeInputMethodService by instance()
    private val theme: Theme by instance()
    private val rime: RimeSession by instance()
    private val windowManager: BoardWindowManager by instance()
    private val keyboardWindow: KeyboardWindow by instance()
    private val liquidWindow: LiquidWindow by instance()
    private val inputBar: com.liyu.ime.bar.InputBarDelegate by instance()

    private val prefs = AppPrefs.defaultInstance()

    /**
     * 邻键改判开关（`SmartInputPrefs.neighborCommitEnabled`，默认关闭）。
     * 关闭时维持既有行为：只把邻键作为纠错提示交给原生侧，不改实际字母。
     */
    private val smartPrefs by lazy { SmartInputPrefs(context) }

    /** A single typed @ must visit the same processor as a hardware @ key.
     * Candidate, clipboard, and multi-character commits remain literal.
     *
     * 只有方案挂了原生 `liyu_local_rules` 时才把 `@` 送进组合区：那个方案同时被
     * `LocalRulesIntegration` 补了 `liyu_local_rules_processor` 与
     * `liyu_local_rules_segmentor`，`@` 会留在组合里出邮箱候选。没挂这个 translator 的
     * 方案（英文、普通方案）仍然直接上屏 `@`，不会出现一个按了没反应的键。
     */
    fun tryEmailCandidates(text: String): Boolean {
        if (text != "@" || !keyboardWindow.allowSmartInput || OfflinePrivacyPolicy.sensitiveEditor) return false
        val editor = service.currentInputEditorInfo ?: return false
        val connection = service.currentInputConnection ?: return false
        val sessionId = service.panelEditorSessionId
        service.postEditorJob {
            if (service.currentInputEditorInfo !== editor || service.currentInputConnection !== connection) return@postEditorJob
            val supported = !getRuntimeOption("ascii_mode") && RimeConfig.openSchema(schemaCached.schemaId).use { config ->
                config.getList("engine/translators", RimeConfig::getString).any {
                    it == "liyu_local_rules"
                }
            }
            if (!supported) {
                // English and ordinary schemas use a literal @ in this input job.
                if (statusCached.isComposing) commitComposition()
                Rime.enqueueEditorAction {
                    if (service.panelEditorSessionId == sessionId && service.currentInputEditorInfo === editor &&
                        service.currentInputConnection === connection) service.commitText("@")
                }
                return@postEditorJob
            }
            Rime.enqueueEditorAction {
                if (service.currentInputEditorInfo !== editor || service.currentInputConnection !== connection) return@enqueueEditorAction
                fun sendAt() {
                    service.postEditorJob send@{
                        if (service.currentInputEditorInfo !== editor || service.currentInputConnection !== connection) return@send
                        val handled = !getRuntimeOption("smart_sensitive_input") && processKey('@'.code)
                        if (!handled && statusCached.isComposing) commitComposition()
                        Rime.enqueueEditorAction {
                            if (service.currentInputEditorInfo === editor && service.currentInputConnection === connection && !handled) {
                                service.commitText("@")
                            }
                        }
                    }
                }
                // Symbol locking/panels would hide candidates or turn the next
                // letter into punctuation. Switch before processing @: changing
                // the keyboard's ASCII mode commits an existing composition.
                keyboardWindow.setFlickSymbolsLocked(false)
                keyboardWindow.switchKeyboard("default") {
                    if (service.currentInputEditorInfo !== editor || service.currentInputConnection !== connection) return@switchKeyboard
                    if (!windowManager.isAttached(keyboardWindow)) windowManager.attachWindow(KeyboardWindow)
                    sendAt()
                }
            }
        }
        return true
    }

    private fun showDialog(dialog: suspend (RimeApi) -> Dialog) {
        rime.launchOnReady { api ->
            service.lifecycleScope.launch {
                service.showDialog(dialog(api))
            }
        }
    }

    private fun showThemePicker() {
        showDialog { api ->
            ThemePickerDialog.build(service.lifecycleScope, context) {
                api.commitComposition()
            }
        }
    }

    private fun showColorPicker() {
        showDialog { api ->
            ColorPickerDialog.build(service.lifecycleScope, context) {
                api.commitComposition()
            }
        }
    }

    private fun showSoundEffectPicker() {
        SoundEffectPickerDialog.show(context)
    }

    private fun showEnabledSchemaPicker() {
        showDialog { api ->
            EnabledSchemaPickerDialog.build(api, service.lifecycleScope, context)
        }
    }

    private fun expandActiveText(input: String): String = if (input.matches(PLACEHOLDER_PATTERN)) {
        input.format(
            service.getActiveText(1),
            service.getActiveText(2),
            service.getActiveText(3),
            service.getActiveText(4),
        )
    } else {
        input
    }

    val listener by lazy {
        object : KeyboardActionListener {
            private fun toggleLanguage() {
                keyboardWindow.setFlickSymbolsLocked(false)
                service.changeKeyboardLanguage()
            }

            private fun togglePinyinLayout() {
                if (!keyboardWindow.allowT9LayoutSwitch) return
                val editor = service.currentInputEditorInfo ?: return
                val connection = service.currentInputConnection ?: return
                val session = service.panelEditorSessionId
                val layout = SmartInputPrefs(context)
                fun sameEditor() = service.panelEditorSessionId == session &&
                    service.currentInputEditorInfo === editor && service.currentInputConnection === connection

                service.postEditorJob {
                    if (!sameEditor()) return@postEditorJob
                    val ascii = getRuntimeOption("ascii_mode")
                    val useT9 = ascii || layout.layout != "t9"
                    if (useT9) {
                        val needsFullPinyin = statusCached.schemaId == FlypyLayout.SCHEMA_ID
                        if ((ascii || needsFullPinyin) && getRawInput().isNotEmpty() && !commitRawInput()) return@postEditorJob
                        if (!sameEditor()) return@postEditorJob
                        if (needsFullPinyin && !selectSchema("wanxiang")) {
                            Rime.enqueueEditorAction {
                                if (sameEditor()) Toast.makeText(service, "全拼方案尚未就绪，暂用全键盘", Toast.LENGTH_SHORT).show()
                            }
                            return@postEditorJob
                        }
                        if (getRuntimeOption("ascii_mode")) setRuntimeOption("ascii_mode", false)
                    }
                    Rime.enqueueEditorAction {
                        if (sameEditor() && keyboardWindow.allowT9LayoutSwitch) {
                            keyboardWindow.setFlickSymbolsLocked(false)
                            layout.layout = if (useT9) "t9" else "qwerty"
                            if (useT9) windowManager.attachWindow(T9Window(di))
                            else windowManager.attachWindow(KeyboardWindow)
                        }
                    }
                }
            }

            /**
             * 长按回车换行：先把未上屏的组合丢掉，再往编辑器写一个换行。
             *
             * 不走 Return 键码，否则「发送/搜索」这类编辑器动作会被触发，换行就出不来。
             */
            private fun lineBreak() {
                service.postEditorJob {
                    if (statusCached.isComposing) clearComposition()
                    service.commitText("\n")
                }
            }

            private fun smartCommit(text: String) {
                if (text.isEmpty()) return
                if (tryEmailCandidates(text)) return
                service.commitPanelText(text, isActive = { true }, pairPunctuation = keyboardWindow.allowPairPunctuation) { }
            }

            override fun showGlideCandidates(candidates: List<GlideDecoder.Candidate>, onChoose: (GlideDecoder.Candidate) -> Unit) = inputBar.showGlideCandidates(candidates, onChoose)
            override fun clearGlideCandidates() = inputBar.clearGlideCandidates()

            override fun onSmartAction(action: String) {
                service.typingPreviewControl()
                when {
                    action.startsWith("flick_symbol:") || action.startsWith("lock_flick_symbol:") || action.startsWith("locked_symbol:") -> {
                        val text = action.substringAfter(':')
                        if (tryEmailCandidates(text)) return
                        if (action.startsWith("lock_flick_symbol:")) keyboardWindow.setFlickSymbolsLocked(true)
                        val keyboard = KeyboardWindow.currentKeyboard
                        val revision = keyboard.flickSymbolsRevision
                        service.commitPanelText(text, isActive = { true }, pairPunctuation = keyboardWindow.allowPairPunctuation) { committed ->
                            if (!committed && KeyboardWindow.currentKeyboard === keyboard &&
                                keyboard.flickSymbolsRevision == revision) keyboardWindow.setFlickSymbolsLocked(false)
                        }
                    }
                    action.startsWith("text:") -> smartCommit(action.removePrefix("text:"))
                    action == CommonSmartActions.LINE_BREAK -> lineBreak()
                    action == CommonSmartActions.CLEAR_COMPOSITION -> service.postEditorJob {
                        if (statusCached.isComposing) clearComposition()
                    }
                    action == "action:clear_all" -> service.clearCompositionOrText()
                    // 连续上屏台账：清空/恢复只作用于本输入法自己写入的文本，详见 CommitSegmentRecord。
                    action == CommitSegmentRecord.CLEAR_ACTION -> service.clearCommittedSegments()
                    action == CommitSegmentRecord.RESTORE_ACTION -> service.restoreCommittedSegments()
                    action.startsWith("action:") -> ActionKeyDispatcher.execute(service.currentInputConnection, action)
                    else -> when (action) {
                        // 轮盘「设置」只打开应用首页，不带 ACTION_OPEN_HOME：
                        // 那个 action 会调用 SetupActivity.allowRePrompt() 让向导重弹，
                        // 在键盘里点设置不该被向导打断（其余 3 个设置出口保持不动）。
                        "settings" -> AppUtils.launchMainActivity(service)
                        "calculator" -> windowManager.attachWindow(CalculatorWindow(di))
                        "quotes" -> windowManager.attachWindow(BookQuoteWindow(di))
                        "symbols" -> windowManager.attachWindow(SymbolPadWindow(di))
                        // 详细符号页（底部一栏分类图标那页）：九宫格与混合数字页的「符号」键
                        // 用它，避免先落回混合页再多点一次。
                        "symbols_detail" -> windowManager.attachWindow(
                            SymbolPadWindow(di, SymbolPadMode.DETAIL),
                        )
                        "emoji_variants", "emoji_expand" -> attachEmojiWindow(emoticons = true)
                        "emoji" -> attachEmojiWindow()
                        "clipboard" -> handleClipboardWindow("smart")
                        "date", "time", "chinese_date", "weekday", "datetime", "lunar_date", "lunar_datetime" -> smartCommit(com.liyu.ime.smart.RadialMenuView.formatTimeAction(action))
                        "traditional" -> toggleTraditional()
                        "toggle_language" -> toggleLanguage()
                        "toggle_pinyin_layout" -> togglePinyinLayout()
                        "ime_picker" -> inputMethodManager.showInputMethodPicker()
                        "english" -> service.changeKeyboardLanguage(targetAscii = true)
                        "t9" -> windowManager.attachWindow(T9Window(di))
                    }
                }
            }

            private fun toggleTraditional() {
                val schemaId = rime.run { schemaCached.schemaId }
                val change = SpaceKeyLabel.beginToggle(schemaId)
                if (change == null) {
                    Toast.makeText(service, "当前方案「$schemaId」没有简繁开关", Toast.LENGTH_SHORT).show()
                    return
                }
                keyboardWindow.refreshSpaceLabel()
                val job = service.postRimeJob {
                    try {
                        SmartLanguageOptions.setTraditional(this, change)
                    } catch (error: IllegalStateException) {
                        service.lifecycleScope.launch {
                            Toast.makeText(service, error.message ?: "无法切换简繁", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                job.invokeOnCompletion {
                    service.lifecycleScope.launch {
                        SpaceKeyLabel.finish(change)
                        keyboardWindow.refreshSpaceLabel()
                    }
                }
            }

            override fun onPress(keyEventCode: Int) {
                InputFeedbackManager.run {
                    keyPressSound(keyEventCode)
                    keyPressSpeak(keyEventCode)
                }
            }

            override fun onAction(action: KeyAction) = handleAction(action, null)

            override fun onEdgeTap(
                action: KeyAction,
                alternateKeyCode: Int,
                substitute: Boolean,
                edgeCost: Int,
            ) = handleAction(action, alternateKeyCode, substitute, edgeCost)

            private fun handleAction(
                action: KeyAction,
                alternateKeyCode: Int?,
                substitute: Boolean = false,
                edgeCost: Int = 0,
            ) {
                val keyboard = KeyboardWindow.currentKeyboard
                val text = action.getText(keyboard)
                // 软键盘的空格是 `send: space`，走 text 通道（onText → simulateKeySequence）
                // 直接进引擎，不经过 dispatchKey。这里先问一次改写判定：高亮行被大小写归一
                // 顶替过时，空格与点选提交同一段文字；没有改写时原样走 text 通道，行为不变。
                // 大写混排期间 ⇧ 是锁定态（`action.code` 仍是空格、`text` 可能为空），
                // 所以两种形态都算空格。
                val spaceLike = action.commit.isEmpty() &&
                    (text == " " || action.code == KeyEvent.KEYCODE_SPACE)
                if (spaceLike && rime.run { statusCached.isComposing }) {
                    val corrected = service.spaceCommitOverride()
                    if (corrected != null) {
                        com.liyu.ime.smart.FastTypeTrace.log(
                            "space commit corrected \"${corrected.take(12)}\"",
                        )
                        service.commitTextDroppingComposition(corrected)
                        return
                    }
                }
                val shouldHandle = when {
                    action.commit.isNotEmpty() -> {
                        if (tryEmailCandidates(action.commit)) {
                            // The Rime processor owns the email candidate composition.
                        } else service.commitPanelText(action.commit, isActive = { true },
                            pairPunctuation = keyboardWindow.allowPairPunctuation, pairOnlyWhenIdle = true) { }
                        false
                    }

                    text.isNotEmpty() -> {
                        if (keyboard.isOnlyShiftOn && action.modifier == 0 &&
                            action.code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z &&
                            text.length == 1 && text[0] in 'A'..'Z' &&
                            rime.run { schemaCached.schemaId == "wanxiang" }
                        ) {
                            service.postEditorJob {
                                if (!processVerbatimLetter(text.single())) simulateKeySequence(text)
                            }
                        } else {
                            onText(text)
                        }
                        false
                    }

                    else -> true
                }

                if (shouldHandle) {
                    when (action.code) {
                        KeyEvent.KEYCODE_EISU, KeyEvent.KEYCODE_FUNCTION, KeyEvent.KEYCODE_SETTINGS,
                        KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_VOICE_ASSIST,
                        KeyEvent.KEYCODE_LANGUAGE_SWITCH -> service.typingPreviewControl()
                    }
                    when (action.code) {
                        KeyEvent.KEYCODE_SWITCH_CHARSET -> handleSwitchCharset(action)
                        KeyEvent.KEYCODE_EISU -> openNumberPage(action.select)
                        KeyEvent.KEYCODE_LANGUAGE_SWITCH -> handleLanguageSwitch(action)
                        KeyEvent.KEYCODE_FUNCTION -> handleFunctionCommand(action)
                        KeyEvent.KEYCODE_SETTINGS -> handleSettings(action)
                        KeyEvent.KEYCODE_PROG_RED -> showColorPicker()
                        KeyEvent.KEYCODE_MENU -> showEnabledSchemaPicker()
                        KeyEvent.KEYCODE_VOICE_ASSIST -> switchToVoiceInputMethod()
                        else -> handleDefaultKeyAction(action, alternateKeyCode, substitute, edgeCost)
                    }
                }
            }

            /**
             * 123 键打开数字与符号页。
             *
             * 顺序按参考机：123 先进**混合数字 / 符号页**（`SymbolPadWindow` 的首页：`1`–`0`
             * 那两行、中间标点行、底行 `← 😊 12/34 空格 回车`），再从该页的 `12/34` 进九宫格
             * 数字面板（`NumberPadWindow`）。九宫格的 `符号` 键进详细符号页，所以这两页之间
             * 来回都不需要经过字母页。
             *
             * 仍走主题键盘页的只有两条回退路径：横屏悬浮面板（换 board 会把面板整块 detach 掉，
             * 只能在同窗口切页）与主题缺九宫格页（老主题、被改过的主题副本）。
             */
            private fun openNumberPage(requested: String) {
                val target = numberPageTarget(requested)
                if (NumberPageLayout.isT9NumberKeyboardId(target)) {
                    // 悬浮面板是独立窗口：换 board 会先把面板 detach 掉，实测点 123 整块键盘
                    // 消失。悬浮态改在同一窗口内切到横排数字页：窗口、面板、拖动位置都不动。
                    if (isFloatingPanelScene()) {
                        keyboardWindow.switchKeyboard(NumberPageLayout.ROW_KEYBOARD)
                        return
                    }
                    windowManager.attachWindow(SymbolPadWindow(di))
                    return
                }
                keyboardWindow.switchKeyboard(target)
            }

            /** 横屏悬浮：布局/页切换必须留在同一个 board 窗口内（换窗口会丢面板）。 */
            private fun isFloatingPanelScene(): Boolean =
                context.resources.configuration.orientation ==
                    android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
                    LandscapeShapeState.current() == LandscapeShape.FLOATING

            private fun numberPageTarget(requested: String): String {
                if (requested != NumberPageLayout.ROW_KEYBOARD) return requested
                val input = SmartInputPrefs(context)
                return NumberPageLayout.keyboard(input.numberPageZero, theme.presetKeyboards.keys)
            }

            private fun handleSwitchCharset(action: KeyAction) {
                val option = action.toggle.ifEmpty { return }

                if (option == "ascii_mode") {
                    keyboardWindow.setFlickSymbolsLocked(false)
                    service.changeKeyboardLanguage()
                } else service.postEditorJob {
                    setRuntimeOption(option, !getRuntimeOption(option))
                }
            }

            private fun handleLanguageSwitch(action: KeyAction) {
                // Existing installed reference themes already bind the globe to
                // LANGUAGE_SWITCH. Keep that keycode for its icon/footer geometry.
                if (theme.isIosStyle && action.select.isEmpty()) {
                    toggleLanguage()
                    return
                }
                when {
                    action.select == ".next" -> service.switchToNextIme()
                    action.select.isNotEmpty() -> service.switchToPrevIme()
                    else -> inputMethodManager.showInputMethodPicker()
                }
            }

            private fun handleFunctionCommand(action: KeyAction) {
                val arg = expandActiveText(action.option)

                when (action.command) {
                    "smart_input" -> onSmartAction(arg)
                    "liquid_keyboard" -> handleLiquidKeyboard(arg)
                    "menu_keyboard" -> windowManager.attachWindow(SwitchOptionWindow(di))
                    "clipboard_window" -> handleClipboardWindow(arg)
                    "set_color_scheme" -> handleColorScheme(arg)
                    "set_theme" -> handleTheme(arg)
                    "broadcast" -> service.sendBroadcast(Intent(arg))
                    "clipboard" -> handleClipboard()
                    "commit" -> service.commitText(arg)
                    "date" -> service.commitText(customFormatDateTime(arg))
                    "run" -> handleRunCommand(arg)
                    "apply" -> handleApplyCommand(arg)
                    "share_text" -> service.shareText()
                    "select_candidate" -> handleSelectCandidate(arg)
                    "switch_hide_key_symbol" -> switchHideKeySymbol()
                    "switch_hide_key_hint" -> switchHideKeyHint()
                    else -> handleIntentAction(action.command, arg)
                }
            }

            private fun handleLiquidKeyboard(arg: String) {
                if (keyboardWindow.allowSmartInput && theme.isIosStyle && arg in setOf("emoji", "表情")) {
                    attachEmojiWindow()
                    return
                }
                // for compatibility
                if (arg == "剪贴" || arg == "clipboard") {
                    if (keyboardWindow.allowSmartInput && theme.isIosStyle) handleClipboardWindow("smart")
                    else windowManager.attachWindow(ClipboardWindow(di))
                    return
                }
                val liquidTagList = theme.liquidKeyboard.getTagList()
                // A command may use the stable section id while its tab name is localized.
                // Keep legacy label/type matching first for existing themes.
                val index = liquidTagList.indexOfFirst { tag ->
                    tag.label == arg || runCatching {
                        LiquidKeyboard.DataType.valueOf(arg.uppercase())
                    }.getOrNull() == tag.type
                }.takeIf { it >= 0 } ?: theme.liquidKeyboard.keyboards.indexOfFirst { it.id == arg }

                if (index >= 0) {
                    windowManager.attachWindow(LiquidWindow)
                    liquidWindow.setDataByIndex(index)
                } else {
                    windowManager.attachWindow(KeyboardWindow)
                }
            }

            /**
             * 表情面板的唯一入口。
             *
             * 安全输入（密码框 / 应用声明“不用于个性化学习”）下不给开：表情是明文候选，
             * 而且面板会把选中的表情记进「最近使用」。符号面板不受影响——密码里常要打
             * `!@#$` 这类特殊字符，那是必要能力。
             */
            private fun attachEmojiWindow(emoticons: Boolean = false) {
                if (OfflinePrivacyPolicy.sensitiveEditor) {
                    Toast.makeText(service, "安全输入下不提供表情", Toast.LENGTH_SHORT).show()
                    return
                }
                windowManager.attachWindow(ReferenceEmojiWindow(di, emoticons))
            }

            private fun handleClipboardWindow(arg: String) {
                if (arg == "smart" && OfflinePrivacyPolicy.sensitiveEditor) {
                    windowManager.attachWindow(SegmentsWindow(di, ""))
                    return
                }
                if (arg != "history" && arg != "1") {
                    val latest = runCatching {
                        com.liyu.util.ClipboardText.firstOrNull(service, clipboardManager.primaryClip)?.toString()
                    }.getOrNull()
                    if (!latest.isNullOrEmpty() || arg == "smart") {
                        windowManager.attachWindow(SegmentsWindow(di, latest.orEmpty()))
                        return
                    }
                }
                val tabIndex = arg.toIntOrNull()?.coerceIn(0, 1) ?: 0
                windowManager.attachWindow(ClipboardWindow(di, tabIndex))
            }

            private fun handleColorScheme(arg: String) {
                if (arg in ThemeManager.activeTheme.presetColorSchemes) {
                    ColorManager.setColorScheme(arg)
                }
            }

            private fun handleTheme(arg: String) {
                if (arg.isEmpty()) {
                    // 参数为空时，刷新当前主题
                    val themeId = ThemeManager.prefs.selectedTheme.getValue()
                    service.lifecycleScope.launch { ThemeManager.selectTheme(themeId) }
                } else {
                    // 通过主题名称查找对应的配置ID并切换主题
                    ThemeManager.getAllThemes()
                        .find { it.name.equals(arg, ignoreCase = true) }?.let { item ->
                            service.lifecycleScope.launch { ThemeManager.selectTheme(item.configId) }
                        }
                }
            }

            private fun handleClipboard() {
                com.liyu.util.ClipboardText.firstOrNull(service, clipboardManager.primaryClip)
                    ?.let { service.commitText(it.toString()) }
            }

            private fun handleRunCommand(arg: String) {
                buildIntentFromArgument(arg)?.let { intent ->
                    // Keep existing themes working while the height editor now lives in this app.
                    // The reference editor writes smart_input.reference_keyboard_height, the value
                    // the keyboard actually reads; the old HeightActivity profile has no reader.
                    if (intent.component?.packageName == "local.trime.heighteditor" &&
                        intent.component?.className == "local.trime.heighteditor.HeightLaunchActivity"
                    ) {
                        intent.setClass(service, com.liyu.ime.smart.ReferenceHeightActivity::class.java)
                    }
                    intent.flags = if (intent.component?.packageName == service.packageName &&
                        intent.action == "${service.packageName}.OPEN_LOCAL_RULES"
                    ) {
                        Intent.FLAG_ACTIVITY_NEW_TASK
                    } else {
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY
                    }
                    service.startActivity(intent)
                }
            }

            private fun handleApplyCommand(arg: String) {
                when (arg) {
                    "DEPLOY" -> {
                        Timber.i("try to start maintenance via command ...")
                        rime.launchOnReady { api -> api.deploy() }
                    }

                    "SYNC_USER_DATA" -> {
                        Timber.i("try to sync rime user data via command ...")
                        rime.launchOnReady { api -> api.syncUserData() }
                    }

                    "UPDATE_CONFIG" -> {
                        Timber.i("try to update rime config via command ...")
                        rime.launchOnReady { api ->
                            api.updateConfig()
                            service.lifecycleScope.launch {
                                Toast.makeText(service, R.string.done, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    else -> Timber.w("Unknown apply method: $arg")
                }
            }

            private fun handleIntentAction(command: String, arg: String) {
                buildIntentFromAction(command, arg)?.let { intent ->
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY
                    // Unhandled legacy commands (e.g. switch_hide_key_symbol) resolve to no
                    // activity; ignore instead of crashing the IME.
                    runCatching { service.startActivity(intent) }
                }
            }

            private fun handleSelectCandidate(arg: String) {
                val index = arg.toIntOrNull() ?: return
                service.selectCandidateByMenuIndex(index)
            }

            private fun switchHideKeySymbol() {
                val preference = prefs.keyboard.hideKeySymbol
                preference.setValue(!preference.getValue())
            }

            private fun switchHideKeyHint() {
                val preference = prefs.keyboard.hideKeyHint
                preference.setValue(!preference.getValue())
            }

            private fun handleSettings(action: KeyAction) {
                when (action.option) {
                    "theme" -> showThemePicker()
                    "color" -> showColorPicker()
                    "schema" -> AppUtils.launchMainToSchemaList(context)
                    "sound" -> showSoundEffectPicker()
                    else -> AppUtils.launchMainActivity(service)
                }
            }

            private fun switchToVoiceInputMethod() {
                // On-device sherpa-onnx overlay; the service owns the panel and
                // requests RECORD_AUDIO from an activity, never from here.
                service.toggleVoiceInput()
            }

            private fun handleDefaultKeyAction(
                action: KeyAction,
                alternateKeyCode: Int?,
                substitute: Boolean = false,
                edgeCost: Int = 0,
            ) {
                val shouldHookShiftKey = when {
                    prefs.keyboard.hookShiftSpace.getValue() && action.code == KeyEvent.KEYCODE_SPACE -> true
                    prefs.keyboard.hookShiftNum.getValue() && action.code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> true
                    prefs.keyboard.hookShiftSymbol.getValue() && action.code in KeyEvent.KEYCODE_GRAVE..KeyEvent.KEYCODE_SLASH -> true
                    prefs.keyboard.hookShiftSymbol.getValue() && action.code in setOf(KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD) -> true
                    else -> false
                }

                if (action.modifier == 0 && KeyboardWindow.currentKeyboard.isOnlyShiftOn && shouldHookShiftKey) {
                    onKey(action.code, 0)
                    return
                }

                val modifier = when {
                    action.modifier == 0 -> KeyboardWindow.currentKeyboard.modifier

                    (action.modifier and KeyEvent.META_CTRL_ON) != 0 && isNavigationKey(action.code) ->
                        action.modifier or KeyboardWindow.currentKeyboard.modifier

                    else -> action.modifier
                }

                dispatchKey(action.code, modifier, alternateKeyCode, substitute, edgeCost)
            }

            private fun isNavigationKey(keyCode: Int): Boolean = keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT ||
                keyCode == KeyEvent.KEYCODE_MOVE_HOME ||
                keyCode == KeyEvent.KEYCODE_MOVE_END

            override fun onKey(keyEventCode: Int, metaState: Int) = dispatchKey(keyEventCode, metaState, null)

            private fun dispatchKey(
                keyEventCode: Int,
                metaState: Int,
                alternateKeyCode: Int?,
                substitute: Boolean = false,
                edgeCost: Int = 0,
            ) {
                com.liyu.ime.smart.FastTypeTrace.log("onKey code=$keyEventCode meta=$metaState")
                com.liyu.ime.smart.FluencyMetrics.noteKey()
                if (keyEventCode == KeyEvent.KEYCODE_DEL) {
                    com.liyu.ime.smart.TypingBlackBox.noteTouchKey(seq = 0, code = "DEL")
                } else if (keyEventCode in KeyEvent.KEYCODE_DPAD_LEFT..KeyEvent.KEYCODE_DPAD_RIGHT) {
                    com.liyu.ime.smart.TypingBlackBox.noteCursorMove()
                }
                // An uppercase letter key (e.g. from `{x: A}`) is passed to
                // rime as the uppercase keysym with Shift, matching what a
                // physical keyboard reports via the unicode char, so that
                // rime commits the uppercase letter in ascii mode as well.
                // The generated reverse mapping would otherwise resolve e.g.
                // KEYCODE_A to the lowercase name "a" (XK_a).
                val value =
                    if (metaState and KeyEvent.META_SHIFT_ON != 0 &&
                        keyEventCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z
                    ) {
                        'A'.code + (keyEventCode - KeyEvent.KEYCODE_A) // XK_A..XK_Z
                    } else {
                        val name = KeyCode.codeToKeyName(keyEventCode) ?: "VoidSymbol"
                        RimeKeyEvent.getKeycodeByName(name)
                    }
                val m = if (keyEventCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_EQUALS) {
                    metaState or KeyEvent.META_NUM_LOCK_ON
                } else {
                    metaState
                }
                val modifiers = KeyModifiers.fromMetaState(m).modifiers
                val letter = if (m == 0 && keyEventCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z &&
                    value in 'a'.code..'z'.code) value.toChar() else null
                // Wanxiang reserves v as a recognizer prefix. Keep its usual processor path.
                if (letter != null && letter != 'v') {
                    val alternate = alternateKeyCode?.takeIf { code ->
                        code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z && code != keyEventCode &&
                            keyboardWindow.allowSmartInput && !OfflinePrivacyPolicy.sensitiveEditor &&
                            rime.run { statusCached.schemaId == "wanxiang" && !statusCached.isAsciiMode }
                    }?.let { 'a' + (it - KeyEvent.KEYCODE_A) }
                    // The adjacent letter becomes the typed letter only when the touch
                    // layer proved the finger landed on the shared key boundary **and**
                    // the experimental switch is on; the key that owned the DOWN point
                    // stays as its correction hint, so the native repair channel keeps
                    // the same symmetric evidence. The switch is off by default: on the
                    // recorded device session the engine's sentence model already ranked
                    // the intended word first, and 3 of 5 edge samples were the primary
                    // key, so geometry alone is observation data, not a verdict.
                    val typed = com.liyu.ime.smart.PinyinNeighborCommit.typedLetter(
                        letter, alternate, substitute, smartPrefs.neighborCommitEnabled,
                    )
                    if (typed != letter) {
                        // The hint is now the *reverse* of the pair the touch layer
                        // priced (it says "maybe the original key after all"), so
                        // carrying the cost over would invert its meaning. Send none.
                        service.postPinyinLetter(typed, letter)
                        return
                    }
                    service.postPinyinLetter(letter, alternate, edgeCost)
                    return
                }
                val pairBackspace = keyEventCode == KeyEvent.KEYCODE_DEL && metaState == 0 && keyboardWindow.allowPairPunctuation
                val pairOpening = if (keyboardWindow.allowPairPunctuation &&
                    metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK) == 0
                ) {
                    val char = com.liyu.util.virtualKeyCharacterMap.get(keyEventCode, metaState)
                    char.takeIf { it in 1..Char.MAX_VALUE.code }?.toChar()?.takeIf { it in PairPunctuationHandler.pairs }
                } else null
                service.postEditorJob(previewLetter = letter) {
                    if (!statusCached.isComposing && (pairBackspace || pairOpening != null) && service.editAfterRimeMessages { connection ->
                            if (pairBackspace) PairPunctuationHandler.handleBackspace(connection)
                            else PairPunctuationHandler.insertPair(connection, checkNotNull(pairOpening))
                        }) return@postEditorJob
                    if (service.hookKeyboard(keyEventCode, m)) {
                        Timber.d("handleKey: hook")
                        return@postEditorJob
                    }
                    // 空格与点选必须提交同一段文字：高亮行被「大小写归一」顶替过时，
                    // 显示的是 MacBook，就不能让引擎把 MACBOOK 写上屏。没有改写时
                    // 返回 null，空格照旧走 processKey（无组合时的空格上屏等语义不变）。
                    // 软键盘的空格走 text 通道（见 handleAction），这里兜住
                    // `hookShiftSpace` 与按键直发这两条路径。⇧ 锁定是混排打字后的常态，
                    // 只带 shift 的空格也算普通空格。
                    val plainSpace = keyEventCode == KeyEvent.KEYCODE_SPACE &&
                        (metaState == 0 || metaState == KeyEvent.META_SHIFT_ON)
                    if (plainSpace && statusCached.isComposing) {
                        val corrected = service.spaceCommitOverride()
                        if (corrected != null) {
                            com.liyu.ime.smart.FastTypeTrace.log(
                                "space commit corrected \"${corrected.take(12)}\"",
                            )
                            service.commitTextDroppingComposition(corrected)
                            return@postEditorJob
                        }
                    }
                    if (processKey(value, modifiers)) {
                        Timber.d("handleKey: processKey")
                        return@postEditorJob
                    }
                    if (AppUtils.launchKeyCategory(service, keyEventCode)) {
                        Timber.d("handleKey: openCategory")
                        return@postEditorJob
                    }
                    // other special cases
                    if (keyEventCode == KeyEvent.KEYCODE_BACK) {
                        service.requestHideSelf(0)
                    }
                }
            }

            override fun onText(input: String) {
                if (input.isEmpty()) return
                val opening = input.singleOrNull()
                if (opening != null && opening in PairPunctuationHandler.pairs && keyboardWindow.allowPairPunctuation) {
                    service.postEditorJob {
                        if (!statusCached.isComposing && service.editAfterRimeMessages { PairPunctuationHandler.insertPair(it, opening) }) {
                            return@postEditorJob
                        }
                        if (opening.isAsciiPrintable()) simulateKeySequence(input)
                        else {
                            if (statusCached.isComposing) commitComposition()
                            service.editAfterRimeMessages {
                                service.commitText(input)
                                true
                            }
                        }
                    }
                    return
                }
                Timber.d("onText: $input")
                if (!input[0].isAsciiPrintable()) {
                    service.postEditorJob { if (statusCached.isComposing) commitComposition() }
                }

                val escaped = input.replace("{}", "{braceleft}{braceright}")
                var i = 0
                while (i < escaped.length) {
                    val value = when (val match = TEXT_INPUT_PATTERN.matchEntire(escaped.substring(i))) {
                        match if (match != null) -> match.groupValues[1]
                        else -> escaped[i].toString()
                    }

                    service.postEditorJob {
                        if (value.run { startsWith('{') && endsWith('}') }) {
                            val token = value.removeSurrounding("{", "}")
                            onAction(theme.resolveAction(token))
                        } else if (!value[0].isAsciiPrintable()) {
                            service.editAfterRimeMessages {
                                service.commitText(value)
                                true
                            }
                        } else {
                            simulateKeySequence(value)
                        }
                    }

                    i += value.length
                }
            }
        }
    }

    companion object {
        /**
         * Regex for combined key events.
         * group(1) captures either:
         *   - a plain prefix (optionally preceded by {Escape}) from the left branch,
         *   - or a standalone {xxx} block from the right branch.
         * The trailing .* consumes the rest of the input without affecting group(1).
         */
        private val TEXT_INPUT_PATTERN = """^((?:\{Escape\})?[^{}]+|\{[^{}]+\}).*$""".toRegex()

        private val PLACEHOLDER_PATTERN = Regex(".*(%([1-4]\\$)?s).*")
    }
}
