// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.pm.PackageManager
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsKitActivity

/**
 * Build-specific facts, not a privacy claim about another input method.
 *
 * 七段说明原来是整屏正文；现在每段只占一行标题，点 ⓘ 才展开正文，抓重点比长文快。
 */
class OfflinePrivacyActivity : SettingsKitActivity() {
    override fun pageTitle(): String = "离线与隐私"

    override fun buildPage(builder: SettingsBuilder) {
        builder.space(7)
        val network =
            packageManager.checkPermission("android.permission.INTERNET", packageName) ==
                PackageManager.PERMISSION_GRANTED
        val facts =
            listOf(
                "本机输入" to if (network) {
                    "拼音、词库、整句模型、滑行与文本工具在本机运行。网络权限用于你主动选择的公开词库或模型下载；下载请求不携带输入内容、个人词库或剪贴板。"
                } else {
                    "此安装包没有网络权限。拼音、词库、整句模型、滑行与文本工具都在本机运行。没有内置广告或使用统计上传。"
                },
                "公开资源下载" to
                    "仅在你点击下载后通过 HTTPS 连接 GitHub。下载服务可看到网络连接信息（例如 IP 地址）；不会收到你的输入内容。网络失败时保留已有词库和模型；下载后可断网使用。",
                "本地保存" to
                    "设置、导入词条、学习词库和启用后的剪贴板历史保存在本机。此版本关闭 Android 自动云备份和设备迁移；手动导出文件由你管理。",
                "短信验证码" to
                    "此功能默认关闭。开启并授权后，只从新收到的短信中识别验证码，不读取短信历史。验证码在内存保留最多 5 分钟，填入或关闭后清除；短信正文不会保存、上传或进入剪贴板。点“填入”才写入当前输入框。",
                "敏感输入" to
                    "密码输入框和应用标记为“不用于个性化学习”的输入框会关闭整句预测与学习，键盘顶部显示“安全输入”提示。此时不学习、不记忆、不联想、不读剪贴板、不弹表情，也不产生打字统计；普通输入恢复原有本地词库功能。",
                "文件与外部服务" to
                    "导入只读取你在系统文件选择器中选择的文件。麦克风按钮会切换到系统安装的语音输入法；该服务的识别位置和隐私规则由其提供方决定。此应用不提供云端语音识别。",
                "这份构建" to
                    "这是一份独立的本地实现，与任何商业输入法没有隶属关系。公开模型、词库和公版经文的来源与许可随资源提供；没有订阅或付费入口。",
            )
        builder.group().let { card ->
            facts.forEach { (title, body) ->
                builder.infoRow(card, title) {
                    GlassDialog.info(this, title, body)
                }
            }
        }
    }
}
