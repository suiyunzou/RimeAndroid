// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsKitActivity
import com.liyu.ui.settingskit.SettingsPalette
import java.net.URI

/**
 * 「更新来源」管理页：官方清单固定启用，自定义 https 清单按用户顺序排在它前面。
 *
 * ```
 * ‹ 返回            更新来源
 * ┌──────────────────────────────┐
 * │ 官方清单始终启用，并作为最后一个兜底来源；下面列出的自定义源按顺序优先尝试。│
 * └──────────────────────────────┘
 * 来源顺序
 * ┌──────────────────────────────┐
 * │ 官方清单                       │
 * │ https://raw.githubuser…manifest.json  始终启用 │
 * ├──────────────────────────────┤
 * │ https://example.com/packs…manifest.json  删除 │
 * │ 还没有自定义源，检查更新只使用官方清单。       │
 * └──────────────────────────────┘
 * 按上面的顺序逐个尝试：前一个源取不到清单才换下一个，全部失败才会提示更新失败。
 * ┌──────────────────────────────┐
 * │            添加来源            │
 * └──────────────────────────────┘
 * ```
 *
 * 存储与尝试顺序的唯一真相是 [PackSources]：本页只做「读列表 → 增删一项 → 整表写回」，
 * 从不自己拼地址、也不自己判断可达性。写入失败（非法项、超出上限、磁盘错误）时列表保持
 * 原样并就地提示，不会留下半套设置。
 *
 * 顶栏与其它设置页共用同一套：基类 [SettingsKitActivity] 用
 * `SettingsTopBar.create(this, "更新来源", palette, { finish() })` 建「‹ 返回」胶囊与居中标题，
 * 本页不再自己拼标题栏。
 */
class PackSourceManagerActivity : SettingsKitActivity() {
    override fun pageTitle(): String = "更新来源"

    override fun buildPage(builder: SettingsBuilder) {
        builder.space(7)
        builder.group().let { card -> explanation(card) }
        builder.space(12)
        builder.section("来源顺序")
        builder.group().let { card ->
            officialRow(card)
            val sources = PackSources.readAll(this)
            if (sources.isEmpty()) {
                divider(card)
                emptyRow(card)
            } else {
                for (url in sources) {
                    divider(card)
                    customRow(card, url)
                }
            }
        }
        builder.space(8)
        builder.note("按上面的顺序逐个尝试：前一个源取不到清单才换下一个，全部失败才会提示更新失败。")
        builder.space(6)
        builder.button("添加来源") { showAddDialog() }
    }

    // ------------------------------------------------------------------ 页面内容

    private fun explanation(card: LinearLayout) {
        card.addView(
            TextView(this).apply {
                text = "官方清单始终启用，并作为最后一个兜底来源；下面列出的自定义源按顺序优先尝试。"
                textSize = 13.5f
                setTextColor(palette.muted)
                setPadding(dp(16), dp(12), dp(16), dp(12))
            },
            LinearLayout.LayoutParams(-1, -2),
        )
    }

