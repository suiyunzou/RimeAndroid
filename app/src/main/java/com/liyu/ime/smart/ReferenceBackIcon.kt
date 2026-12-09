// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/**
 * 「回字母页」的线稿返回箭头（微信符号页那一枚），与折返的回车箭头 [ReferenceReturnIcon]
 * 不是同一种图形：它是一条横杆加一个向左的尖角，没有折返的短竖。
 *
 * 比例取自参考图实测（箭头 40 × 24 px、笔画 5 px，长宽比 0.6）：这里以 `width` 为箭头的
 * 标称宽度，`unit = width / 40`，所以半宽 20 unit、半高 12 unit、尖角两臂水平投影 14 unit、
 * 笔画 5 unit（= 0.125 × 宽度）。键帽宽窄变化时整体等比缩放，不会一根粗一根细。
 */
object ReferenceBackIcon {
    fun draw(canvas: Canvas, cx: Float, cy: Float, width: Float, color: Int) {
        if (width <= 0f) return
        val unit = width / 40f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 5f * unit
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val tipX = cx - 20f * unit
        val tailX = cx + 20f * unit
        val shoulderX = tipX + 14f * unit
        val path = Path().apply {
            // 横杆：从尖角一直拉到右端。
            moveTo(tipX, cy)
            lineTo(tailX, cy)
            // 尖角两臂：上下各 12 unit，与横杆共用同一个圆角接点。
            moveTo(shoulderX, cy - 12f * unit)
            lineTo(tipX, cy)
            lineTo(shoulderX, cy + 12f * unit)
        }
        canvas.drawPath(path, paint)
    }
}
