// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/**
 * 数字面板左下角「回字母页」的墨色左箭头。
 *
 * 与 [ReferenceReturnIcon]、[ReferenceEmojiIcon] 同一套画法：纯描边、按宽度等比缩放、
 * 不依赖字体里的 `←` 字形（不同设备的箭头粗细与基线差得很远，字号的自动缩字还会把它压扁）。
 * 比例照参考图量得：箭头宽 : 高 ≈ 1 : 0.63，笔画 ≈ 宽的 7%。
 */
object ReferenceBackIcon {
    fun draw(canvas: Canvas, cx: Float, cy: Float, width: Float, color: Int) {
        val unit = width / 32f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * unit
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val path = Path().apply {
            // 横杠从右端画到左端，箭头在左端张开。
            moveTo(cx + 14 * unit, cy)
            lineTo(cx - 13 * unit, cy)
            moveTo(cx - 13 * unit, cy)
            lineTo(cx - 3 * unit, cy - 10 * unit)
            moveTo(cx - 13 * unit, cy)
            lineTo(cx - 3 * unit, cy + 10 * unit)
        }
        canvas.drawPath(path, paint)
    }
}