    /** 官方源：只有地址和一个「始终启用」，没有删除入口。 */
    private fun officialRow(card: LinearLayout) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            contentDescription = "官方清单，始终启用，${PackSources.OFFICIAL}"
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(
            TextView(this).apply {
                text = "官方清单"
                textSize = 16f
                setTextColor(palette.ink)
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(-1, -2),
        )
        texts.addView(urlLabel(PackSources.OFFICIAL, 13f), LinearLayout.LayoutParams(-1, -2))
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(
            TextView(this).apply {
                text = "始终启用"
                textSize = 15f
                setTextColor(palette.muted)
                setPadding(dp(10), 0, 0, 0)
            },
        )
        card.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    /** 一条自定义源：地址（单行、中间省略）+「删除」。 */
    private fun customRow(card: LinearLayout, url: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(8), dp(4))
            minimumHeight = dp(SettingsPalette.ROW_HEIGHT_DP)
        }
        row.addView(
            urlLabel(url, 15f).apply {
                setTextColor(palette.ink)
                setPadding(0, dp(6), dp(10), dp(6))
                contentDescription = url
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        row.addView(deleteButton(url), LinearLayout.LayoutParams(-2, -2))
        card.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    /**
     * 地址行：单行 + 中间省略，完整地址仍在文本与读屏标签里。
     *
     * 用框架的 [TextUtils.TruncateAt.MIDDLE] 而不是按字数截断：省略位置要按真实可用宽度算，
     * 同一个地址在小屏和横屏下该省的地方不一样。
     */
    private fun urlLabel(url: String, size: Float): TextView =
        TextView(this).apply {
            text = url
            textSize = size
            setTextColor(palette.muted)
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }

    private fun deleteButton(url: String): TextView =
        TextView(this).apply {
            text = "删除"
            textSize = 15f
            setTextColor(dangerColor())
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            minimumWidth = dp(56)
            contentDescription = "删除来源 $url"
            isClickable = true
            isFocusable = true
            setOnClickListener { removeSource(url) }
        }

    private fun divider(card: LinearLayout) {
        card.addView(
            View(this).apply { setBackgroundColor(palette.divider) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { leftMargin = dp(16) },
        )
    }

    private fun emptyRow(card: LinearLayout) {
        card.addView(
            TextView(this).apply {
                text = "还没有自定义源，检查更新只使用官方清单。"
                textSize = 14f
                setTextColor(palette.muted)
                setPadding(dp(16), dp(14), dp(16), dp(14))
            },
            LinearLayout.LayoutParams(-1, -2),
        )
    }

    private fun dangerColor(): Int = if (palette.dark) 0xFFFF8A80.toInt() else 0xFFB12828.toInt()

    // ------------------------------------------------------------------ 增删

    private fun addSource(url: String) {
        val current = PackSources.readAll(this)
        if (current.any { it == url }) {
            toast("这个来源已经在列表里")
            return
        }
        if (!PackSources.writeAll(this, current + url)) {
            toast("添加失败，来源未改动")
            return
        }
        toast("已添加来源")
        rerender()
    }

    private fun removeSource(url: String) {
        val current = PackSources.readAll(this)
        val next = current.filterNot { it == url }
        if (next.size == current.size) {
            toast("这个来源已经不在列表里，已刷新")
            rerender()
            return
        }
        if (!PackSources.writeAll(this, next)) {
            toast("删除失败，来源未改动")
            return
        }
        toast("已删除来源")
        rerender()
    }

    // ------------------------------------------------------------------ 添加弹窗

    /**
     * 「添加来源」：先按 [problemWith] 说清哪里不合格，通过后才整表写回。
     *
     * 校验不过时弹窗保持打开、错误行就地显示，用户改一个字符就能再点「添加」；只有写盘成功
     * 才算添加，写失败连列表都不会变。
     */
    private fun showAddDialog() {
        if (PackSources.readAll(this).size >= PackSources.MAX_SOURCES) {
            toast("最多保存 ${PackSources.MAX_SOURCES} 个来源，请先删除一个")
            return
        }
        val page = palette
        val hintView =
            TextView(this).apply {
                text = "https 清单地址，格式与官方清单相同"
                textSize = 13f
                setTextColor(page.muted)
                setPadding(0, 0, 0, dp(6))
            }
        val input =
            EditText(this).apply {
                setSingleLine(true)
                textSize = 15f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                hint = "https://example.com/packs/manifest.json"
                setTextColor(page.ink)
                setHintTextColor(page.muted)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                setPadding(0, dp(8), 0, dp(8))
                contentDescription = "清单地址"
            }
        val problem =
            TextView(this).apply {
                textSize = 13f
                setTextColor(dangerColor())
                setPadding(0, dp(6), 0, 0)
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
            }
        var pending: String? = null
        GlassDialog(this, page.dark).apply {
            title("添加来源")
            content {
                addView(hintView, LinearLayout.LayoutParams(-1, -2))
                addView(input, LinearLayout.LayoutParams(-1, -2))
                addView(problem, LinearLayout.LayoutParams(-1, -2))
            }
            buttons(
                cancelLabel = "取消",
                positiveLabel = "添加",
                validatePositive = {
                    val raw = input.text?.toString().orEmpty()
                    val reason = problemWith(raw)
                    val url =
                        if (reason == null) {
                            PackSources.normalize(raw)?.takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }
                    pending = url
                    problem.text = reason.orEmpty()
                    problem.visibility = if (reason == null) View.GONE else View.VISIBLE
                    url != null
                },
                onPositive = { pending?.let { addSource(it) } },
            )
        }.show()
    }

    /**
     * 添加前的校验：把 [PackSources.normalize] 的每一种拒绝翻译成一句能照做的中文。
     *
     * 判断顺序与 [PackSources.normalize] 完全一致，避免出现"界面说没问题、保存却失败"。
     */
    private fun problemWith(raw: String): String? {
        val url = raw.trim()
        if (url.isEmpty()) return "地址不能为空"
        if (url.length > PackSources.MAX_URL) return "地址超过 ${PackSources.MAX_URL} 个字符"
        if (url.any { it.isWhitespace() || it.code < 32 || it.code == 127 }) return "地址不能包含空格、换行或控制字符"
        val uri = runCatching { URI(url) }.getOrNull() ?: return "地址格式不正确，请粘贴完整的清单链接"
        if (!uri.scheme.equals("https", ignoreCase = true)) return "只支持 https 地址"
        if (uri.host.isNullOrEmpty()) return "地址缺少主机名"
        if (uri.userInfo != null) return "地址不能带用户名或密码"
        val current = PackSources.readAll(this)
        if (current.size >= PackSources.MAX_SOURCES) return "最多保存 ${PackSources.MAX_SOURCES} 个来源，请先删除一个"
        if (current.any { it == url }) return "这个来源已经在列表里"
        return null
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        /** 打开「更新来源」页；传应用上下文也能安全启动。 */
        fun start(context: Context) {
            val intent = Intent(context, PackSourceManagerActivity::class.java)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
