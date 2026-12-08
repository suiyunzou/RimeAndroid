/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodSubtype
import com.liyu.ime.BuildConfig
import com.liyu.ime.core.TrimeInputMethodService
import splitties.systemservices.inputMethodManager
import timber.log.Timber

object InputMethodUtils {
    private val serviceName = TrimeInputMethodService::class.java.name
    private val componentName =
        ComponentName(appContext, TrimeInputMethodService::class.java).flattenToShortString()

    private fun getSecureSettings(name: String) = Settings.Secure.getString(appContext.contentResolver, name)

    fun checkIsTrimeEnabled(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        inputMethodManager.enabledInputMethodList
            .also {
                Timber.i("List of active IMEs: $it")
            }.any {
                it.packageName == BuildConfig.APPLICATION_ID && it.serviceName == serviceName
            }
    } else {
        val activeImeIds = getSecureSettings(Settings.Secure.ENABLED_INPUT_METHODS) ?: "(none)"
        Timber.i("List of active IMEs: $activeImeIds")
        activeImeIds.split(":").contains(componentName)
    }

    /** 这个 IME id（`包名/服务类`，可能带子类型后缀）是不是本应用的输入法。 */
    private fun isTrimeComponent(id: String?): Boolean {
        val flattened = id?.substringBefore(':')?.takeIf { it.isNotBlank() } ?: return false
        // 系统里可能写成 `包名/.类` 短式，也可能写成完整类名；unflatten 两种都认。
        val name = ComponentName.unflattenFromString(flattened) ?: return false
        return name.packageName == BuildConfig.APPLICATION_ID && name.className == serviceName
    }

    /**
     * 签语是不是当前输入法。
     *
     * 判定同时看两个来源，不信单一来源：
     * 1. **已启用列表** —— 未启用的输入法不可能被选中，先一票否决，免得把「系统设置里还留着
     *    的旧默认值」当成可用；
     * 2. **当前连接 / 系统默认** —— 只看 `currentInputMethodInfo` 不行：它指的是「当前连接着
     *    的那个输入法」，还没有任何输入框获得焦点时会返回上一次用过的输入法（冷启动就是
     *    这样）；只看 `DEFAULT_INPUT_METHOD` 也不行：它可能还没落盘或属于另一个用户配置。
     *    两条任一命中就算选中。
     *
     * 这样「安装后先在系统设置里把签语设为默认、再冷启动 App」会直接判定为已选中，
     * 不会把已经设好的用户拉回向导第一步。
     */
    fun checkIsTrimeSelected(): Boolean {
        if (!checkIsTrimeEnabled()) {
            Timber.i("Trime is not in the enabled IME list, treated as not selected")
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            inputMethodManager.currentInputMethodInfo?.let {
                Timber.i("Selected IME: ${it.packageName}/${it.serviceName}")
                if (it.packageName == BuildConfig.APPLICATION_ID && it.serviceName == serviceName) return true
            }
        }
        val selectedImeId = getSecureSettings(Settings.Secure.DEFAULT_INPUT_METHOD) ?: "(none)"
        Timber.i("Default IME: $selectedImeId")
        return isTrimeComponent(selectedImeId)
    }

    fun showImeEnablerActivity(context: Context) = context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))

    fun showImePicker(): Boolean {
        inputMethodManager.showInputMethodPicker()
        return true
    }

    fun voiceInputMethods(): List<Pair<InputMethodInfo, InputMethodSubtype>> = inputMethodManager
        .enabledInputMethodList
        .mapNotNull { info ->
            for (i in 0 until info.subtypeCount) {
                val subType = info.getSubtypeAt(i)
                if (subType.mode.lowercase() == "voice") {
                    return@mapNotNull info to subType
                }
            }
            return@mapNotNull null
        }

    fun firstVoiceInput(): Pair<String, InputMethodSubtype>? = voiceInputMethods()
        .firstNotNullOfOrNull { (info, subType) -> info.id to subType }

    fun switchInputMethod(
        service: TrimeInputMethodService,
        id: String,
        subtype: InputMethodSubtype,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            service.switchInputMethod(id, subtype)
        } else {
            @Suppress("DEPRECATION")
            inputMethodManager
                .setInputMethodAndSubtype(service.window.window!!.attributes.token, id, subtype)
        }
    }
}
