/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.activityViewModels
import com.liyu.daemon.RimeDaemon
import com.liyu.daemon.launchOnReady
import com.liyu.ime.BuildConfig
import com.liyu.ime.R
import com.liyu.ime.smart.FastTypeTrace
import com.liyu.ime.smart.FluencyMetrics
import com.liyu.ime.smart.SmartInputPrefs
import com.liyu.ime.smart.SmartLanguageOptions
import com.liyu.ime.smart.TypingBlackBox
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsPageFragment
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.util.AppUtils
import com.liyu.util.Logcat

/**
 * 「诊断」页面：全链路打字黑匣子、流畅度统计与日志导出。
 *
 * 数据集不再铺在页面上：每一组只留一行状态，完整内容进 ⓘ 弹窗。采集型开关与实验项在这里，
 * 但只有 debug 构建展示入口（见 MoreSettingsFragment）。
 */
class DeveloperFragment : SettingsPageFragment() {
    private val viewModel: MainViewModel by activityViewModels()

    private fun pushLanguageOptions(ctx: Context) {
        val prefs = SmartInputPrefs(ctx)
        RimeDaemon.getFirstSessionOrNull()?.launchOnReady { api ->
            SmartLanguageOptions.apply(api, prefs)
        }
    }

    override fun buildPage(builder: SettingsBuilder) {
        val ctx = requireContext()
        val prefs = SmartInputPrefs(ctx)
        TypingBlackBox.syncFromPrefs(ctx)

        builder.space(12)
        builder.section("状态与数据")
        builder.group().let { card ->
            builder.infoRow(card, "黑匣子", TypingBlackBox.summaryLine()) {
                details(ctx, "黑匣子状态", TypingBlackBox.summary())
            }
            builder.infoRow(card, "流畅度", FluencyMetrics.summaryLine()) {
                details(ctx, "流畅度与触控时序", FluencyMetrics.summary())
            }
            builder.row(card, "立即记入当前最近 3 轮") {
                val msg = TypingBlackBox.captureManualReport("dev_page_manual")
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                rerender()
            }
            builder.row(card, "复制 JSONL 真实数据集") {
                val jsonl = TypingBlackBox.exportJsonLines(includeAllRingRounds = true)
                if (jsonl.isBlank()) {
                    Toast.makeText(ctx, "当前暂无采集到的打字数据集", Toast.LENGTH_SHORT).show()
                } else {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("rime_typing_dataset_jsonl", jsonl))
                    val lineCount = jsonl.lines().count { it.isNotBlank() }
                    Toast.makeText(ctx, "已复制 $lineCount 条 JSONL 回合数据到剪贴板", Toast.LENGTH_SHORT).show()
                }
            }
            builder.row(card, "分享 / 导出 JSONL 数据集") {
                val jsonl = TypingBlackBox.exportJsonLines(includeAllRingRounds = true)
                if (jsonl.isBlank()) {
                    Toast.makeText(ctx, "当前暂无采集到的打字数据集", Toast.LENGTH_SHORT).show()
                } else {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TITLE, "RimeAndroid 打字诊断数据集 (JSONL)")
                        putExtra(Intent.EXTRA_TEXT, jsonl)
                    }
                    startActivity(Intent.createChooser(intent, "导出打字诊断数据集"))
                }
            }
            builder.row(card, "清空黑匣子数据集") {
                GlassDialog.show(ctx) {
                    message("确定清空内存与本地已落盘的全部打字诊断样本吗？")
                    buttons(
                        cancelLabel = ctx.getString(R.string.cancel),
                        positiveLabel = ctx.getString(R.string.ok),
                        onPositive = {
                            TypingBlackBox.clearAll()
                            rerender()
                        },
                    )
                }
            }
            builder.row(card, "重置流畅度样本") {
                FluencyMetrics.resetSamples()
                rerender()
            }
        }
        builder.space(8)
        builder.note("数据只写在本机应用沙盒，密码框与敏感输入框自动暂停采集。")

        builder.space(12)
        builder.section("采集开关")
        builder.group().let { card ->
            builder.toggle(
                card,
                "开启全链路回合录制",
                prefs.blackBoxEnabled,
                summary = "记录最近若干轮：触控 → 拼音 → 候选来源 → 上屏方式。",
            ) { checked ->
                prefs.blackBoxEnabled = checked
                TypingBlackBox.enabled = checked
                rerender()
            }
            builder.toggle(
                card,
                "异常与退格重写自动抓拍",
                prefs.autoSnapshotEnabled,
                summary = "出现顺序违例、丢字母或明显卡顿时自动落盘一轮。",
            ) { checked ->
                prefs.autoSnapshotEnabled = checked
                TypingBlackBox.autoSnapshotEnabled = checked
            }
            builder.toggle(
                card,
                "候选栏显示来源角标",
                prefs.candidateSourceBadge,
                summary = "在候选词旁标注产出来源，例如精确、纠错、拼组。",
            ) { checked ->
                prefs.candidateSourceBadge = checked
                TypingBlackBox.showCandidateSourceBadge = checked
            }
            builder.toggle(
                card,
                "键盘栏显示「🐛 记一笔」按钮",
                prefs.quickReportButton,
                summary = "日常打字遇到卡顿或候选不对时，点一下即把最近 3 轮写入数据集。",
            ) { checked ->
                prefs.quickReportButton = checked
                TypingBlackBox.showQuickReportButton = checked
            }
            builder.toggle(
                card,
                "邻键改判实验",
                prefs.neighborCommitEnabled,
                summary = "实验性，默认关闭：触点落在原键与邻键共享边界时直接发邻键字母。",
                badge = true,
            ) { checked ->
                prefs.neighborCommitEnabled = checked
            }
        }

        if (!BuildConfig.DEBUG) return

        builder.space(12)
        builder.section("调试（仅 debug）")
        builder.group().let { card ->
            builder.toggle(
                card,
                "记录触控时序日志 (FASTTYPE)",
                prefs.fastTypeTrace,
                summary = "打开后可用 adb logcat -s FASTTYPE 查看按下、重叠结算与动作判定。",
            ) { checked ->
                prefs.fastTypeTrace = checked
                FastTypeTrace.setEnabled(checked)
            }
            builder.toggle(
                card,
                "记录底层纠错证据日志 (CORRECTION_EVIDENCE)",
                prefs.correctionDiagnostics,
                summary = "引擎把候选来源、编辑距离与分阶段耗时写入 logcat。",
            ) { checked ->
                prefs.correctionDiagnostics = checked
                pushLanguageOptions(ctx)
            }
            builder.row(card, ctx.getString(R.string.real_time_logs)) {
                AppUtils.launchLogActivity(ctx)
            }
            builder.row(card, ctx.getString(R.string.real_time_logs_clear)) {
                GlassDialog.show(ctx) {
                    message(ctx.getString(R.string.real_time_logs_confirm))
                    buttons(
                        cancelLabel = ctx.getString(R.string.cancel),
                        positiveLabel = ctx.getString(R.string.ok),
                        onPositive = { Logcat.default.clearLog() },
                    )
                }
            }
        }
    }

    /** Scrollable ⓘ dialog: these summaries are long, and a fixed message box cannot scroll. */
    private fun details(
        ctx: Context,
        title: String,
        body: String,
    ) {
        val density = ctx.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val palette = SettingsPalette.paletteOf(ctx)
        GlassDialog.show(ctx) {
            title(title)
            content {
                val text =
                    TextView(ctx).apply {
                        text = body
                        textSize = 13f
                        setTextColor(palette.ink)
                        typeface = android.graphics.Typeface.MONOSPACE
                        setLineSpacing(dp(3).toFloat(), 1f)
                        setTextIsSelectable(true)
                    }
                addView(
                    ScrollView(ctx).apply { addView(text) },
                    LinearLayout.LayoutParams(-1, dp(320)),
                )
            }
            buttons(
                cancelLabel = ctx.getString(android.R.string.cancel),
                neutralLabel = "复制",
                onNeutral = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(title, body))
                    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
                },
                positiveLabel = ctx.getString(R.string.ok),
            )
        }
    }

    override fun onResume() {
        super.onResume()
        // 与旧页面一致：开发者页不显示顶栏的面板操作菜单。
        viewModel.disableTopOptionsMenu()
        // 打字样本可能随时更新，回到本页时重建一次，保证行上的状态是当前的。
        rerender()
    }
}
