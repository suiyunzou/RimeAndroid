/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ui.main

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.fragment.app.activityViewModels
import com.liyu.ime.R
import com.liyu.ime.smart.FeedbackTuningActivity
import com.liyu.ime.smart.SmartSettingsActivity
import com.liyu.ime.smart.WordLibraryActivity
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsPageFragment
import com.liyu.ui.main.clipboard.ClipboardHistoryActivity

/**
 * Home follows the reference layout: 打开键盘体验 at the top, six square cards, one full-width
 * 词库 card, then the 通用 group. Maintenance has one discoverable destination.
 */
class MainFragment : SettingsPageFragment() {
    private val viewModel: MainViewModel by activityViewModels()

    /** The header card changes with the active input method and the launcher icon. */
    private var heroCard: HomeHeroCard? = null

    override fun onStart() {
        super.onStart()
        viewModel.enableTopOptionsMenu()
    }

    override fun onStop() {
        viewModel.disableTopOptionsMenu()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // 从系统输入法设置或「显示」页换图标回来时，页头要跟着当前状态走。
        refreshHero()
    }

    override fun onDestroyView() {
        heroCard = null
        super.onDestroyView()
    }

    override fun buildPage(builder: SettingsBuilder) {
        val context = requireContext()
        fun openSettings(page: String) {
            startActivity(Intent(context, SmartSettingsActivity::class.java).putExtra("page", page))
        }

        // 「打开键盘体验」原来在页面底部，现在上移到卡片区之前，作为整页的第一个入口。
        val hero =
            HomeHeroCard(
                context,
                palette,
                launcherIcon(),
                "打开键盘体验",
                heroSummary(),
                "体验",
            ) { (activity as? MainActivity)?.showTestKeyboard() }
        heroCard = hero
        builder.body.addView(hero, LinearLayout.LayoutParams(-1, -2))
        builder.space(12)

        val cards = HomeSettingsGrid(context)
        fun card(icon: HomeSettingsIcon, title: String, summary: String, action: () -> Unit) {
            cards.addView(HomeSettingsCard(context, palette, icon, title, summary, action = action))
        }
        card(HomeSettingsIcon.INPUT, "输入", "拼音、纠错与模糊音") { openSettings("input") }
        card(HomeSettingsIcon.DISPLAY, "显示", "字号、外观与键盘高度") { openSettings("display") }
        card(HomeSettingsIcon.LAYOUT, "键盘布局", "布局、高度与键位大小") { openSettings("layout") }
        card(HomeSettingsIcon.KEYS, "按键", "长按、数字键与拨动") { openSettings("keys") }
        card(HomeSettingsIcon.WHEEL, "空格轮盘", "长按空格的轮盘") { openSettings("wheel") }
        card(HomeSettingsIcon.FEEDBACK, "声音与触感", "按键声与振动") {
            startActivity(Intent(context, FeedbackTuningActivity::class.java))
        }
        builder.body.addView(cards, LinearLayout.LayoutParams(-1, -2))

        // 通栏「词库」卡：与方块卡同一套卡片表面，只换成横向排布。
        builder.space(12)
        builder.body.addView(
            HomeSettingsCard(
                context,
                palette,
                HomeSettingsIcon.DICTIONARY,
                "词库",
                "词库已准备好",
                horizontal = true,
            ) { startActivity(Intent(context, WordLibraryActivity::class.java)) },
            LinearLayout.LayoutParams(-1, -2),
        )
        builder.space(10)
        // 剪贴板入口保留原有功能，放在词库卡下方。
        builder.body.addView(
            HomeSettingsCard(
                context,
                palette,
                HomeSettingsIcon.CLIPBOARD,
                "剪贴板",
                "文字历史与规则",
                horizontal = true,
            ) { startActivity(Intent(context, ClipboardHistoryActivity::class.java)) },
            LinearLayout.LayoutParams(-1, -2),
        )

        builder.space(16)
        builder.section("通用")
        builder.group().let { card ->
            builder.row(card, "更多设置", summary = "诊断、数据备份与语言") {
                navigate(NavigationRoute.More)
            }
            builder.row(card, "关于", summary = "版本、开源许可与致谢") {
                navigate(NavigationRoute.About)
            }
        }
    }

    private fun refreshHero() {
        val card = heroCard ?: return
        card.updateSummary(heroSummary())
        launcherIcon()?.let { card.updateIcon(it) }
    }

    /** 已经是当前输入法时说「试着打」，否则先提示切换，避免同一句话两种含义。 */
    private fun heroSummary(): String =
        if (isTrimeInputMethodComponent(currentInputMethodComponent())) {
            "在这里试打一段，检查键盘与实际候选"
        } else {
            "切换本机输入法后，在这里试打一段"
        }

    /**
     * 当前默认输入法组件。
     *
     * Android 14 起 [InputMethodManager] 直接给出当前输入法；更早的版本读同一个系统设置，
     * 两者内容都是 `包名/服务类名`。
     */
    private fun currentInputMethodComponent(): String? {
        val context = requireContext()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val manager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            runCatching { manager?.currentInputMethodInfo?.id }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
    }

    /** 启动图标：跟随当前启用的启动别名，没有别名时用应用默认图标。 */
    private fun launcherIcon(): Drawable? {
        val context = requireContext()
        val resource = when {
            aliasEnabled(context, "com.liyu.ime.BlueLauncherAlias") -> R.drawable.ic_smart_blue
            aliasEnabled(context, "com.liyu.ime.GreenLauncherAlias") -> R.drawable.ic_smart_green
            else -> R.mipmap.ic_app_icon
        }
        return runCatching {
            ContextCompat.getDrawable(context, resource)
                ?: context.packageManager.getApplicationIcon(context.packageName)
        }.getOrNull()
    }

    private fun aliasEnabled(context: Context, alias: String): Boolean = runCatching {
        context.packageManager.getComponentEnabledSetting(ComponentName(context.packageName, alias)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }.getOrDefault(false)
}

/**
 * 默认输入法组件是否就是本应用的 Trime 输入法。debug 包名（com.liyu.ime.debug）
 * 与任何 `com.liyu.ime.*` 变体都算，别的前缀不算。
 */
internal fun isTrimeInputMethodComponent(component: String?): Boolean {
    val value = component?.trim().orEmpty()
    if (value.isEmpty()) return false
    val packageName = value.substringBefore('/')
    if (packageName != "com.liyu.ime" && !packageName.startsWith("com.liyu.ime.")) return false
    return value.substringAfter('/', "").endsWith("TrimeInputMethodService")
}
