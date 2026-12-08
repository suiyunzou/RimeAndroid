package com.liyu.ime.smart

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

object SmartIconSwitcher {
    private val aliases = mapOf("default" to "com.liyu.ime.MainLauncherAlias", "blue" to "com.liyu.ime.BlueLauncherAlias", "green" to "com.liyu.ime.GreenLauncherAlias")

    /**
     * 自愈迁移：旧版「show_app_icon」开关会把三个启动别名一起禁用，且该状态持久保存、
     * 跨安装升级残留——图标消失后用户无法再进入设置。应用任一进程启动时检测到全部
     * 别名不可用，即恢复默认图标（SmartIconSwitcher 是图标状态的唯一权威）。
     */
    fun ensureLauncherAvailable(context: Context) {
        val manager = context.packageManager
        val available = aliases.values.any { name ->
            val state = manager.getComponentEnabledSetting(ComponentName(context.packageName, name))
            state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT || state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        if (available) return
        runCatching {
            manager.setComponentEnabledSetting(
                ComponentName(context.packageName, aliases.getValue("default")),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    fun select(context: Context, id: String): Boolean {
        val target = aliases[id] ?: return false
        val manager = context.packageManager
        return runCatching {
            // Enable destination first: a failed alias lookup must never hide every launcher icon.
            manager.setComponentEnabledSetting(ComponentName(context.packageName, target), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            aliases.values.filter { it != target }.forEach { name ->
                manager.setComponentEnabledSetting(ComponentName(context.packageName, name), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
            }
            true
        }.getOrDefault(false)
    }
}
