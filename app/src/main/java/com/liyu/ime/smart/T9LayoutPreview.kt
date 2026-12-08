// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.ClipData
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.DragEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.view.ViewCompat
import com.liyu.ui.settingskit.Palette
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 预览用的是运行时的列权重、动作顺序与底排高度，所以拖动能直接落到真实键位。
 *
 * 交互：
 * - 顶部把手上下拖 = 整体按键高度；
 * - 底排每一格上沿上下各 12–16 dp 的命中带里**竖向**拖动 = 这一格的单独高度；同一条命中带
 *   里点一下仍然是选中那一格的功能键，按住不动仍然是拖放（命中带和点选/拖放互不抢）；
 * - 长按功能键开始拖放：落到另一个功能键是交换，落到键库里是收起；
 * - 长按键库里的功能拖出来，落到功能槽就是放置或替换。
 *
 * 把手只在**被按住的那一格**上画（默认不画），松手 150ms 内淡出；长按拖动时系统拖影
 * 只画被按住的那一个键，整块预览不动、不缩放、不变透明。
 */
class T9LayoutPreview(context: Context, private val palette: Palette) : View(context) {
    var config = T9LayoutConfig()
        set(value) {
            field = value
            requestLayout()
            invalidate()
        }
    var selected = "height"
        set(value) {
            field = value
            invalidate()
        }
    var onSelect: (String) -> Unit = {}
    var onHeight: (Int) -> Unit = {}
    var onSwap: (Int, Int) -> Unit = { _, _ -> }
    /** 从键库拖出来的功能放到某个槽位。 */
    var onPlace: (Int, String) -> Unit = { _, _ -> }
    /** 底排某一格的单独高度；0 表示恢复跟随默认。 */
    var onBottomHeight: (Int, Int) -> Unit = { _, _ -> }
    /** 一次连续拖动（整体高度或单键高度）开始；撤销点在这里压一次。 */
    var onAdjustStart: () -> Unit = {}
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hits = linkedMapOf<String, RectF>()
    private val handles = linkedMapOf<String, RectF>()
    private val density = resources.displayMetrics.density
    /** 判定「这是拖动而不是点一下」的位移阈值；和系统的拖动手势起点一致。 */
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val accent = if (palette.dark) 0xff6aa6ff.toInt() else 0xff126dc0.toInt()
    private fun d(value: Float) = value * density
    private var startY = 0f
    private var startX = 0f
    private var startHeight = 64
    private var startBottomHeight = 0
    private var downTime = 0L
    private var source: String? = null
    /**
     * 落手时命中的高度把手（`handle` / `bottom:N`），还没决定要调高。
     *
     * 命中带故意做得比把手宽（键顶边上下各 12–16 dp），所以不能一按下就进「调高」：手指
     * 纯点一下仍然要能选中那一格的功能键，长按不动仍然要能拖放。真正切换成调高的条件是
     * 「竖向位移超过 touchSlop」。
     */
    private var heightTarget: String? = null
    /** 已经进入调高：此后的位移只改高度，松手不再触发点选/拖放。 */
    private var adjusting = false
    private var dragTarget: Int? = null
    private var draggedSlot: Int? = null
    /** 正在显示把手的那一格；null 表示一格都不画。 */
    private var handleKey: String? = null
    private var handleAlpha = 0f
    private var fadeTick: Runnable? = null
    private var activePointer = -1

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "九宫格预览。按住某个键上沿的把手拖动可以调整整体或单键高度；" +
            "长按功能键拖到另一个功能键可以互换，拖到键库收起，从键库拖出来可以添加或替换。"
        setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_LOCATION -> {
                    dragTarget = slotAt(event.x, event.y)
                    invalidate()
                    true
                }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> {
                    dragTarget = null
                    draggedSlot = null
                    invalidate()
                    true
                }
                DragEvent.ACTION_DROP -> {
                    val target = slotAt(event.x, event.y)
                    dragTarget = null
                    draggedSlot = null
                    invalidate()
                    val payload = event.clipData?.getItemAt(0)?.text?.toString().orEmpty()
                    if (target != null) {
                        when {
                            payload.startsWith(SLOT_PREFIX) -> {
                                val from = payload.removePrefix(SLOT_PREFIX).toIntOrNull()
                                if (from != null && from != target) onSwap(from, target) else onSelect("function:$target")
                            }
                            payload.startsWith(ACTION_PREFIX) -> onPlace(target, payload.removePrefix(ACTION_PREFIX))
                        }
                    }
                    true
                }
                else -> true
            }
        }
    }

    /** 这个位置上是哪个功能槽；空格与侧栏不算。 */
    private fun slotAt(x: Float, y: Float): Int? =
        hits.entries.firstOrNull { it.key.startsWith("function:") && it.value.contains(x, y) }
            ?.key?.removePrefix("function:")?.toIntOrNull()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        // 底排只按**固定基准行高**预留，不取底排里最高的那一格：单格拉高时整块预览的测量高度
        // 必须不变，否则视图长高会把预览顶边顶上去（所在布局底部对齐），看起来像整块键盘
        // 往上跑，还会顺带压到上面的字母行。拉高的那一格向上长、盖在字母区上，其它键不动。
        val desired = d(32f + config.keyHeight(w / density) * 3 + T9LayoutConfig.ACTION_HEIGHT + 7f).roundToInt()
        val previewBudget = (resources.displayMetrics.heightPixels * .52f).roundToInt().coerceAtLeast(d(160f).roundToInt())
        setMeasuredDimension(w, resolveSize(minOf(desired, previewBudget), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        hits.clear()
        handles.clear()
        paint.color = if (palette.dark) 0xff24262b.toInt() else 0xffd5d7de.toInt()
        canvas.drawRoundRect(0f, d(30f), width.toFloat(), height.toFloat(), d(15f), d(15f), paint)
        paint.color = palette.muted
        val bodyTop = d(BODY_TOP_DP)
        // 整体高度把手：只在用户按住它时才画。
        val topHandle = RectF(width / 2f - d(18f), d(12f), width / 2f + d(18f), d(16f))
        handles["handle"] = topHandle
        drawHandleIfActive(canvas, "handle", topHandle)
        // 底排先定「行」，再让每一格按自己的高度贴底对齐——与运行时 T9Window 同一条规则
        // （行高 = 52 dp 或最高那一格）。以前只按 52 dp 留行位却按各自高度画格，单格拉高后
        // 键帽背景会越过行顶、压进字母行，看起来就像「符号键高度/背景坏了」。
        val bottomRow = T9PreviewBottomRow.metrics(
            config = config,
            density = density,
            bodyTop = bodyTop,
            bodyBottom = height - d(4f),
        )
        val gridBottom = bottomRow.bandTop
        val rowHeight = (gridBottom - bodyTop) / 3f
        val columns = config.columns(width.toFloat(), d(3f))
        val unit = columns.unit
        val side = RectF(columns.sideStart, bodyTop, columns.sideStart + columns.side, gridBottom)
        hits["side"] = side
        drawKey(canvas, side, "", "side", function = true)
        val visible = config.symbols.take(4)
        visible.forEachIndexed { index, text ->
            drawText(canvas, text, side.centerX(), side.top + side.height() * (index + .5f) / visible.size, 17f, palette.ink)
        }
        if (config.symbols.size > 4) drawText(canvas, "⋮", side.right - d(8f), side.bottom - d(10f), 12f, palette.muted)
        val letters = listOf("@/.", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")
        letters.forEachIndexed { index, label ->
            val x = columns.gridStart + index % 3 * unit
            val y = bodyTop + index / 3 * rowHeight
            drawKey(canvas, RectF(x, y, x + unit, y + rowHeight), label, "height")
        }
        repeat(3) { index ->
            val box = RectF(columns.railStart, bodyTop + index * rowHeight, columns.railStart + unit, bodyTop + (index + 1) * rowHeight)
            val id = "function:$index"
            hits[id] = box
            drawKey(canvas, box, T9LayoutConfig.label(config.functions[index]), id, function = true,
                accent = config.functions[index] == "enter", empty = config.functions[index].isEmpty())
        }
        val bottomUnit = (width - d(6f)) / 7f
        var x = d(3f)
        T9LayoutConfig.BOTTOM_CELLS.forEachIndexed { cell, index ->
            val w = bottomUnit * if (index == -1) 3f else 1f
            // 每一格只按自己的高度画（0 = 跟随默认，见 bottomHeight），底边贴齐行底；
            // 高度不会超过底排行，所以键帽背景永远完整落在该格内。
            val cellHeight = bottomRow.heightOf(cell)
            val box = RectF(x, bottomRow.bandBottom - cellHeight, x + w, bottomRow.bandBottom)
            val id = if (index == -1) "height" else "function:$index"
            if (index != -1) hits[id] = box
            drawKey(canvas, box, if (index == -1) "空格" else T9LayoutConfig.label(config.functions[index]), id,
                function = index != -1, accent = index != -1 && config.functions[index] == "enter",
                empty = index != -1 && config.functions[index].isEmpty())
            // 每一格都有独立的高度把手（含回车这类角键）：命中带在键的上沿，上下各留一段，
            // 整格宽都算。上一版只有 centerX±16dp、顶边上下 4/5 dp 的一条细线，指头稍微偏
            // 一点就落到键身，被长按拖放抢走，于是「按在键内 4px 就不保存高度」。
            val handle = RectF(
                box.left,
                config.bottomHandleTop(box.top, density),
                box.right,
                config.bottomHandleBottom(box.top, density),
            )
            handles["bottom:$cell"] = handle
            drawHandleIfActive(canvas, "bottom:$cell", handle)
            x += w
        }
    }

    /** 只画当前按住的那一格的把手；其余时刻一格都不画。 */
    private fun drawHandleIfActive(canvas: Canvas, key: String, handle: RectF) {
        if (handleKey != key || handleAlpha <= 0f) return
        paint.style = Paint.Style.FILL
        paint.color = palette.muted
        paint.alpha = (handleAlpha * 255).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(handle, handle.height() / 2f, handle.height() / 2f, paint)
        paint.alpha = 255
    }

    /** 按下命中带：这一格立刻显示把手。 */
    private fun showHandle(key: String) {
        fadeTick?.let { removeCallbacks(it) }
        fadeTick = null
        handleKey = key
        handleAlpha = 1f
        invalidate()
    }

    /** 松手/取消：把手淡出，不留残影。 */
    private fun fadeOutHandle() {
        if (handleKey == null) return
        fadeTick?.let { removeCallbacks(it) }
        val start = SystemClock.uptimeMillis()
        val tick = object : Runnable {
            override fun run() {
                val elapsed = SystemClock.uptimeMillis() - start
                handleAlpha = (1f - elapsed / HANDLE_FADE_MS).coerceIn(0f, 1f)
                if (handleAlpha <= 0f) {
                    handleKey = null
                    fadeTick = null
                    invalidate()
                    return
                }
                invalidate()
                postOnAnimation(this)
            }
        }
        fadeTick = tick
        postOnAnimation(tick)
    }

    private fun drawKey(canvas: Canvas, bounds: RectF, label: String, id: String, function: Boolean = false,
        accent: Boolean = false, empty: Boolean = false) {
        // 内缩与圆角与运行时 T9Window 的键帽逐像素同源：3 dp 内缩、7 dp 圆角。键高为 0 时
        // 不画（否则会在别的格上留下一条半截背景）。
        if (bounds.width() <= d(KEYCAP_INSET_DP) * 2f || bounds.height() <= d(KEYCAP_INSET_DP) * 2f) return
        val box = RectF(bounds).apply { inset(d(KEYCAP_INSET_DP), d(KEYCAP_INSET_DP)) }
        paint.style = Paint.Style.FILL
        paint.color = when {
            function -> if (palette.dark) 0xff454545.toInt() else 0xffb4b7c1.toInt()
            else -> palette.group
        }
        canvas.drawRoundRect(box, d(KEYCAP_RADIUS_DP), d(KEYCAP_RADIUS_DP), paint)
        val held = draggedSlot != null && id == "function:$draggedSlot"
        if (selected == id || held || dragTarget != null && id == "function:$dragTarget") {
            paint.style = Paint.Style.STROKE
            paint.color = this.accent
            paint.strokeWidth = d(if (held) 2.5f else if (dragTarget != null) 2.5f else 1.3f)
            canvas.drawRoundRect(box, d(KEYCAP_RADIUS_DP), d(KEYCAP_RADIUS_DP), paint)
            paint.style = Paint.Style.FILL
        }
        if (empty) {
            // 空位只画一个虚线感的浅框，表示这个位置可以放键。
            paint.style = Paint.Style.STROKE
            paint.color = palette.muted
            paint.strokeWidth = d(1f)
            canvas.drawLine(box.centerX() - d(8f), box.centerY(), box.centerX() + d(8f), box.centerY(), paint)
            paint.style = Paint.Style.FILL
            return
        }
        val ink = palette.ink
        when (label) {
            "☺" -> ReferenceEmojiIcon.draw(canvas, box.centerX(), box.centerY(), d(20f), ink)
            "↵" -> ReferenceReturnIcon.draw(canvas, box.centerX(), box.centerY(), d(23f), ink)
            "" -> Unit
            else -> drawText(canvas, label, box.centerX(), box.centerY(), if (label.length > 3) 13f else 15f, ink)
        }
    }

    private fun drawText(canvas: Canvas, label: String, x: Float, y: Float, size: Float, color: Int) {
        paint.color = color
        paint.typeface = Typeface.DEFAULT
        paint.textSize = size * resources.displayMetrics.scaledDensity
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(label, x, y - (paint.ascent() + paint.descent()) / 2, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 多指以主指针为准：第二根手指按下时什么都不做，免得换掉正在调的那一格。
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointer = event.getPointerId(0)
                startX = event.x
                startY = event.y
                downTime = event.eventTime
                startHeight = config.keyHeight(width / density).roundToInt()
                // 顶部的整体高度把手是一条独立于键面的条带；底排的把手在每一格的上沿。
                val topHandle = event.y < d(TOP_HANDLE_ZONE_DP)
                val cellHandle = if (topHandle) null else
                    handles.entries.firstOrNull { it.key.startsWith("bottom:") && it.value.contains(event.x, event.y) }?.key
                heightTarget = when {
                    topHandle -> "handle"
                    cellHandle != null -> cellHandle
                    else -> null
                }
                if (heightTarget?.startsWith("bottom:") == true) {
                    startBottomHeight = config.bottomHeight(heightTarget!!.removePrefix("bottom:").toIntOrNull() ?: 0)
                }
                // 点选/拖放仍然按「这一格是什么」决定，和高度命中带互不影响：按在命中带里
                // 点一下照样选中那一格，长按不动照样能拖放。
                source = if (topHandle) "handle"
                    else hits.entries.firstOrNull { it.value.contains(event.x, event.y) }?.key ?: "height"
                adjusting = false
                heightTarget?.let(::showHandle)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activePointer)
                if (index < 0) return true
                val y = event.getY(index)
                val x = event.getX(index)
                val target = heightTarget
                // 竖向位移过 slop 才把「按在把手附近」升级成「正在调高」；撤销点在升级时才压，
                // 一次拖动只压一步，也不会因为纯点一下而多出一个撤销点。
                if (!adjusting && target != null &&
                    abs(y - startY) >= touchSlop && abs(y - startY) >= abs(x - startX)
                ) {
                    adjusting = true
                    onAdjustStart()
                }
                if (adjusting) {
                    when {
                        target == "handle" ->
                            onHeight((startHeight + (startY - y) / density / 3f).roundToInt().coerceIn(44, 110))
                        target?.startsWith("bottom:") == true -> {
                            val cell = target.removePrefix("bottom:").toIntOrNull()
                            if (cell != null) {
                                // 1:1 跟手：手指位移多少 px，这一格就长/矮多少 px（dp 与 px 只是
                                // 同一个位移换单位），下限是 MIN_BOTTOM_HEIGHT，上限取可用高度。
                                val moved = (startBottomHeight + (startY - y) / density).roundToInt()
                                onBottomHeight(cell, moved.coerceIn(T9LayoutConfig.MIN_BOTTOM_HEIGHT, maxBottomHeightDp()))
                            }
                        }
                    }
                    return true
                }
                if (source?.startsWith("function:") == true &&
                    event.eventTime - downTime >= ViewConfiguration.getLongPressTimeout()
                ) {
                    startSlotDrag(source?.removePrefix("function:")?.toIntOrNull())
                    source = null
                    heightTarget = null
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                // 调高中松手：高度已经逐帧保存，这里只收尾；不要把这次拖动当成点选。
                if (!adjusting && !source.isNullOrEmpty() && source != "handle" &&
                    abs(event.x - startX) < d(12f) && abs(event.y - startY) < d(12f)
                ) {
                    onSelect(source ?: "height")
                }
                dragTarget = null
                source = null
                heightTarget = null
                adjusting = false
                fadeOutHandle()
                invalidate()
                performClick()
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                source = null
                dragTarget = null
                heightTarget = null
                adjusting = false
                fadeOutHandle()
                invalidate()
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }

    /**
     * 这一格最高能长到多少 dp：不越过上一行文字下沿（[T9LayoutConfig.maxVisibleBottomHeight]），
     * 也不越过预览顶边、且整行底排最多占正文的 [T9PreviewBottomRow.MAX_BAND_SHARE]——拖到超过
     * 行高上限的数值画不出来，手指会看起来「拖不动」，所以上限与绘制同源。
     */
    private fun maxBottomHeightDp(): Int {
        val bodyArea = (height - d(4f) - d(BODY_TOP_DP)).coerceAtLeast(0f)
        val shareCap = (bodyArea * T9PreviewBottomRow.MAX_BAND_SHARE / density).toInt()
        return minOf(config.maxVisibleBottomHeight, shareCap)
            .coerceAtLeast(T9LayoutConfig.MIN_BOTTOM_HEIGHT)
    }

    /**
     * 长按功能键把这一格交给系统拖放，落点由拖放监听统一处理（键位交换 / 收进键库）。
     *
     * 拖影只画被按住的那一个键：以前用 `DragShadowBuilder(this)` 把**整个预览**当成
     * 拖动物体，长按后整块键盘浮起来、半透明错位（用户看到的现象）。这里改成键级拖影，
     * 预览本身不位移、不缩放、不变透明度，只有被按住的那一格描边。
     */
    private fun startSlotDrag(slot: Int?) {
        if (slot == null) return
        val box = hits["function:$slot"] ?: return
        val w = box.width().roundToInt().coerceAtLeast(1)
        val h = box.height().roundToInt().coerceAtLeast(1)
        val label = T9LayoutConfig.label(config.functions.getOrElse(slot) { "" })
        draggedSlot = slot
        invalidate()
        val shadow = DragKeyShadow(context, label, if (palette.dark) 0xff454545.toInt() else 0xffb4b7c1.toInt(),
            palette.ink, accent)
        ViewCompat.startDragAndDrop(
            this,
            ClipData.newPlainText("t9-slot", SLOT_PREFIX + slot),
            KeyShadowBuilder(shadow, w, h),
            SLOT_PREFIX + slot,
            0,
        )
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    /** 拖影就是这一格键帽本身：不大不小，跟着手指走。 */
    private class KeyShadowBuilder(
        private val key: View,
        private val shadowWidth: Int,
        private val shadowHeight: Int,
    ) : android.view.View.DragShadowBuilder(key) {
        init {
            key.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(shadowWidth, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(shadowHeight, android.view.View.MeasureSpec.EXACTLY),
            )
            key.layout(0, 0, shadowWidth, shadowHeight)
        }

        override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
            outShadowSize.set(shadowWidth, shadowHeight)
            outShadowTouchPoint.set(shadowWidth / 2, shadowHeight / 2)
        }

        override fun onDrawShadow(canvas: Canvas) {
            key.draw(canvas)
        }
    }

    /** 单个功能键的拖影：圆角键帽 + 居中键帽文字 + 强调色描边。 */
    private class DragKeyShadow(
        context: Context,
        private val label: String,
        private val fill: Int,
        private val ink: Int,
        private val accent: Int,
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val density = resources.displayMetrics.density

        override fun onDraw(canvas: Canvas) {
            val inset = 2f * density
            val box = RectF(inset, inset, width - inset, height - inset)
            paint.style = Paint.Style.FILL
            paint.color = fill
            canvas.drawRoundRect(box, 6f * density, 6f * density, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.color = accent
            canvas.drawRoundRect(box, 6f * density, 6f * density, paint)
            if (label.isEmpty()) return
            paint.style = Paint.Style.FILL
            paint.color = ink
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 15f * resources.displayMetrics.scaledDensity
            canvas.drawText(label, width / 2f, height / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
        }
    }

    companion object {
        const val SLOT_PREFIX = "slot:"
        const val ACTION_PREFIX = "action:"

        /** 把手淡出时长（ms）：松手后不留残影。 */
        const val HANDLE_FADE_MS = 150f

        /**
         * 底排单格的「调高」命中带不再在这里定义：
         *
         * 以前是「格子布局上边 ± 16/12 dp」，而键帽画的时候又内缩 3 dp，于是可见上沿
         * 上面只有 13 dp、下面只剩 9 dp——手指落在可见上沿下方 13 dp（实测 40 px）就掉出
         * 命中带，只有贴着描边才进得去。现在统一由 [T9LayoutConfig.bottomHandleTop] /
         * [T9LayoutConfig.bottomHandleBottom] 按**可见键帽上沿** −12/+16 dp 计算，横向取整格。
         */

        /** 顶部整体高度把手所在的条带高度（dp），在键盘主体之上，不和任何键重叠。 */
        const val TOP_HANDLE_ZONE_DP = 30f

        /** 键盘主体（字母格／符号列）的顶边（dp）。 */
        const val BODY_TOP_DP = 33f

        /** 键帽在格子里内缩的边距（dp）：与运行时 T9Window 的 `dp(3)` 同值。 */
        const val KEYCAP_INSET_DP = 3f

        /** 键帽圆角（dp）：与运行时 T9Window 的 `dp(7)` 同值。 */
        const val KEYCAP_RADIUS_DP = 7f
    }
}

/**
 * 九宫格预览底排的可见几何（纯计算，便于单测）。
 *
 * 运行时 `T9Window` 把底排当**一整行**：行高取「52 dp 与最高那一格中的较大者」，格底对齐，
 * 每格按自己的高度向上长。预览此前只按 52 dp 留行位、却按各自高度画格——单格拉高后键帽
 * 背景越过行顶、压进字母行（用户看到的「符号键高度/背景异常」）。这里把同一套规则抽出来：
 * 先定行，再把每一格收进行内，谁也不可能画到行外。
 */
internal object T9PreviewBottomRow {
    /** 行高上限占正文（键区可用高度）的比例：极端配置下也给字母行留一半。 */
    const val MAX_BAND_SHARE = 0.5f

    /**
     * 一行底排的几何：行顶/行底（px）与每一格的高度（px），顺序同 [T9LayoutConfig.BOTTOM_CELLS]。
     */
    data class Metrics(val bandTop: Float, val bandBottom: Float, val cellHeights: List<Float>) {
        val bandHeight: Float get() = bandBottom - bandTop

        /** 第 [cell] 格的可见高度：永远不小于 0，也不超过行高。 */
        fun heightOf(cell: Int): Float = cellHeights.getOrElse(cell) { 0f }
    }

    /**
     * @param bodyTop 键区顶边（px）
     * @param bodyBottom 键区底边（px，即预览底边减去留白）
     */
    fun metrics(
        config: T9LayoutConfig,
        density: Float,
        bodyTop: Float,
        bodyBottom: Float,
    ): Metrics {
        val available = (bodyBottom - bodyTop).coerceAtLeast(0f)
        // 行高 = 运行时同一条口径（52 dp 或最高那一格），再收在可用高度的上限内。
        val wanted = config.actionHeight * density
        val band = minOf(wanted, available * MAX_BAND_SHARE).coerceAtLeast(0f)
        val bandTop = bodyBottom - band
        val heights = T9LayoutConfig.BOTTOM_CELLS.indices.map { cell ->
            (config.bottomHeight(cell) * density).coerceIn(0f, band)
        }
        return Metrics(bandTop, bodyBottom, heights)
    }
}
