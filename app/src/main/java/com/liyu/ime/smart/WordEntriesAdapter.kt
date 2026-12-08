// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsKitDrawables
import com.liyu.ui.settingskit.SettingsPalette

/**
 * 「我的词条」列表。词条可能上万条，所以走 RecyclerView 回收，而不是逐条 addView。
 *
 * 每行是一个**词面**：标题显示词，副标题显示该词面的全部拼音码（例如 `lj · li jian`）。
 * 这样简拼展开补出来的副码不会显示成第二条重复词条。点按进入编辑，长按走删除确认，
 * 左滑由 [WordEntriesSwipeCallback] 处理；删除会带走这个词面的全部 code。
 */
internal class WordEntriesAdapter(
    private val palette: Palette,
    private val onClick: (LocalDictionaryTransfer.Row) -> Unit,
    private val onLongClick: (LocalDictionaryTransfer.Row) -> Unit,
) : RecyclerView.Adapter<WordEntriesAdapter.Holder>() {
    private var items: List<LocalDictionaryTransfer.Row> = emptyList()

    /**
     * 换一批数据。
     *
     * 删除、编辑、追加都只影响一两行，以前统一 `notifyDataSetChanged` 会把整张表重新绑定，
     * 屏幕会闪一下、长列表还会卡。这里先比较新旧列表，能局部通知就局部通知：
     * - 只多一行 / 少一行 → 单条插入 / 移除（带默认动画，其余行不动）；
     * - 行数不变且只有少量行变化 → 逐行 `notifyItemChanged`；
     * - 搜索条件变化、整表替换这类真的大改，才退回全表刷新。
     */
    fun submit(next: List<LocalDictionaryTransfer.Row>) {
        val previous = items
        if (previous === next) return
        items = next
        if (previous == next) return
        when {
            next.size == previous.size + 1 -> {
                val index = insertionIndex(previous, next)
                if (index != null) notifyItemInserted(index) else notifyDataSetChanged()
            }
            previous.size == next.size + 1 -> {
                val index = removalIndex(previous, next)
                if (index != null) notifyItemRemoved(index) else notifyDataSetChanged()
            }
            next.size == previous.size -> {
                var changed = 0
                for (i in previous.indices) {
                    if (previous[i] != next[i]) {
                        changed++
                        if (changed > MAX_IN_PLACE_CHANGES) break
                    }
                }
                if (changed <= MAX_IN_PLACE_CHANGES) {
                    for (i in previous.indices) if (previous[i] != next[i]) notifyItemChanged(i)
                } else {
                    notifyDataSetChanged()
                }
            }
            else -> notifyDataSetChanged()
        }
    }

    /** `next` 恰好比 `previous` 多一项时，返回插入位置；不是「单条插入」则返回 null。 */
    private fun insertionIndex(
        previous: List<LocalDictionaryTransfer.Row>,
        next: List<LocalDictionaryTransfer.Row>,
    ): Int? {
        val index = next.indices.firstOrNull { it < previous.size && previous[it] != next[it] } ?: previous.size
        for (i in index until previous.size) if (previous[i] != next[i + 1]) return null
        return index
    }

    /** `previous` 恰好比 `next` 少一项时，返回被移除的位置；不是「单条移除」则返回 null。 */
    private fun removalIndex(
        previous: List<LocalDictionaryTransfer.Row>,
        next: List<LocalDictionaryTransfer.Row>,
    ): Int? {
        val index = previous.indices.firstOrNull { it < next.size && previous[it] != next[it] } ?: next.size
        for (i in index until next.size) if (previous[i + 1] != next[i]) return null
        return index
    }

    fun itemAt(position: Int): LocalDictionaryTransfer.Row? = items.getOrNull(position)

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): Holder = Holder(parent.context)

    override fun onBindViewHolder(
        holder: Holder,
        position: Int,
    ) {
        val entry = items[position]
        holder.bind(entry, palette, position == items.lastIndex, onClick, onLongClick)    }

    class Holder(context: Context) : RecyclerView.ViewHolder(LinearLayout(context)) {
        private val root = itemView as LinearLayout
        private val word =
            TextView(context).apply {
                textSize = 17f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        private val code =
            TextView(context).apply {
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, SettingsPalette.dp(context, 2), 0, 0)
            }
        private val divider = View(context)

        init {
            val pad = SettingsPalette.dp(context, 16)
            root.orientation = LinearLayout.VERTICAL
            root.setPadding(pad, SettingsPalette.dp(context, 10), pad, SettingsPalette.dp(context, 10))
            root.minimumHeight = SettingsPalette.dp(context, 56)
            root.addView(word, LinearLayout.LayoutParams(-1, -2))
            root.addView(code, LinearLayout.LayoutParams(-1, -2))
            root.addView(
                divider,
                LinearLayout.LayoutParams(-1, 1).apply { topMargin = SettingsPalette.dp(context, 10) },
            )
        }

        fun bind(
            row: LocalDictionaryTransfer.Row,
            palette: Palette,
            last: Boolean,
            onClick: (LocalDictionaryTransfer.Row) -> Unit,
            onLongClick: (LocalDictionaryTransfer.Row) -> Unit,
        ) {
            val context = itemView.context
            val codes = row.codesLabel()
            word.text = row.text
            word.setTextColor(palette.ink)
            code.text = codes
            code.setTextColor(palette.muted)
            divider.setBackgroundColor(palette.divider)
            divider.visibility = if (last) View.GONE else View.VISIBLE
            root.background = pressedBackground(context, palette)
            root.contentDescription =
                "词条 ${row.text}，拼音 ${row.codes.joinToString("、")}。点按编辑，长按或左滑删除。"
            root.isClickable = true
            root.isFocusable = true
            root.setOnClickListener { onClick(row) }
            root.setOnLongClickListener {
                onLongClick(row)
                true
            }
        }

        private fun pressedBackground(
            context: Context,
            palette: Palette,
        ): StateListDrawable = StateListDrawable().apply {
            // 行高亮只在本行内，避免旧版无界水波纹盖住整张卡片。
            val pressedColor = 0x14000000 or (palette.ink and 0x00FFFFFF)
            addState(
                intArrayOf(android.R.attr.state_pressed),
                SettingsKitDrawables.rounded(context, pressedColor, 0),
            )
            addState(
                intArrayOf(android.R.attr.state_focused),
                SettingsKitDrawables.rounded(context, pressedColor, 0),
            )
            addState(
                intArrayOf(),
                SettingsKitDrawables.rounded(context, android.graphics.Color.TRANSPARENT, 0),
            )
        }
    }

    private companion object {
        /** 行数不变时，最多逐行通知多少条；超过就当成整表变化。 */
        const val MAX_IN_PLACE_CHANGES = 12
    }
}

