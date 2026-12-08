/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.ui.main.clipboard

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.StateListDrawable
import android.text.Spannable
import android.text.SpannableString
import android.text.TextUtils
import android.text.format.DateUtils
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.liyu.data.db.DatabaseBean
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsKitDrawables
import com.liyu.ui.settingskit.SettingsPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

internal sealed interface ClipboardFeedItem {
    data class Header(val label: String) : ClipboardFeedItem
    data class Record(val match: ClipboardHistoryQuery.Match) : ClipboardFeedItem
}

internal object ClipboardHistoryStyle {
    fun dp(context: Context, value: Int) = SettingsPalette.dp(context, value)
    fun accent(palette: Palette) = if (palette.dark) 0xFF8CBBFF.toInt() else 0xFF0068CE.toInt()
    fun surface(context: Context, palette: Palette, selected: Boolean = false): StateListDrawable {
        val base = if (selected) ColorUtils.compositeColors(ColorUtils.setAlphaComponent(accent(palette), 30), palette.group) else palette.group
        return StateListDrawable().apply {
            val pressed = ColorUtils.compositeColors(ColorUtils.setAlphaComponent(palette.ink, 20), base)
            addState(intArrayOf(android.R.attr.state_pressed), SettingsKitDrawables.rounded(context, pressed, 22))
            addState(intArrayOf(android.R.attr.state_focused), SettingsKitDrawables.rounded(context, pressed, 22))
            addState(intArrayOf(), SettingsKitDrawables.rounded(context, base, 22))
        }
    }
}

internal class ClipboardHistoryAdapter(
    private val palette: Palette,
    private val onClick: (DatabaseBean) -> Unit,
    private val onManage: (View, DatabaseBean) -> Unit,
    private val onPin: (DatabaseBean) -> Unit,
    private val onDelete: (DatabaseBean) -> Unit,
) : ListAdapter<ClipboardFeedItem, RecyclerView.ViewHolder>(DIFF) {
    var selecting = false
        private set
    private var selected = emptySet<Int>()
    private var openRow: SwipeHistoryRow? = null

    fun selection(mode: Boolean, ids: Set<Int>) {
        selecting = mode
        selected = ids.toSet()
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int) = if (getItem(position) is ClipboardFeedItem.Header) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val context = parent.context
        return if (viewType == 0) {
            HeaderHolder(TextView(context).apply {
                textSize = 14f
                setTextColor(palette.muted)
                setPadding(dp(context, 18), dp(context, 16), dp(context, 16), dp(context, 4))
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            })
        } else RecordHolder(context, palette)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is ClipboardFeedItem.Header -> (holder as HeaderHolder).label.text = item.label
            is ClipboardFeedItem.Record -> bind(holder as RecordHolder, item.match)
        }
    }

    private fun bind(holder: RecordHolder, match: ClipboardHistoryQuery.Match) {
        val bean = match.bean
        val context = holder.itemView.context
        if (holder.boundId != bean.id) holder.row.close(false)
        holder.boundId = bean.id
        holder.row.front.background = ClipboardHistoryStyle.surface(context, palette, bean.id in selected)
        holder.check.visibility = if (selecting) View.VISIBLE else View.GONE
        holder.check.text = if (bean.id in selected) "✓ 已选择" else "○ 选择"
        holder.check.setTextColor(ClipboardHistoryStyle.accent(palette))
        val text = bean.text.orEmpty()
        holder.preview.text = highlight(text, match.spans, 700)
        val time = SimpleDateFormat(if (DateUtils.isToday(bean.time)) "HH:mm" else "MM-dd HH:mm", Locale.getDefault()).format(Date(bean.time))
        holder.meta.text = "$time · ${text.codePointCount(0, text.length)} 字符"
        holder.row.contentDescription = "文本记录，" +
            ClipboardHistoryQuery.searchableText(bean).take(180) + "，$time" +
            (if (bean.pinned) "，已固定" else "") + (if (bean.id in selected) "，已选择" else "")
        holder.row.front.setOnClickListener {
            if (holder.row.isOpen) holder.row.close() else onClick(bean)
        }
        holder.row.front.setOnLongClickListener { onManage(it, bean); true }
        holder.row.configure(
            if (bean.pinned) "取消固定" else "固定",
            onPin = { holder.row.close(); onPin(bean) },
            onDelete = { holder.row.close(); onDelete(bean) },
            onOpen = {
                if (openRow !== holder.row) openRow?.close()
                openRow = holder.row
            },
            swipeEnabled = !selecting,
        )
    }

    private fun highlight(value: String, spans: List<ClipboardHistoryQuery.Span>, maximum: Int): CharSequence {
        var start = if ((spans.firstOrNull()?.start ?: 0) > maximum / 2) (spans.first().start - 40).coerceAtLeast(0) else 0
        if (start > 0 && start < value.length && Character.isLowSurrogate(value[start])) start--
        var end = (start + maximum).coerceAtMost(value.length)
        if (end < value.length && end > start && Character.isHighSurrogate(value[end - 1])) end--
        val prefix = if (start > 0) "…" else ""
        val result = SpannableString(prefix + value.substring(start, end) + if (end < value.length) "…" else "")
        spans.forEach { span ->
            val from = (span.start - start).coerceAtLeast(0) + prefix.length
            val to = (span.end - start).coerceAtMost(end - start) + prefix.length
            if (from < to && from < result.length && to <= result.length) {
                result.setSpan(BackgroundColorSpan(if (palette.dark) 0xFF675113.toInt() else 0xFFFFE7A7.toInt()), from, to, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return result
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is RecordHolder) {
            holder.boundId = -1
            holder.row.close(false)
        }
        super.onViewRecycled(holder)
    }

    private class HeaderHolder(val label: TextView) : RecyclerView.ViewHolder(label)

    private class RecordHolder(context: Context, palette: Palette) : RecyclerView.ViewHolder(SwipeHistoryRow(context, palette)) {
        val row = itemView as SwipeHistoryRow
        var boundId = -1
        val check = TextView(context).apply { textSize = 13f; gravity = Gravity.END }
        val preview = TextView(context).apply {
            textSize = 17f; setTextColor(palette.ink); maxLines = 4; ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(context, 2).toFloat(), 1f)
        }
        val meta = TextView(context).apply { textSize = 12f; setTextColor(palette.muted); gravity = Gravity.END }
        init {
            row.layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(dp(context, 16), dp(context, 5), dp(context, 16), dp(context, 5)) }
            row.front.apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(context, 15), dp(context, 14), dp(context, 15), dp(context, 12))
                minimumHeight = dp(context, 90)
                addView(check, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(context, 5) })
                addView(preview, LinearLayout.LayoutParams(-1, -2))
                addView(meta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 9) })
                isClickable = true; isFocusable = true
            }
        }
    }

    companion object {
        private fun dp(context: Context, value: Int) = SettingsPalette.dp(context, value)
        private val DIFF = object : DiffUtil.ItemCallback<ClipboardFeedItem>() {
            override fun areItemsTheSame(old: ClipboardFeedItem, new: ClipboardFeedItem): Boolean = when {
                old is ClipboardFeedItem.Header && new is ClipboardFeedItem.Header -> old.label == new.label
                old is ClipboardFeedItem.Record && new is ClipboardFeedItem.Record -> old.match.bean.id == new.match.bean.id
                else -> false
            }
            override fun areContentsTheSame(old: ClipboardFeedItem, new: ClipboardFeedItem) = old == new
        }
    }
}

