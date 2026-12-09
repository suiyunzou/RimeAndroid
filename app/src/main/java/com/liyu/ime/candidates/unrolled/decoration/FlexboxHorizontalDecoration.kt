// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.liyu.ime.candidates.unrolled.decoration

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.google.android.flexbox.FlexboxLayoutManager

class FlexboxHorizontalDecoration(
    val drawable: Drawable,
    /** 每个条目左右各补的格间距（px）之和；0 表示只画分隔线、不改变排布。 */
    private val horizontalGap: Int = 0,
) : RecyclerView.ItemDecoration() {
    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State,
    ) {
        outRect.bottom = drawable.intrinsicHeight
        if (horizontalGap > 0) {
            // 左右对半分：相邻两枚之间正好是 horizontalGap，首尾只占半格，
            // 面板左右不会多出一条比候选间距更宽的边距。
            val half = horizontalGap / 2
            outRect.left = half
            outRect.right = horizontalGap - half
        }
    }

    override fun onDraw(
        c: Canvas,
        parent: RecyclerView,
        state: RecyclerView.State,
    ) {
        val layoutManager = parent.layoutManager as FlexboxLayoutManager
        for (i in 0 until layoutManager.childCount) {
            val view = parent.getChildAt(i)
            val left = view.left
            val right = view.right
            val top = view.bottom
            val bottom = view.bottom + drawable.intrinsicHeight
            drawable.setBounds(left, top, right, bottom)
            drawable.draw(c)
        }
    }
}
