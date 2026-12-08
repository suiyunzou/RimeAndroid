/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.liyu.ui.main.settings

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.liyu.ime.smart.FuzzyDeployFailure
import com.liyu.ime.smart.FuzzyPair
import com.liyu.ime.smart.FuzzyPinyinIntegration
import com.liyu.ime.smart.FuzzyPinyinRules
import com.liyu.ime.smart.SmartInputPrefs
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsPageFragment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 模糊拼音独立页：八对开关，默认全关。
 *
 * 每一对都直接写进当前方案 `patch:` 段的 `speller/algebra`，部署成功才更新界面；
 * 部署失败时保留引擎里的旧状态并显示原因，不会只改界面不改引擎。
 */
class FuzzyPinyinSettingsFragment : SettingsPageFragment() {
    private var state: FuzzyPinyinIntegration.State? = null
    private var working = false
    private var status: String? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        state = null
        status = "正在读取当前输入方案…"
        working = true
        rerender()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                state = loadAndMigrate()
                status = migrationNote
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = error.message ?: "无法读取当前模糊音配置"
            } finally {
                working = false
                rerender()
            }
        }
    }

    private var migrationNote: String? = null

    /** 读取引擎状态；旧版「全部模糊音」布尔值在这里一次性迁移成八对全开。 */
    private suspend fun loadAndMigrate(): FuzzyPinyinIntegration.State {
        val prefs = SmartInputPrefs(requireContext())
        var loaded = FuzzyPinyinIntegration.read()
        if (loaded.pairs.isEmpty() && loaded.canEdit && prefs.fuzzyPinyin && !prefs.fuzzyPairsMigrated) {
            loaded = FuzzyPinyinIntegration.apply(loaded, FuzzyPinyinRules.all())
            prefs.fuzzyPairsMigrated = true
            prefs.fuzzyPairs = FuzzyPinyinRules.encode(loaded.pairs)
            migrationNote = "已把旧版「全部模糊音」迁移成八对规则。"
            return loaded
        }
        prefs.fuzzyPairs = FuzzyPinyinRules.encode(loaded.pairs)
        return loaded
    }

    override fun buildPage(builder: SettingsBuilder) {
        builder.space(10)
        builder.section("模糊拼音")
        status?.let { builder.note(it) }
        val selected = state
        if (selected?.canEdit == false) builder.note("外部目录只能查看。")
        val card = builder.group()
        val enabled = !working && selected?.canEdit == true
        for (pair in FuzzyPair.entries) {
            builder.toggle(
                card,
                pair.label,
                selected?.pairs?.contains(pair) == true,
            ) { checked ->
                val current = state
                // 部署中或外部目录模式下开关不可用：立即重画把滑杆复位，不留假状态。
                if (!enabled || current == null) {
                    rerender()
                    return@toggle
                }
                if (checked == current.pairs.contains(pair)) return@toggle
                change(current, if (checked) current.pairs + pair else current.pairs - pair)
            }
        }
    }

    private fun change(expected: FuzzyPinyinIntegration.State, pairs: Set<FuzzyPair>) {
        if (working) return
        working = true
        status = "正在部署，请稍候…"
        rerender()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                state = FuzzyPinyinIntegration.apply(expected, pairs)
                SmartInputPrefs(requireContext()).fuzzyPairs = FuzzyPinyinRules.encode(state?.pairs.orEmpty())
                status = null
                Toast.makeText(requireContext(), "模糊拼音已更新", Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state = expected.takeIf { error is FuzzyDeployFailure && error.restored }
                status = error.message ?: "无法更改模糊音配置"
            } finally {
                working = false
                rerender()
            }
        }
    }
}