/** Horizontal reveal leaves vertical scrolling to RecyclerView; actions also have a long-press menu. */
private class SwipeHistoryRow(context: Context, palette: Palette) : FrameLayout(context) {
    val front = LinearLayout(context)
    private val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; clipToOutline = true }
    private val pin = action("固定", 0xFF3869B7.toInt())
    private val delete = action("删除", 0xFFBD3535.toInt())
    private val reveal = SettingsPalette.dp(context, 144).toFloat()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var startOffset = 0f
    private var dragging = false
    private var swipeEnabled = true
    private var onOpen: () -> Unit = {}
    val isOpen: Boolean get() = front.translationX < -4f

    init {
        actions.background = SettingsKitDrawables.rounded(context, palette.group, 22)
        actions.addView(pin, LinearLayout.LayoutParams(0, -1, 1f))
        actions.addView(delete, LinearLayout.LayoutParams(0, -1, 1f))
        actions.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(actions, LayoutParams(reveal.toInt(), -1, Gravity.END))
        addView(front, LayoutParams(-1, -2))
    }

    private fun action(label: String, color: Int) = TextView(context).apply {
        text = label; textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        setBackgroundColor(color); isClickable = true; isFocusable = true
        setPadding(4, 0, 4, 0)
    }

    fun configure(label: String, onPin: () -> Unit, onDelete: () -> Unit, onOpen: () -> Unit, swipeEnabled: Boolean) {
        pin.text = label
        pin.contentDescription = label
        delete.contentDescription = "删除此记录"
        pin.setOnClickListener { onPin() }
        delete.setOnClickListener { onDelete() }
        this.onOpen = onOpen
        this.swipeEnabled = swipeEnabled
        if (!swipeEnabled) close(false)
    }

    fun close(animate: Boolean = true) {
        if (animate) front.animate().translationX(0f).setDuration(160).start()
        else { front.animate().cancel(); front.translationX = 0f }
        actions.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!swipeEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; startOffset = front.translationX; dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (abs(dx) > slop * 1.5f && abs(dx) > abs(dy) * 1.4f) {
                    dragging = true
                    front.animate().cancel()
                    parent.requestDisallowInterceptTouchEvent(true)
                    onOpen()
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!swipeEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (dragging) {
                front.translationX = (startOffset + event.x - downX).coerceIn(-reveal, 0f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    val target = if (event.actionMasked != MotionEvent.ACTION_CANCEL && front.translationX < -reveal * 0.32f) -reveal else 0f
                    front.animate().translationX(target).setDuration(160).start()
                    actions.importantForAccessibility = if (target == 0f) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    dragging = false
                    parent.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }
}
