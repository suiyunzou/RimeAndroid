/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.setup

import android.content.Context
import androidx.fragment.app.FragmentActivity
import com.liyu.ime.R
import com.liyu.core.data.UserDataManager
import com.liyu.util.InputMethodUtils

/**
 * The two pages of the first-run guide.
 *
 * 启用与切换合并成一页：未启用时同一个按钮先送用户去系统开关，启用后自动改送切换器，
 * 少一步也少一次"列表里找不到笠语"的困惑。
 */
enum class SetupPage {
    /** ① 设为当前输入法。 */
    Select,

    /** ② 数据位置。 */
    Mode,
    ;

    fun getStepText(context: Context) = context.getText(
        when (this) {
            Select -> R.string.setup__title_select
            Mode -> R.string.setup__title_storage
        },
    )

    fun getHintText(context: Context) = context.getText(
        when (this) {
            Select -> R.string.setup__select_ime_hint
            Mode -> R.string.setup__select_data_path_hint
        },
    )

    fun getButtonText(context: Context) = context.getText(
        when (this) {
            Select -> R.string.setup__select_ime
            Mode -> R.string.setup__select_data_path
        },
    )

    /**
     * Runs the single quickest system entry this step needs.
     *
     * The guide is here to save the user a walk through the whole Settings app:
     * each step opens the one screen or dialog that its state lives in, and
     * [SetupActivity] continues on its own once it sees that state settled. No
     * step depends on the user reading the hint and finding the switch himself.
     */
    fun getButtonAction(activity: FragmentActivity) {
        val setup = activity as SetupActivity
        when (this) {
            Select -> {
                setup.awaitSystemAction(this)
                // A disabled keyboard is not listed in the switcher, so the enable
                // screen is the closest reachable shortcut while the toggle is off.
                if (InputMethodUtils.checkIsTrimeEnabled()) {
                    InputMethodUtils.showImePicker()
                } else {
                    InputMethodUtils.showImeEnablerActivity(activity)
                }
            }

            Mode -> setup.pickDataPath()
        }
    }

    fun showActionButton(): Boolean = when (this) {
        // Only external sync needs the folder picker; app storage is complete as
        // soon as it is selected.
        Mode -> UserDataManager.useExternalSync()
        else -> !isDone()
    }

    fun isDone() = when (this) {
        Select -> InputMethodUtils.checkIsTrimeSelected()
        Mode -> UserDataManager.isStorageChoiceDone()
    }

    companion object {
        fun SetupPage.isLastPage() = this == entries.last()

        fun Int.isLastPage() = this == entries.size - 1

        fun hasUndonePage() = entries.any { !it.isDone() }

        fun firstUndonePage() = entries.firstOrNull { !it.isDone() }

        /**
         * Whether the app should open the guide on its own when it starts.
         *
         * 只要本应用已经是系统默认（且已启用）的输入法，就不弹：冷启动直接进主界面。
         * 只有确实「未启用 / 未选中」时才用向导把用户送回系统输入法页，且同一个进程里
         * 最多弹一次（[shown]）。数据位置等其余步骤仍然能在「更多设置 → 配置」里改，
         * 不再借「首次设置没做完」反复拉起向导。
         */
        fun shouldPrompt(
            wrongIme: Boolean,
            shown: Boolean,
        ) = wrongIme && !shown

        /**
         * First unfinished page strictly after [position], so a step that was
         * settled in the system screen can hand over to the next pending one.
         */
        fun firstUndoneAfter(
            position: Int,
            done: List<Boolean>,
        ): SetupPage? = entries.drop(position + 1).firstOrNull { !done[it.ordinal] }
    }
}