/**
 * 左滑删除：滑出区域画「删除」底衬，松手后回调真正的删除（由页面决定是否可撤销）。
 */
internal class WordEntriesSwipeCallback(
    private val adapterProvider: () -> WordEntriesAdapter?,
    private val onSwiped: (LocalDictionaryTransfer.Row) -> Unit,
) : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
    private val background = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textAlign = Paint.Align.LEFT
        }
    private var labelSize = 0f

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder,
    ): Boolean = false

    override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder): Float = 0.32f

    override fun onSwiped(
        viewHolder: RecyclerView.ViewHolder,
        direction: Int,
    ) {
        val position = viewHolder.bindingAdapterPosition
        if (position == RecyclerView.NO_POSITION) return
        val entry = adapterProvider()?.itemAt(position) ?: return
        onSwiped(entry)
    }

    override fun onChildDraw(
        canvas: Canvas,
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        dX: Float,
        dY: Float,
        actionState: Int,
        isCurrentlyActive: Boolean,
    ) {
        val item = viewHolder.itemView
        if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && dX < 0f) {
            val context = item.context
            val density = context.resources.displayMetrics.density
            val revealWidth = item.width.toFloat()
            val left = (item.right + dX).coerceAtLeast(item.left - revealWidth)
            background.color = if (isCurrentlyActive) 0xFFE5484D.toInt() else 0xFFC9353A.toInt()
            canvas.save()
            canvas.clipRect(left, item.top.toFloat(), item.right.toFloat(), item.bottom.toFloat())
            canvas.drawRect(left, item.top.toFloat(), item.right.toFloat(), item.bottom.toFloat(), background)
            if (labelSize == 0f) labelSize = 15f * context.resources.displayMetrics.scaledDensity
            labelPaint.textSize = labelSize
            val textWidth = labelPaint.measureText(SWIPE_LABEL)
            val baseline =
                (item.top + item.bottom) / 2f - (labelPaint.descent() + labelPaint.ascent()) / 2f
            val textLeft = item.right - textWidth - 24f * density
            if (textLeft >= left) canvas.drawText(SWIPE_LABEL, textLeft, baseline, labelPaint)
            canvas.restore()
        }
        super.onChildDraw(canvas, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
    }

    companion object {
        private const val SWIPE_LABEL = "删除"
    }
}
