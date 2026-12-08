/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main.settings

import android.text.InputType
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.liyu.data.db.ClipboardHelper
import com.liyu.data.db.ClipboardTextRules
import com.liyu.data.prefs.AppPrefs
import com.liyu.ime.R
import com.liyu.ime.smart.SmartKeyboardPreview
import com.liyu.ui.main.clipboard.ClipboardHistoryActions
import com.liyu.ui.settingskit.DelegateSettingsPageFragment
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsDialogs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class ClipboardSettingsFragment : DelegateSettingsPageFragment(AppPrefs.defaultInstance().clipboard) {
    private var restoring = false
    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || restoring) return@registerForActivityResult
        restoring = true
        viewLifecycleOwner.lifecycleScope.launch {
            val message = try {
                val result = ClipboardHelper.restoreHistory(uri)
                "原有 ${result.before} 条，新增 ${result.added} 条，现有 ${result.total} 条。\n历史容量：${result.capacity} 条未置顶记录。"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "无法读取或合并这份备份。现有历史记录已保留。"
            } finally {
                restoring = false
            }
            SettingsDialogs.info(requireContext(), "剪贴板备份", message)
        }
    }

    override fun sections() =
        listOf(
            Section(
                "存储与记录",
                listOf(
                    AppPrefs.Clipboard.CLIPBOARD_LISTENING,
                    AppPrefs.Clipboard.CLIPBOARD_LIMIT,
                ),
            ),
            Section(
                "交互与提示",
                listOf(
                    // 「复制后提示」由 buildExtra 里的动效卡片呈现（说明 + 开关 + 预览）。
                    AppPrefs.Clipboard.CLIPBOARD_SUGGESTION_TIMEOUT,
                    AppPrefs.Clipboard.CLIPBOARD_RETURN_AFTER_PASTE,
                ),
            ),
        )

    /** Both rule editors are regular expressions, so one row picks between them. */
    private fun editRules(compare: Boolean) {
        val prefs = AppPrefs.defaultInstance().clipboard
        val key = if (compare) AppPrefs.Clipboard.CLIPBOARD_COMPARE_RULES else AppPrefs.Clipboard.CLIPBOARD_OUTPUT_RULES
        val delegate = if (compare) prefs.clipboardCompareRules else prefs.clipboardOutputRules
        SettingsDialogs.text(
            context = requireContext(),
            title = if (compare) "剪贴板去重规则" else "剪贴板过滤规则",
            initial = delegate.getValue(),
            hint = "每行一个正则表达式",
            multiline = true,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            message = if (compare) {
                "每行一个正则。匹配部分不参与去重，历史记录保留最近复制的完整原文。留空使用原文去重。"
            } else {
                "每行一个正则。整条文本匹配任一规则时不加入历史，留空关闭过滤。"
            },
            validate = { value -> if (ClipboardTextRules.parse(value) == null) "正则表达式有误，请检查后保存" else null },
        ) { value ->
            delegate.setValue(value)
            prefs.notifyChange(key)
        }
    }

    override fun buildExtra(builder: SettingsBuilder) {
        // 复制后提示：这一项的效果是「复制完，候选行冒出一条粘贴建议」，光看开关看不出来。
        // 卡片上半是标题、一句人话和开关，下半循环播放这条建议滑进候选行的样子。
        val prefs = AppPrefs.defaultInstance().clipboard
        val suggestion = prefs.clipboardSuggestion.getValue()
        val preview =
            SmartKeyboardPreview(requireContext()).apply {
                dark = palette.dark
                isClickable = false
                isFocusable = false
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                showCandidates = true
                showBottomBar = false
                showGestureHints = false
                layoutOverride = "qwerty"
                contentDescription = "复制后提示动态预览"
            }
        preview.setMotion(SmartKeyboardPreview.MotionDemo.CLIPBOARD_HINT, suggestion)
        builder.space(12)
        builder.section("复制后提示")
        builder.motionCard(
            title = "复制后提示",
            summary = "复制后候选行出现粘贴建议",
            value = suggestion,
            preview = preview,
        ) { checked ->
            prefs.clipboardSuggestion.setValue(checked)
            prefs.notifyChange(AppPrefs.Clipboard.CLIPBOARD_SUGGESTION)
        }

        builder.space(12)
        builder.section("过滤与清理")
        builder.group().let { card ->
            builder.row(card, "高级过滤规则", summary = "按正则去重或过滤，通常无需修改") {
                SettingsDialogs.choose(
                    context = requireContext(),
                    title = "高级过滤规则",
                    labels = listOf("去重规则", "过滤规则"),
                    selected = 0,
                ) { index -> editRules(index == 0) }
            }
            builder.row(card, "从备份恢复历史", summary = "合并文字备份，保留现有记录") {
                if (!restoring) openBackup.launch(arrayOf("application/zip", "application/octet-stream"))
            }
            builder.row(card, "清空历史记录", summary = "包括置顶记录") {
                ClipboardHistoryActions.confirmClear(requireActivity())
            }
        }
        builder.space(8)
        builder.note("历史只存本机；清空不删系统剪贴板。")
    }

    override fun onStop() {
        // 离开本页即停表；回到前台时页面会重建，预览自动重新开始。
        // 用 view 判空代替 `::builder.isInitialized`：builder 是基类的 lateinit，子类拿不到
        // 它的 backing field，而 onCreateView 之前 view 一定为空。
        if (view != null) builder.stopMotionPreviews()
        super.onStop()
    }
}
