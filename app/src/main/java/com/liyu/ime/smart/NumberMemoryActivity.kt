// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.liyu.core.data.DataManager
import com.liyu.data.prefs.AppPrefs
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.ui.settingskit.SettingsTopBar
import com.osfans.trime.core.Rime as NativeRime

/**
 * Lists what the native number-memory store holds on this device and lets the
 * user delete single entries or everything.
 *
 * The store is a plain file owned by the engine, so this screen talks to the
 * same singleton directly instead of taking a Rime session: it must also work
 * when the keyboard has never been shown.
 */
class NumberMemoryActivity : Activity() {
    private lateinit var palette: Palette
    private lateinit var list: LinearLayout
    private lateinit var count: TextView
    private lateinit var root: LinearLayout
    private val prefs by lazy { AppPrefs.defaultInstance().numberMemory }

    override fun onCreate(state: Bundle?) {
        val dark = when (prefs.ownerUiMode()) {
            AppPrefs.Advanced.UiMode.DARK -> true
            AppPrefs.Advanced.UiMode.LIGHT -> false
            else -> SettingsPalette.isNightMode(this)
        }
        setTheme(if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(state)
        palette = Palette.of(dark)
        NativeRime.setNumberMemoryDirectory(DataManager.userDataDir.absolutePath)

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            fitsSystemWindows = true
        }
        root.addView(
            SettingsTopBar.create(this, "数字记忆", palette, { finish() }),
            LinearLayout.LayoutParams(-1, dp(58)),
        )
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list, LinearLayout.LayoutParams(-1, -2))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        render()
    }

    private fun AppPrefs.NumberMemory.ownerUiMode() = AppPrefs.defaultInstance().advanced.uiMode.getValue()

    private fun render() {
        list.removeAllViews()
        list.addView(switchRow())
        count = TextView(this).apply {
            text = getString(com.liyu.ime.R.string.number_memory_count, entries().size)
            textSize = 13f
            setTextColor(palette.muted)
            setPadding(dp(4), dp(14), dp(4), dp(6))
        }
        list.addView(count)

        val items = entries()
        if (items.isEmpty()) {
            list.addView(
                TextView(this).apply {
                    text = getString(com.liyu.ime.R.string.number_memory_empty)
                    textSize = 15f
                    setTextColor(palette.muted)
                    setPadding(dp(4), dp(12), dp(4), dp(12))
                },
            )
        } else {
            items.forEach { list.addView(entryRow(it)) }
            list.addView(clearRow())
        }
    }

    private data class Entry(
        val key: String,
        val raw: String,
        val useCount: Int,
        val fromClipboard: Boolean,
    )

    private fun entries(): List<Entry> = runCatching {
        NativeRime.listNumberMemory().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 5) {
                null
            } else {
                Entry(
                    key = parts[0],
                    raw = parts[1],
                    useCount = parts[3].toIntOrNull() ?: 0,
                    fromClipboard = parts[4] == "1",
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun mask(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        if (digits.length <= 4) return "****"
        return "*".repeat(digits.length - 4) + digits.takeLast(4)
    }

    private fun switchRow(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(4), dp(4), dp(12))
        addView(
            TextView(this@NumberMemoryActivity).apply {
                text = getString(com.liyu.ime.R.string.number_memory_enabled)
                textSize = 16f
                setTextColor(palette.ink)
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        addView(
            Switch(this@NumberMemoryActivity).apply {
                isChecked = prefs.numberMemoryEnabled.getValue()
                setOnCheckedChangeListener { _, checked ->
                    prefs.numberMemoryEnabled.setValue(checked)
                }
            },
        )
    }

    private fun entryRow(entry: Entry): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), dp(4), dp(10))
        addView(
            LinearLayout(this@NumberMemoryActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(this@NumberMemoryActivity).apply {
                        text = mask(entry.raw)
                        textSize = 16f
                        setTextColor(palette.ink)
                    },
                )
                addView(
                    TextView(this@NumberMemoryActivity).apply {
                        text = buildString {
                            append(if (entry.fromClipboard) "剪贴板" else "输入")
                            append(" · 使用 ")
                            append(entry.useCount)
                            append(" 次")
                        }
                        textSize = 12f
                        setTextColor(palette.muted)
                    },
                )
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        addView(
            TextView(this@NumberMemoryActivity).apply {
                text = getString(com.liyu.ime.R.string.number_memory_delete)
                textSize = 14f
                setTextColor(palette.switchOn)
                setPadding(dp(12), dp(6), dp(4), dp(6))
                setOnClickListener {
                    if (runCatching { NativeRime.deleteNumberMemory(entry.key) }.getOrDefault(false)) {
                        render()
                    } else {
                        Toast.makeText(this@NumberMemoryActivity, "删除失败", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }

    private fun clearRow(): View = TextView(this).apply {
        text = getString(com.liyu.ime.R.string.number_memory_clear)
        textSize = 15f
        setTextColor(palette.switchOn)
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(18), dp(4), dp(12))
        setOnClickListener {
            AlertDialog.Builder(this@NumberMemoryActivity)
                .setMessage(getString(com.liyu.ime.R.string.number_memory_clear) + "?")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    runCatching { NativeRime.clearNumberMemory() }
                    render()
                }
                .show()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
