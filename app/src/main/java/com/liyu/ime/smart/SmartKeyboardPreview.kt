package com.liyu.ime.smart

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import com.liyu.data.theme.ColorManager
import com.liyu.ui.settingskit.MotionPreview
import kotlin.math.roundToInt

/** Live, local settings preview. It reads the same preferences as the real keyboard. */
class SmartKeyboardPreview(context: Context) : View(context), MotionPreview {
    /** 开关某项后在这块预览里放一次的轻量演示；不弹新页面。 */
    enum class DemoKind { CORRECTION, SENTENCE, FUZZY, GLIDE, CURSOR }

    /**
     * 设置卡片下方那条预览条循环播放的效果。
     *
     * 每个开关挑一种：整句候选排到第一位、手指划过键位、按住回车、键帽角标、拨动 ⌫、
     * 底部功能栏显现，以及复制后的粘贴建议。它们只画在这块预览里，不改任何偏好。
     */
    enum class MotionDemo { SENTENCE, GLIDE, ENTER_HOLD, KEY_BADGE, BACKSPACE_FLICK, FOOTER_BAR, CLIPBOARD_HINT }

    private val prefs = SmartInputPrefs(context)
    private val displayPrefs = ReferenceDisplayPrefs(context)
    private val t9Prefs = T9LayoutPrefs(context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelInk = Rect()
    private val bindingHint = KeyBindingHint(context)
    private val boxes = mutableListOf<Pair<String, RectF>>()
    private var selectedAnchor: Pair<String, RectF>? = null
    private var demoKind: DemoKind? = null
    private var demoProgress = 0f
    private var demoAnimator: android.animation.ValueAnimator? = null

    // —— 循环演示（设置卡片下方那条预览）——
    private var motionDemo: MotionDemo? = null
    private var motionEnabled = true
    private var motionRunning = false
    private var motionProgress = 0f
    private var motionStart = 0L
    private val motionVisibleRect = Rect()
    private val motionTick = Runnable { tickMotion() }

    /** 仅用于 FOOTER_BAR 演示：底部功能栏的显现比例，0 表示收起（键盘变矮）。 */
    private var footerScale = 1f

    /**
     * 演示悬浮面板不透明度（30–100）。设置后预览会先画一页背景，再把键盘按这个透明度
     * 叠上去，用来解释「悬浮面板不透明度」这个滑杆；null 表示普通不透明预览。
     */
    var panelAlphaPercent: Int? = null
        set(value) {
            val next = value?.coerceIn(30, 100)
            if (field == next) return
            field = next
            invalidate()
        }
    var dark = false
    var gestureUp: Boolean? = null
    var onKey: ((String) -> Unit)? = null
    var onKeyAnchor: ((String, RectF) -> Unit)? = null
    var layoutOverride: String? = null
        set(value) { field = value; requestLayout(); invalidate() }

    /**
     * 预览数字页：`row` 画横排十列数字页，`t9` 画九宫格样式数字页，`null` 画当前字母键盘。
     *
     * 「按键 → 数字键」两组选项靠它显示形态差别，所以只画能认出形态的部分：数字格与功能键列。
     */
    var numberPage: String? = null
        set(value) { field = value; requestLayout(); invalidate() }
    private val t9 get() = (layoutOverride ?: prefs.layout) == "t9"
    private val legacyScale get() = (prefs.legacyReferenceKeyboardHeight + 36) / 248f

    // The live action row keeps the nominal ACTION_HEIGHT; only the footer row is scaled.
    private val actionHeight get() = ReferenceQwertyGeometry.ACTION_HEIGHT
    private val footerHeight get() = ReferenceQwertyGeometry.FOOTER_HEIGHT * legacyScale
    fun keyBounds(key: String): RectF? = (selectedAnchor?.takeIf { it.first == key }
        ?: boxes.firstOrNull { it.first == key })?.second?.let {
        RectF(
            it.left*drawingScale+drawingOffsetX,
            it.top*drawingScale+drawingOffsetY,
            it.right*drawingScale+drawingOffsetX,
            it.bottom*drawingScale+drawingOffsetY,
        )
    }
    var underWheelPreview = false
        set(value) { field = value; invalidate() }
    var showGestureHints = true
    var showCandidates = true
        set(value) { field=value; requestLayout(); invalidate() }

    /**
     * 一页预览共用的偏好快照。
     *
     * 预览不再在绘制时各自读偏好：同一页里几张预览同时显示同一个开关的效果时，各自读盘
     * 会让没被重画的那张停在旧值上（关掉按键角标后旁边的示意图还留着角标）。页面 `render()`
     * 取一次快照，开关回调里 [applyState] 换一次，几张预览永远画同一个状态。
     *
     * 只放**真的会改变预览画面**的项：底部功能栏、按键角标与按键提示。三者都由
     * [KeyBadgePolicy] 判定，与实时键盘同一处，开关一换预览就换。
     */
    data class State(
        val footerBar: Boolean,
        val keySymbol: Boolean,
        val keyHint: Boolean = true,
    ) {
        companion object {
            fun fromPrefs(): State =
                runCatching {
                    val keyboard = com.liyu.data.prefs.AppPrefs.defaultInstance().keyboard
                    State(
                        footerBar = keyboard.showFooterBar.getValue(),
                        keySymbol = !keyboard.hideKeySymbol.getValue(),
                        keyHint = !keyboard.hideKeyHint.getValue(),
                    )
                }.getOrDefault(State(footerBar = true, keySymbol = true, keyHint = true))
        }
    }

    /** 当前绘制用的偏好快照。 */
    private var state = State.fromPrefs()

    /** 换一份快照并重画；页面级刷新走这里，不重建视图。 */
    fun applyState(value: State) {
        val previous = state
        state = value
        // 角标动效卡的「开/关」是建卡时通过 setMotion 定的，页面只换快照的话那张卡会
        // 一直播放旧状态——用户关掉「显示按键角标」后卡片与示意图纹丝不动就是这个原因。
        if (motionDemo == MotionDemo.KEY_BADGE && value.keySymbol != motionEnabled) {
            setMotion(MotionDemo.KEY_BADGE, value.keySymbol)
        }
        if (previous == value) {
            invalidate()
            return
        }
        requestLayout()
        invalidate()
    }

    /** Whether the keyboard's globe/voice footer bar is enabled in settings. */
    private val footerBarEnabled: Boolean
        get() = state.footerBar

    /** 与实机同一个偏好：按键角标关掉时预览也不画角标。 */
    private val hideKeySymbol: Boolean
        get() = !state.keySymbol
    private var bottomBarRequested = false

    /** Draws the globe/voice bar; follows the "show footer bar" setting we preview. */
    var showBottomBar: Boolean
        get() = bottomBarRequested && (motionDemo == MotionDemo.FOOTER_BAR || footerBarEnabled)
        set(value) { bottomBarRequested = value; requestLayout(); invalidate() }
    var keyboardBodyHeight = SmartInputPrefs(context).referenceKeyboardHeight
        set(value) { field=value.coerceIn(144,320); requestLayout(); invalidate() }
    private var drawingScale=1f
    /** 内容居中后的左上角偏移（px）：内容只占视图一部分时，触摸与 keyBounds 都要减掉它。 */
    private var drawingOffsetX=0f
    private var drawingOffsetY=0f
    /** 数字页预览的运算符列；与实机同一个 [OperatorRail]，预览里固定停在默认的 + − × ÷。 */
    private val previewRail = OperatorRail()
    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density
    init { isClickable = true; contentDescription = "键盘实时预览" }

    /**
     * 在当前预览里演示一次对应改动：候选区闪一下、画一条滑行轨迹或一个光标。
     * 只做视觉演示，不改任何偏好，也不会打开新页面。
     */
    fun playDemo(kind: DemoKind) {
        if (!isAttachedToWindow) return
        demoAnimator?.cancel()
        demoKind = kind
        demoProgress = 0f
        demoAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 760L
            addUpdateListener {
                demoProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    demoKind = null
                    demoProgress = 0f
                    invalidate()
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        demoAnimator?.cancel()
        demoAnimator = null
        demoKind = null
        // 预览随页面销毁时立刻停表：这是「不叠加第二个动画器」的唯一保证。
        stopMotion()
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------
    // 循环演示：设置卡片的预览条
    // ------------------------------------------------------------------

    /**
     * 选择这段预览要演示什么、以及开关当前是开还是关。
     *
     * 卡片建好后调用一次即可；已经挂到窗口上时立刻开始循环，否则等 attach 后自己开始。
     * 关闭状态也照样播放，只是画的是「没有这个效果」的样子，用户能看出开与不开的差别。
     */
    fun setMotion(
        demo: MotionDemo?,
        enabled: Boolean,
    ) {
        val changed = motionDemo != demo || motionEnabled != enabled
        motionDemo = demo
        motionEnabled = enabled
        // 功能栏从「收起」开始，循环里演示它展开、再收起；其它演示的 footerScale 不参与绘制。
        footerScale = 0f
        if (demo == null) {
            stopMotion()
            return
        }
        if (changed) motionProgress = 0f
        if (isAttachedToWindow && windowVisibility == View.VISIBLE) startMotion() else invalidate()
    }

    /** 从头循环播放；未挂到窗口上时是空操作。 */
    override fun startMotion() {
        if (motionDemo == null || !isAttachedToWindow) return
        motionRunning = true
        motionStart = SystemClock.uptimeMillis()
        motionProgress = 0f
        removeCallbacks(motionTick)
        postOnAnimation(motionTick)
    }

    /** 停表并丢掉动画帧；重复调用安全。 */
    override fun stopMotion() {
        motionRunning = false
        removeCallbacks(motionTick)
        motionProgress = 0f
    }

    /** 从第一帧重播当前效果。 */
    override fun replayMotion() {
        if (motionDemo == null) return
        startMotion()
    }

    /** 开关值就地变化：只换演示里的「开/关」状态并从头播放，页面不必重建。 */
    override fun applySwitchState(enabled: Boolean) {
        val demo = motionDemo ?: return
        setMotion(demo, enabled)
    }

    /** 2 秒演示 + 1 秒静止；静止期间保留最后一帧，由下一圈的淡入淡出自然接上。 */
    private fun tickMotion() {
        val demo = motionDemo ?: return
        if (!motionRunning) return
        val elapsed = (SystemClock.uptimeMillis() - motionStart).coerceAtLeast(0L)
        val cycle = elapsed % MOTION_CYCLE_MS
        val nextProgress = if (cycle < MOTION_ACTIVE_MS) cycle / MOTION_ACTIVE_MS.toFloat() else 1f
        val nextFooter =
            if (demo != MotionDemo.FOOTER_BAR) {
                footerScale
            } else if (!motionEnabled) {
                // 开关关着：功能栏本来就不在，静止帧就是「没有」。
                0f
            } else {
                // 开关开着：从收起展开，然后**停在展开**。静止帧必须等于开关状态，否则
                // 顶部常驻预览画着 🌐/🎤、这张卡片停在一帧「隐藏」上，一页里自相矛盾。
                // 下一圈从头再展开一次（循环的复位就是「重播」）。
                smooth(phase(nextProgress, .14f, .42f)).coerceIn(0f, 1f)
            }
        // 静止的一秒里画面不变，就不再逐帧重画：只在这块预览上按需 invalidate。
        if (nextProgress == motionProgress && nextFooter == footerScale) {
            postOnAnimation(motionTick)
            return
        }
        motionProgress = nextProgress
        footerScale = nextFooter
        if (isShown) {
            getLocalVisibleRect(motionVisibleRect)
            if (!motionVisibleRect.isEmpty) invalidate()
        }
        postOnAnimation(motionTick)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (motionDemo != null) startMotion()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // 页面退到后台、被别的窗口盖住或 Activity 暂停时停表，回来再自动接上。
        if (visibility == View.VISIBLE) {
            if (motionDemo != null) startMotion()
        } else {
            stopMotion()
        }
    }
    /**
     * 预览尺寸：父给宽高都自适应。
     *
     * 内容永远按固定的**设计尺寸**画好，再整体等比缩放并居中（见 [drawingScale] 的算法）。
     * 高度未定（WRAP_CONTENT）时按宽度等比返回自然高度；父给固定高度时照样返回父给的尺寸，
     * 内容在 [onDraw] 里缩到能同时放下——以前按「宽度等比」反推高度，父给的高度比自然高度
     * 矮时，动作行仍按 53 dp 画在底部、字母行按剩余空间均分，两段就会叠在一起（用户看到的
     * 「按键重叠、间距变小」）。
     */
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
        val measuredWidth=resolveSize(dp(DESIGN_WIDTH_DP).toInt(),widthMeasureSpec)
        val naturalHeight = if (t9 && numberPage == null) t9NaturalHeight(measuredWidth)
            else PreviewFit.naturalHeight(dp(DESIGN_WIDTH_DP),dp(contentDesignHeightDp()),measuredWidth)
        // 高度未定 = 父容器要自然高度；给了约束就按约束走，缩放交给 onDraw。
        val measuredHeight = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) naturalHeight
            else resolveSize(naturalHeight,heightMeasureSpec)
        setMeasuredDimension(measuredWidth,measuredHeight)
    }
    /** 字母页/数字页的内容设计高度（dp）：与绘制同一处取值，父给什么高度都能等比放下。 */
    private fun contentDesignHeightDp(): Float {
        val footer = if (showBottomBar) footerHeight else 0f
        return if (numberPage != null) {
            PreviewFit.qwertyDesignHeightDp(keyboardBodyHeight.toFloat(), 0f, footer)
        } else {
            PreviewFit.qwertyDesignHeightDp(
                keyboardBodyHeight.toFloat(),
                if (showCandidates) CANDIDATE_HEIGHT_DP else 0f,
                footer,
            )
        }
    }
    /** 九宫格按「当前宽度」排布，高度用与实机同一条公式算（px）。 */
    private fun t9NaturalHeight(widthPx:Int):Int {
        val footer = dp(footerHeight).toInt()
        return t9Prefs.boardHeight(widthPx, footer) - footer +
            (if (showCandidates) dp(CANDIDATE_HEIGHT_DP).toInt() else 0) + (if (showBottomBar) footer else 0)
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if(width<=0||height<=0)return
        // 绘制缩放取能同时放下内容的比例：父给宽高都放得下时按宽铺满，任一边不够就一起缩，
        // 内容居中、不裁剪、不重叠。
        val designWidth:Float
        val designHeight:Float
        if(t9 && numberPage == null){
            // 九宫格是宽度相关版式：设计宽度就是视图宽度，高度按同一公式算；只往下缩不放。
            designWidth=width.toFloat()
            designHeight=t9NaturalHeight(width).toFloat()
        }else{
            designWidth=dp(DESIGN_WIDTH_DP)
            designHeight=dp(contentDesignHeightDp())
        }
        val placement=PreviewFit.place(width.toFloat(),height.toFloat(),designWidth,designHeight)
        drawingScale=placement.scale
        drawingOffsetX=placement.offsetX
        drawingOffsetY=placement.offsetY
        if(drawingScale<=0f)return
        val checkpoint=canvas.save()
        canvas.translate(drawingOffsetX,drawingOffsetY)
        canvas.scale(drawingScale,drawingScale)
        // 预览永远按**当前生效的主题**取色：以前只有选中默认主题时才读 ColorManager，换成
        // 任何别的主题后预览就退回硬编码色，看起来像「换了主题预览没变」。
        fun color(key:String,fallback:Int)=runCatching{ColorManager.getColor(key)}.getOrDefault(fallback)
        val ink = color("key_text_color",if (dark) Color.WHITE else Color.BLACK)
        val keyColor = color("key_back_color",if (dark) 0xff626262.toInt() else Color.WHITE)
        val control = color("off_key_back_color",if (dark) 0xff454545.toInt() else 0xffb9bdc3.toInt())
        // 悬浮面板不透明度演示：先画一页背后的文档，再把键盘按该透明度叠上去。
        val panelAlpha = panelAlphaPercent
        if (panelAlpha != null) drawPanelBackdrop(canvas, designWidth, designHeight)
        val panelLayer =
            if (panelAlpha != null) {
                canvas.saveLayerAlpha(0f, 0f, designWidth.toFloat(), designHeight.toFloat(), panelAlpha * 255 / 100, Canvas.ALL_SAVE_FLAG)
            } else {
                -1
            }
        paint.color = color("keyboard_back_color",if (dark) 0xff292929.toInt() else 0xffd1d3d9.toInt())
        canvas.drawRoundRect(RectF(0f,0f,designWidth.toFloat(),designHeight.toFloat()),dp(18f),dp(18f),paint)
        // 数字页在实机上挂在 NoBar 窗口里：没有候选条，面板自己占满正文。
        val showsCandidates = showCandidates && numberPage == null
        val top = if (showsCandidates) dp(CANDIDATE_HEIGHT_DP) else 0f
        if (showsCandidates) {
            if (motionDemo != null) drawMotionCandidateBand(canvas, designWidth) else drawCandidateStrip(canvas, designWidth, ink)
        }
        paint.textAlign=Paint.Align.LEFT
        paint.typeface = Typeface.DEFAULT
        boxes.clear()
        val gap = dp(6f)
        // 底部功能栏演示时按 footerScale 收放，键盘行数跟着变高变矮。
        val footer = if(showBottomBar)dp(footerHeight) * footerScale else 0f
        fun draw(key:String,left:Float,y:Float,w:Float,h:Float){
            drawKey(canvas,key,RectF(left+gap/2,y,left+w-gap/2,y+h-gap),keyColor,control,ink)
        }
        if(numberPage!=null){
            drawNumberPage(canvas,top,designWidth,designHeight-footer,gap,keyColor,control,
                color("off_key_text_color",ink),ink)
        }else if(t9){
            val config = t9Prefs.config
            val actionRow = dp(config.actionHeight.toFloat())
            val bottom = designHeight - footer - dp(1f)
            val rowHeight = (bottom - top - actionRow) / 3f
            // 列几何与设置预览、运行时共用同一份（四列 + 侧栏权重）。
            val columns = config.columns(designWidth, dp(3f))
            val unit = columns.unit
            val sideWidth = columns.side
            val sideLeft = columns.sideStart
            val gridLeft = columns.gridStart
            val railLeft = columns.railStart
            fun key(action: String, label: String, left: Float, y: Float, w: Float, h: Float, function: Boolean) {
                if (h <= gap) return
                val foreground = if (function) color("off_key_text_color", ink) else ink
                drawKey(canvas, action, RectF(left+gap/2, y+gap/2, left+w-gap/2, y+h-gap/2),
                    keyColor, control, foreground, T9LayoutConfig.bindingId(action), label, function)
            }
            val grid = listOf("@/.", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")
            grid.forEachIndexed { index, label ->
                key("digit:${index+1}", label, gridLeft + index % 3 * unit, top + index / 3 * rowHeight, unit, rowHeight, false)
            }
            val gridBottom = top + rowHeight * 3f
            val symbolHeight = if (config.symbols.size <= 4) rowHeight * 3f / config.symbols.size else dp(44f)
            config.symbols.forEachIndexed { index, symbol ->
                val y = top + index * symbolHeight
                if (y < gridBottom) key("side:$symbol", symbol, sideLeft, y, sideWidth, minOf(symbolHeight, gridBottom-y), true)
            }
            repeat(3) { index ->
                val action = config.functions[index]
                key(action, T9LayoutConfig.label(action), railLeft, top + index * rowHeight, unit, rowHeight, true)
            }
            val bottomUnit = (designWidth - dp(6f)) / 7f
            var x = dp(3f)
            val bottomRowBottom = gridBottom + actionRow
            T9LayoutConfig.BOTTOM_CELLS.forEachIndexed { cell, index ->
                val w = bottomUnit * if (index == -1) 3f else 1f
                // 底排每格按自己的高度贴底对齐（空格也一样），与运行时 T9Window 逐格一致。
                val cellHeight = dp(config.bottomHeight(cell).toFloat())
                val action = if (index == -1) "space" else config.functions[index]
                key(action, if (index == -1) "" else T9LayoutConfig.label(action), x, bottomRowBottom - cellHeight, w, cellHeight, index != -1)
                x += w
            }
        }else{
            // Match the live row: Shift-width 123/emoji and a wider Return.
            // 动效卡片的预览只有 150 dp 高，按原比例画会让 53 dp 的动作行占掉一半，
            // 所以演示时把动作行压到 66%，字母行才留得下可辨认的高度。
            val actionH = if (motionDemo != null) dp(actionHeight * 0.66f) else dp(actionHeight)
            val bottomWeights=listOf(15f,15f,50f,20f)
            val rows=listOf("qwertyuiop".map{it.toString()},"asdfghjkl".map{it.toString()},listOf("shift")+"zxcvbnm".map{it.toString()}+"backspace",listOf("123","emoji","space","enter"))
            rows.forEachIndexed { row,keys ->
                if (row < 3) {
                    val rh = (designHeight-top-footer-actionH)/3f
                    val caps = ReferenceQwertyGeometry.row(384f, row)
                    keys.zip(caps).forEach { (key, cap) ->
                        val bounds = if (key == "shift" || key == "backspace") {
                            val x = if (key == "shift") 0f else designWidth * .85f
                            val y = top+row*rh+(rh-actionH)/2
                            RectF(x+gap/2, y+gap/2, x+designWidth*.15f-gap/2, y+actionH-gap/2)
                        } else RectF(dp(cap.left), top+row*rh+dp(ReferenceQwertyGeometry.GAP_Y / 2), dp(cap.left+cap.width), top+(row+1)*rh-dp(ReferenceQwertyGeometry.GAP_Y / 2))
                        drawKey(canvas, key, bounds, keyColor, control, ink)
                    }
                    return@forEachIndexed
                }
                val indent=if(row==1)designWidth*0.05f else 0f
                val weights=if(row==3)bottomWeights else keys.map{if(it=="shift"||it=="backspace")1.5f else 1f}
                val unit=(designWidth-2*indent)/weights.sum()
                var x=indent
                keys.forEachIndexed{i,key->draw(key,x,designHeight-footer-actionH+gap/2,
                    unit*weights[i],actionH);x+=unit*weights[i]}
            }
        }
        if(showBottomBar && footerScale > 0.02f){
        paint.alpha=(255 * footerScale).toInt().coerceIn(0,255)
        paint.color=ink;paint.style=Paint.Style.STROKE;paint.strokeWidth=dp(1.2f)
        val cy=designHeight-footer/2f
        val globe=dp(18f)
        canvas.drawCircle(globe,cy,dp(8f),paint)
        canvas.drawOval(RectF(globe-dp(3.5f),cy-dp(8f),globe+dp(3.5f),cy+dp(8f)),paint)
        canvas.drawLine(globe-dp(8f),cy,globe+dp(8f),cy,paint)
        val mic=designWidth-dp(20f)
        canvas.drawRoundRect(RectF(mic-dp(3f),cy-dp(8f),mic+dp(3f),cy+dp(3f)),dp(3f),dp(3f),paint)
        canvas.drawArc(RectF(mic-dp(6f),cy-dp(2f),mic+dp(6f),cy+dp(7f)),0f,180f,false,paint)
        canvas.drawLine(mic,cy+dp(7f),mic,cy+dp(10f),paint)
        paint.style=Paint.Style.FILL
        paint.alpha=255
        }
        if (underWheelPreview) {
            // Match the wheel's light/dark foreground, independent of the keyboard palette.
            // Leave the keyboard layout visible without competing with low-opacity wheel icons.
            paint.style = Paint.Style.FILL
            paint.color = if (dark) 0xef292929.toInt() else 0xeff7f7f9.toInt()
            canvas.drawRoundRect(RectF(0f, 0f, designWidth, designHeight), dp(18f), dp(18f), paint)
        }
        // 不透明度演示的整块键盘到此结束；演示覆盖层画在它上面，保持清晰。
        if (panelLayer >= 0) canvas.restoreToCount(panelLayer)
        if (demoKind != null) drawDemoOverlay(canvas, designWidth, top, designHeight - footer)
        if (motionDemo != null) drawMotionOverlay(canvas, designWidth, top, designHeight - footer)
        canvas.restoreToCount(checkpoint)
    }

    /** 候选条：普通预览用，循环演示时由 [drawMotionCandidateBand] 接管同一块区域。 */
    private fun drawCandidateStrip(canvas: Canvas, designWidth: Float, ink: Int) {
        paint.textAlign = Paint.Align.LEFT
        paint.color = runCatching { ColorManager.getColor("candidate_text_color") }.getOrDefault(ink)
        paint.typeface = Typeface.DEFAULT
        paint.textSize = dp(10f)
        canvas.drawText("ni'hao",dp(8f),dp(11f),paint)
        paint.textSize = dp(when(SmartInputPrefs.snapCandidateSize(prefs.candidateSize)) { 0 -> 17f; 16 -> 14f; 20 -> 17f; else -> 19f })
        paint.typeface = if (prefs.candidateBold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val candidates=if(prefs.candidateEmoji)listOf("你好","👋","你号","拟好","你","好","号") else listOf("你好","你号","拟好","你","好","号")
        val limit=designWidth-dp(30f)
        var candidateX=dp(8f)
        val spacing=dp(16f)
        for(candidate in candidates){
            val candidateWidth=paint.measureText(candidate)
            if(candidateX+candidateWidth>limit)break
            canvas.drawText(candidate,candidateX,dp(31f),paint)
            candidateX+=candidateWidth+spacing
        }
        paint.textAlign=Paint.Align.CENTER
        canvas.drawText("⌄",designWidth-dp(14f),dp(31f),paint)
        paint.textAlign=Paint.Align.LEFT
        paint.typeface = Typeface.DEFAULT
    }

    /**
     * 数字页预览。
     *
     * 九宫格样式（默认）**直接复用实机的绘制路径**：[NumberPadGeometry] + [NumberPadPainter]：
     * 左侧运算符竖列、四行数字格（末行 `. 0 ⌫`，0 在 8 正下方）、右侧功能列
     * ABC/#+=/空格/回车，键高、间距、圆角、字号与 [NumberPadView] 逐格一致。以前这里按
     * 「十列横排 + 两行符号」的旧版式另画一遍，设置里的图和真键盘是两套东西。
     *
     * 横排样式（`row`）仍是主题里那张十列页的示意图，不走面板。
     */
    private fun drawNumberPage(canvas: Canvas, top: Float, designWidth: Float, contentBottom: Float,
        gap: Float, keyColor: Int, control: Int, controlInk: Int, ink: Int) {
        if (numberPage != NumberPageLayout.STYLE_T9) {
            drawRowNumberPage(canvas, top, designWidth, contentBottom, gap, keyColor, control, ink)
            return
        }
        val panelHeight = contentBottom - top
        if (panelHeight <= 0f) return
        val geometry = NumberPadGeometry(designWidth, panelHeight, density)
        canvas.save()
        canvas.translate(0f, top)
        NumberPadPainter.draw(
            canvas = canvas,
            geometry = geometry,
            spec = NumberPadSpec.DEFAULT,
            rail = previewRail,
            pressed = null,
            keyColor = keyColor,
            controlColor = control,
            pressedColor = control,
            ink = ink,
            controlInk = controlInk,
            density = density,
            scaledDensity = resources.displayMetrics.scaledDensity,
            spaceLabel = "空格",
            enterLabel = "↵",
        )
        canvas.restore()
        // 命中区与键帽同格：预览的 keyBounds 与点按提示仍然可用。
        fun record(id: String, box: NumberPadBox) {
            boxes.add(id to RectF(box.left, box.top + top, box.right, box.bottom + top))
        }
        geometry.digits.forEachIndexed { index, box -> record("numpage:$index", box) }
        geometry.side.forEachIndexed { index, box -> record("numtail:$index", box) }
        geometry.functions.forEachIndexed { index, box -> record("numfunc:$index", box) }
    }

    /** 横排十列数字页的示意图：主题那张 `number` 页只按形态画出三行十列与动作行。 */
    private fun drawRowNumberPage(canvas: Canvas, top: Float, designWidth: Float, contentBottom: Float,
        gap: Float, keyColor: Int, control: Int, ink: Int) {
        val actionRow = dp(ReferenceQwertyGeometry.ACTION_HEIGHT)
        val gridBottom = contentBottom - actionRow
        fun cell(id: String, label: String, left: Float, y: Float, w: Float, h: Float, function: Boolean) {
            if (w <= gap || h <= gap) return
            drawKey(canvas, id, RectF(left + gap / 2, y + gap / 2, left + w - gap / 2, y + h - gap / 2),
                keyColor, control, ink, id, label, function)
        }
        val cellWidth = designWidth / 10f
        val rowHeight = (gridBottom - top) / 3f
        "1234567890".forEachIndexed { index, digit ->
            cell("numrow:$digit", digit.toString(), index * cellWidth, top, cellWidth, rowHeight, false)
        }
        listOf("-", "/", ":", "~", "(", ")", "…", "@", "\"", "'").forEachIndexed { index, mark ->
            cell("numsym:$index", mark, index * cellWidth, top + rowHeight, cellWidth, rowHeight, false)
        }
        listOf(",", ".", "\\", "?", "!", ";", "[", "]", "⌫").forEachIndexed { index, mark ->
            cell("numsym2:$index", mark, index * cellWidth, top + rowHeight * 2, cellWidth, rowHeight, false)
        }
        val weights = listOf(15f, 15f, 50f, 20f)
        val unit = designWidth / weights.sum()
        var x = 0f
        listOf(NumberPadSpec.LETTERS_LABEL, "#+=", "空格", "↵").forEachIndexed { index, label ->
            cell("numrowaction:$index", label, x, gridBottom, unit * weights[index], actionRow, true)
            x += unit * weights[index]
        }
    }

    /**
     * 一次性的轻量演示：候选区高亮、滑行轨迹或光标位置闪一下。
     * 全部画在设计坐标系里，跟随同一个 [drawingScale]。
     */
    private fun drawDemoOverlay(canvas: Canvas, designWidth: Float, top: Float, contentBottom: Float) {
        val kind = demoKind ?: return
        val fade = kotlin.math.sin(Math.PI.toFloat() * demoProgress.coerceIn(0f, 1f))
        val alpha = (fade * 255f).toInt().coerceIn(0, 255)
        if (alpha <= 0) return
        val accent = 0xFF178ED0.toInt()
        fun tint(scale: Float) = androidx.core.graphics.ColorUtils.setAlphaComponent(accent, (alpha * scale).toInt().coerceIn(0, 255))
        val candidateTop = if (showCandidates) top - dp(43f) else top
        paint.style = Paint.Style.FILL
        when (kind) {
            DemoKind.CORRECTION -> {
                val area = RectF(dp(4f), candidateTop + dp(12f), designWidth * .48f, candidateTop + dp(40f))
                paint.color = tint(.16f)
                canvas.drawRoundRect(area, dp(9f), dp(9f), paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.6f)
                paint.color = tint(1f)
                canvas.drawRoundRect(area, dp(9f), dp(9f), paint)
                // 与「原输入 · 下划线」一致的标记。
                canvas.drawLine(area.left + dp(7f), area.bottom - dp(7f), area.left + dp(38f), area.bottom - dp(7f), paint)
            }
            DemoKind.SENTENCE -> {
                val area = RectF(dp(4f), candidateTop + dp(8f), designWidth - dp(30f), candidateTop + dp(41f))
                paint.color = tint(.14f)
                canvas.drawRoundRect(area, dp(10f), dp(10f), paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.6f)
                paint.color = tint(1f)
                canvas.drawRoundRect(area, dp(10f), dp(10f), paint)
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.LEFT
                paint.typeface = Typeface.DEFAULT_BOLD
                paint.textSize = dp(10f)
                paint.color = tint(1f)
                canvas.drawText("整句", area.right - dp(30f), candidateTop + dp(28f), paint)
            }
            DemoKind.FUZZY -> {
                paint.typeface = Typeface.DEFAULT
                paint.textSize = dp(12f)
                paint.textAlign = Paint.Align.LEFT
                val labelWidth = paint.measureText("zh ↔ z")
                val area = RectF(dp(4f), candidateTop + dp(10f), dp(4f) + labelWidth + dp(18f), candidateTop + dp(34f))
                paint.color = tint(.18f)
                canvas.drawRoundRect(area, dp(12f), dp(12f), paint)
                paint.style = Paint.Style.FILL
                paint.color = tint(1f)
                canvas.drawText("zh ↔ z", area.left + dp(9f), candidateTop + dp(27f), paint)
            }
            DemoKind.GLIDE -> {
                val trail = listOf("q", "w", "e", "r", "t").mapNotNull { key ->
                    boxes.firstOrNull { it.first == key }?.second?.let { it.centerX() to it.centerY() }
                }
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeWidth = dp(3.5f)
                paint.color = tint(.85f)
                if (trail.size >= 2) {
                    val path = android.graphics.Path()
                    path.moveTo(trail.first().first, trail.first().second)
                    trail.drop(1).forEach { path.lineTo(it.first, it.second) }
                    canvas.drawPath(path, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = tint(1f)
                    trail.forEach { canvas.drawCircle(it.first, it.second, dp(3f), paint) }
                } else {
                    // 九宫格没有字母键命中，退化为候选行下方的一条横向轨迹。
                    val y = (top + contentBottom) / 2f
                    canvas.drawLine(dp(20f), y, designWidth - dp(20f), y, paint)
                }
                paint.strokeCap = Paint.Cap.BUTT
            }
            DemoKind.CURSOR -> {
                val y = candidateTop + dp(8f)
                paint.style = Paint.Style.FILL
                paint.color = tint(.9f)
                canvas.drawRoundRect(RectF(dp(6f), y, dp(8f), y + dp(26f)), dp(1f), dp(1f), paint)
                paint.color = tint(.22f)
                canvas.drawRoundRect(RectF(dp(6f) - dp(12f), y - dp(4f), dp(8f) + dp(12f), y + dp(30f)), dp(12f), dp(12f), paint)
            }
        }
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = Typeface.DEFAULT
    }

    // ------------------------------------------------------------------
    // 循环演示的绘制：候选条状态 + 键上的手势覆盖层
    // ------------------------------------------------------------------

    /** 循环演示占住候选条：写清这一项「打开 / 关闭」分别是什么效果。 */
    private fun drawMotionCandidateBand(canvas: Canvas, designWidth: Float) {
        val demo = motionDemo ?: return
        val fade = motionFade(motionProgress)
        val accent = if (motionEnabled) MOTION_ACCENT else MOTION_ACCENT_OFF
        val muted = if (dark) 0xFFB9B9BE.toInt() else 0xFF8A8A90.toInt()
        paint.style = Paint.Style.FILL
        paint.typeface = Typeface.DEFAULT
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = dp(10f)
        paint.color = muted
        val preedit =
            when (demo) {
                MotionDemo.SENTENCE -> "wo zhen de xu yao"
                MotionDemo.GLIDE -> if (motionEnabled) "nihao" else "n i h a o"
                MotionDemo.CLIPBOARD_HINT -> "clipboard"
                else -> ""
            }
        if (preedit.isNotEmpty()) canvas.drawText(preedit, dp(8f), dp(11f), paint)
        val baseline = dp(31f)
        when (demo) {
            MotionDemo.SENTENCE -> drawSentenceCandidates(canvas, designWidth, baseline, fade)
            MotionDemo.GLIDE -> drawGlideCandidates(canvas, designWidth, baseline, fade)
            MotionDemo.CLIPBOARD_HINT -> drawClipboardChip(canvas, baseline, fade)
            MotionDemo.ENTER_HOLD ->
                drawStateChip(canvas, if (motionEnabled) "长按回车 → 换行" else "长按回车 → 发送", baseline, fade, accent)
            MotionDemo.KEY_BADGE ->
                drawStateChip(canvas, if (motionEnabled) "角标：显示拨动符号" else "角标：只剩字母", baseline, fade, accent)
            MotionDemo.BACKSPACE_FLICK ->
                drawStateChip(canvas, if (motionEnabled) "拨动 ⌫：清空本次上屏" else "拨动 ⌫：不动作", baseline, fade, accent)
            MotionDemo.FOOTER_BAR ->
                drawStateChip(canvas, if (motionEnabled) "底部功能栏：显示" else "底部功能栏：隐藏", baseline, fade, accent)
        }
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = Typeface.DEFAULT
    }

    /** 整句候选：一句话从右边滑进来占住第一位，关闭时只剩逐词候选。 */
    private fun drawSentenceCandidates(canvas: Canvas, designWidth: Float, baseline: Float, fade: Float) {
        val ink = if (dark) Color.WHITE else 0xFF111111.toInt()
        paint.typeface = Typeface.DEFAULT
        paint.textSize = dp(17f)
        paint.textAlign = Paint.Align.LEFT
        var x = dp(8f)
        if (motionEnabled) {
            val sentence = "我真的需要高僧"
            val slide = smooth(phase(motionProgress, .12f, .44f)) * fade
            if (slide > .01f) {
                val textWidth = paint.measureText(sentence)
                val chip = RectF(x, baseline - dp(21f), x + textWidth + dp(20f), baseline + dp(8f))
                paint.style = Paint.Style.FILL
                paint.color = ColorUtils.setAlphaComponent(MOTION_ACCENT, (38 * slide).toInt())
                canvas.drawRoundRect(chip, dp(11f), dp(11f), paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.2f)
                paint.color = ColorUtils.setAlphaComponent(MOTION_ACCENT, (225 * slide).toInt())
                canvas.drawRoundRect(chip, dp(11f), dp(11f), paint)
                paint.style = Paint.Style.FILL
                paint.color = ColorUtils.setAlphaComponent(MOTION_ACCENT, (255 * slide).toInt())
                canvas.drawText(sentence, x + dp(10f), baseline, paint)
                x = chip.right + dp(14f) * slide
            }
        }
        paint.color = ColorUtils.setAlphaComponent(ink, (255 * fade).toInt())
        listOf("你好", "你号", "拟好").forEach { word ->
            val w = paint.measureText(word)
            if (x + w > designWidth - dp(26f)) return@forEach
            canvas.drawText(word, x, baseline, paint)
            x += w + dp(16f)
        }
        if (!motionEnabled && fade > .01f) drawRightTag(canvas, designWidth, "整句已关闭", baseline, fade)
    }

    /** 滑行输入：打开时出轨迹、抬手出词；关闭时只能一个个点。 */
    private fun drawGlideCandidates(canvas: Canvas, designWidth: Float, baseline: Float, fade: Float) {
        val ink = if (dark) Color.WHITE else 0xFF111111.toInt()
        paint.typeface = Typeface.DEFAULT
        paint.textSize = dp(17f)
        paint.textAlign = Paint.Align.LEFT
        val words = if (motionEnabled) listOf("你好", "你号", "拟好") else listOf("你", "好")
        val highlight = if (motionEnabled) smooth(phase(motionProgress, .55f, .82f)) * fade else 0f
        var x = dp(8f)
        words.forEachIndexed { index, word ->
            val w = paint.measureText(word)
            if (index == 0 && highlight > .01f) {
                paint.style = Paint.Style.FILL
                paint.color = ColorUtils.setAlphaComponent(MOTION_ACCENT, (42 * highlight).toInt())
                canvas.drawRoundRect(RectF(x - dp(7f), baseline - dp(21f), x + w + dp(7f), baseline + dp(8f)), dp(11f), dp(11f), paint)
            }
            paint.style = Paint.Style.FILL
            paint.color = ColorUtils.setAlphaComponent(ink, (255 * fade).toInt())
            canvas.drawText(word, x, baseline, paint)
            x += w + dp(16f)
        }
        if (!motionEnabled && fade > .01f) drawRightTag(canvas, designWidth, "逐键点按", baseline, fade)
    }

    /** 复制后的粘贴建议：候选条里滑进来一条「粘贴」。 */
    private fun drawClipboardChip(canvas: Canvas, baseline: Float, fade: Float) {
        if (fade <= .01f) return
        val text = if (motionEnabled) "▤ 粘贴：会议纪要" else "▤ 复制后不提示"
        val accent = if (motionEnabled) MOTION_ACCENT else MOTION_ACCENT_OFF
        paint.typeface = Typeface.DEFAULT
        paint.textSize = dp(13f)
        paint.textAlign = Paint.Align.LEFT
        val width = paint.measureText(text) + dp(18f)
        val slide = if (motionEnabled) smooth(phase(motionProgress, .15f, .48f)) else 1f
        val offset = (1f - slide) * dp(54f)
        val alpha = fade * (if (motionEnabled) 1f else 1f - smooth(phase(motionProgress, .5f, .8f)))
        val chip = RectF(dp(8f) + offset, baseline - dp(20f), dp(8f) + offset + width, baseline + dp(7f))
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(accent, (34 * alpha).toInt())
        canvas.drawRoundRect(chip, dp(12f), dp(12f), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.1f)
        paint.color = ColorUtils.setAlphaComponent(accent, (210 * alpha).toInt())
        canvas.drawRoundRect(chip, dp(12f), dp(12f), paint)
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(accent, (255 * alpha).toInt())
        canvas.drawText(text, chip.left + dp(9f), baseline - dp(2f), paint)
    }

    /** 一行状态药丸：候选条里说明当前状态的一句话。 */
    private fun drawStateChip(canvas: Canvas, text: String, baseline: Float, alpha: Float, accent: Int) {
        if (alpha <= .01f) return
        paint.typeface = Typeface.DEFAULT
        paint.textSize = dp(12f)
        paint.textAlign = Paint.Align.LEFT
        val width = paint.measureText(text) + dp(18f)
        val chip = RectF(dp(6f), baseline - dp(16f), dp(6f) + width, baseline + dp(7f))
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(accent, (34 * alpha).toInt())
        canvas.drawRoundRect(chip, dp(11f), dp(11f), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.1f)
        paint.color = ColorUtils.setAlphaComponent(accent, (210 * alpha).toInt())
        canvas.drawRoundRect(chip, dp(11f), dp(11f), paint)
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(accent, (255 * alpha).toInt())
        val textBaseline = chip.centerY() - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(text, chip.left + dp(9f), textBaseline, paint)
    }

    /** 右侧灰色小字，用来说明「关闭时没有这个效果」。 */
    private fun drawRightTag(canvas: Canvas, designWidth: Float, text: String, baseline: Float, alpha: Float) {
        paint.typeface = Typeface.DEFAULT
        paint.textSize = dp(11f)
        paint.textAlign = Paint.Align.RIGHT
        paint.color = ColorUtils.setAlphaComponent(if (dark) 0xFF9A9AA0.toInt() else 0xFF8A8A90.toInt(), (255 * alpha).toInt())
        canvas.drawText(text, designWidth - dp(8f), baseline, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    /** 键位上的手势覆盖层；`contentBottom` 是按键区底边（底部功能栏之上）。 */
    private fun drawMotionOverlay(canvas: Canvas, designWidth: Float, top: Float, contentBottom: Float) {
        val demo = motionDemo ?: return
        val fade = motionFade(motionProgress)
        if (fade <= .01f) return
        when (demo) {
            MotionDemo.SENTENCE -> Unit
            MotionDemo.GLIDE -> drawGlideTrail(canvas, fade)
            MotionDemo.ENTER_HOLD -> drawEnterDemo(canvas, fade)
            MotionDemo.KEY_BADGE -> drawBadgeDemo(canvas, fade)
            MotionDemo.BACKSPACE_FLICK -> drawBackspaceDemo(canvas, fade)
            MotionDemo.CLIPBOARD_HINT -> Unit
            MotionDemo.FOOTER_BAR -> drawFooterHint(canvas, designWidth, contentBottom, fade)
        }
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = Typeface.DEFAULT
        paint.alpha = 255
    }

    /** 滑行轨迹：手指沿 q→w→e→r→t 走一遍；关闭时改成逐键点亮。 */
    private fun drawGlideTrail(canvas: Canvas, fade: Float) {
        val points = listOf("q", "w", "e", "r", "t").mapNotNull { key -> keyRect(key)?.let { it.centerX() to it.centerY() } }
        if (points.isEmpty()) return
        if (motionEnabled) {
            val swept = smooth(phase(motionProgress, .12f, .62f)) * (points.size - 1)
            val path = android.graphics.Path()
            path.moveTo(points.first().first, points.first().second)
            val full = swept.toInt().coerceIn(0, points.size - 1)
            for (index in 0 until minOf(full, points.size - 1)) {
                path.lineTo(points[index + 1].first, points[index + 1].second)
            }
            val rest = swept - full
            if (full < points.size - 1 && rest > 0f) {
                val from = points[full]
                val to = points[full + 1]
                path.lineTo(from.first + (to.first - from.first) * rest, from.second + (to.second - from.second) * rest)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = dp(4f)
            paint.color = ColorUtils.setAlphaComponent(MOTION_ACCENT, (200 * fade).toInt())
            canvas.drawPath(path, paint)
            pointAt(points, swept)?.let { drawFinger(canvas, it.first, it.second, fade) }
            paint.strokeCap = Paint.Cap.BUTT
        } else {
            points.forEachIndexed { index, point ->
                val start = .12f + index * .1f
                val local = smooth(phase(motionProgress, start, start + .12f)) * (1f - smooth(phase(motionProgress, start + .2f, start + .34f)))
                if (local <= .01f) return@forEachIndexed
                paint.style = Paint.Style.FILL
                paint.color = ColorUtils.setAlphaComponent(MOTION_ACCENT_OFF, (210 * local).toInt())
                canvas.drawCircle(point.first, point.second, dp(7f), paint)
            }
        }
        paint.style = Paint.Style.FILL
    }

    /** 回车键：按住下沉，然后画出「换行」或「发送」的结果。 */
    private fun drawEnterDemo(canvas: Canvas, fade: Float) {
        val rect = keyRect("enter") ?: return
        val accent = if (motionEnabled) MOTION_ACCENT else MOTION_ACCENT_OFF
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(accent, (34 * fade).toInt())
        canvas.drawRoundRect(RectF(rect), dp(8.5f), dp(8.5f), paint)
        val sink = dp(3f) * smooth(phase(motionProgress, .2f, .5f))
        drawFinger(canvas, rect.centerX(), rect.centerY() + sink, fade * (1f - smooth(phase(motionProgress, .55f, .68f))))
        val mark = smooth(phase(motionProgress, .42f, .64f)) * fade
        if (mark > .01f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2.2f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = ColorUtils.setAlphaComponent(accent, (240 * mark).toInt())
            val cx = rect.centerX()
            val cy = rect.centerY()
            if (motionEnabled) {
                // 折返箭头 = 插入换行。
                canvas.drawLine(cx - dp(7f), cy - dp(6f), cx - dp(7f), cy + dp(6f), paint)
                canvas.drawLine(cx - dp(7f), cy + dp(6f), cx + dp(7f), cy + dp(6f), paint)
                canvas.drawLine(cx + dp(7f), cy + dp(6f), cx + dp(7f), cy, paint)
            } else {
                // 单向右箭头 = 发送 / 搜索。
                canvas.drawLine(cx - dp(9f), cy, cx + dp(9f), cy, paint)
                canvas.drawLine(cx + dp(4f), cy - dp(5f), cx + dp(9f), cy, paint)
                canvas.drawLine(cx + dp(4f), cy + dp(5f), cx + dp(9f), cy, paint)
            }
            paint.strokeCap = Paint.Cap.BUTT
            paint.strokeJoin = Paint.Join.MITER
        }
        paint.style = Paint.Style.FILL
    }

    /** 按键角标：键帽左上角的拨动符号逐个亮起。 */
    private fun drawBadgeDemo(canvas: Canvas, fade: Float) {
        if (!motionEnabled) return
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = Typeface.DEFAULT
        paint.textSize = dp(11f)
        listOf("q", "w", "e", "r", "a", "s", "d", "f").forEachIndexed { index, key ->
            val rect = keyRect(key) ?: return@forEachIndexed
            val mark = KeyBindingLabels.defaultHint(key)
            if (mark.isEmpty()) return@forEachIndexed
            val local = smooth(phase(motionProgress, .06f + index * .03f, .30f + index * .03f)) * fade
            if (local <= .01f) return@forEachIndexed
            paint.color = ColorUtils.setAlphaComponent(MOTION_ACCENT, (230 * local).toInt())
            canvas.drawText(mark, rect.left + dp(4f), rect.top + dp(13f), paint)
        }
        paint.textAlign = Paint.Align.LEFT
    }

    /** 退格拨动：手指从 ⌫ 往下拨出一条轨迹；状态说明放在候选条里。 */
    private fun drawBackspaceDemo(canvas: Canvas, fade: Float) {
        val rect = keyRect("backspace") ?: return
        val accent = if (motionEnabled) MOTION_ACCENT else MOTION_ACCENT_OFF
        val down = smooth(phase(motionProgress, .15f, .58f))
        val release = 1f - smooth(phase(motionProgress, .72f, .92f))
        val alpha = fade * release
        val x = rect.centerX()
        val y0 = rect.centerY() - dp(4f)
        val y1 = y0 + dp(30f) * down
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dp(3f)
        paint.color = ColorUtils.setAlphaComponent(accent, (200 * alpha * if (motionEnabled) 1f else .5f).toInt())
        canvas.drawLine(x, y0, x, y1, paint)
        if (down > .2f) {
            canvas.drawLine(x - dp(5f), y1 - dp(5f), x, y1, paint)
            canvas.drawLine(x + dp(5f), y1 - dp(5f), x, y1, paint)
        }
        paint.strokeCap = Paint.Cap.BUTT
        paint.style = Paint.Style.FILL
        drawFinger(canvas, x, y0, alpha)
    }

    /** 底部功能栏：栏本身由 footerScale 收放，这里补一条顶边高亮。 */
    private fun drawFooterHint(canvas: Canvas, designWidth: Float, contentBottom: Float, fade: Float) {
        if (footerScale <= .05f) return
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(MOTION_ACCENT, (34 * fade * footerScale).toInt())
        canvas.drawRect(0f, contentBottom + dp(2f), designWidth, contentBottom + dp(4f), paint)
    }

    /** 手指落点：半透明外圈 + 实心内点，与一次性演示的观感一致。 */
    private fun drawFinger(canvas: Canvas, x: Float, y: Float, alpha: Float) {
        if (alpha <= .01f) return
        paint.style = Paint.Style.FILL
        paint.color = ColorUtils.setAlphaComponent(if (dark) 0xFFFFFFFF.toInt() else 0xFF111111.toInt(), (46 * alpha).toInt())
        canvas.drawCircle(x, y, dp(12f), paint)
        paint.color = ColorUtils.setAlphaComponent(MOTION_ACCENT, (220 * alpha).toInt())
        canvas.drawCircle(x, y, dp(5f), paint)
    }

    /** 悬浮面板的「背后一页」：文档底色 + 几行假文本，透出的内容一眼能看懂。 */
    private fun drawPanelBackdrop(canvas: Canvas, designWidth: Float, designHeight: Float) {
        paint.style = Paint.Style.FILL
        paint.color = if (dark) 0xFF1B1B1D.toInt() else 0xFFF7F7FA.toInt()
        canvas.drawRect(0f, 0f, designWidth, designHeight, paint)
        paint.color = if (dark) 0x33FFFFFF else 0x24111111
        val widths = floatArrayOf(.62f, .88f, .74f, .92f, .48f)
        var y = designHeight * .13f
        widths.forEach { ratio ->
            canvas.drawRoundRect(
                RectF(designWidth * .06f, y, designWidth * (.06f + ratio * .84f), y + dp(3f)),
                dp(1.5f),
                dp(1.5f),
                paint,
            )
            y += dp(8.5f)
        }
    }

    private fun keyRect(id: String): RectF? =
        (boxes.firstOrNull { it.first == id } ?: boxes.firstOrNull { it.first == id.lowercase() })?.second

    private fun pointAt(points: List<Pair<Float, Float>>, swept: Float): Pair<Float, Float>? {
        if (points.isEmpty()) return null
        val index = swept.toInt().coerceIn(0, points.size - 1)
        if (index >= points.size - 1) return points.last()
        val t = swept - index
        val from = points[index]
        val to = points[index + 1]
        return (from.first + (to.first - from.first) * t) to (from.second + (to.second - from.second) * t)
    }

    /** 0..1 的平滑插值，避免匀速运动看起来机械。 */
    private fun smooth(value: Float): Float {
        val x = value.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun phase(p: Float, from: Float, to: Float): Float = ((p - from) / (to - from)).coerceIn(0f, 1f)

    /** 一圈里的可见度：进来 20%，保持，最后 15% 退出，静止期归零，重播时不会硬切。 */
    private fun motionFade(p: Float): Float =
        smooth(phase(p, .04f, .24f)) * (1f - smooth(phase(p, .84f, .99f)))

    private companion object {
        /** 参考设计宽度（dp）：内容一律按这个宽度画，再整体缩放。 */
        const val DESIGN_WIDTH_DP = 384f

        /** 候选条高度（dp）：与实机的候选区同一档。 */
        const val CANDIDATE_HEIGHT_DP = 43f

        const val MOTION_ACTIVE_MS = 2000L
        const val MOTION_REST_MS = 1000L
        const val MOTION_CYCLE_MS = MOTION_ACTIVE_MS + MOTION_REST_MS
        const val MOTION_ACCENT = 0xFF178ED0.toInt()
        const val MOTION_ACCENT_OFF = 0xFF9A9AA0.toInt()
    }

    private fun drawKey(canvas:Canvas,key:String,rect:RectF,keyColor:Int,control:Int,ink:Int,
        bindingKey:String=key.lowercase(), displayLabel:String?=null, function:Boolean?=null){
        boxes.add(bindingKey to rect)
        val faceColor = if(function ?: (key.length>1 && key.lowercase() !in listOf("abc","def","ghi","jkl","mno","pqrs","tuv","wxyz"))) control else keyColor
        paint.color = faceColor
        val letter = !t9 && key.length == 1 && key[0] in 'a'..'z'
        val radius = dp(if (letter) ReferenceQwertyGeometry.RADIUS else 6f)
        canvas.drawRoundRect(rect,radius,radius,paint)
        paint.color=ink
        paint.textAlign=Paint.Align.CENTER
        paint.typeface=if(displayPrefs.keyBold)Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.textSize=dp((if(letter)23f else if(key.length>1 && key !in listOf("shift","backspace","enter","emoji")) 15f else 21f)*displayPrefs.keyTextSize/24f)
        val label=displayLabel ?: when(key){ "shift"->"⇧";"backspace"->"⌫";"enter"->"↵";"emoji"->if(androidx.core.graphics.ColorUtils.calculateLuminance(ink)<.5)"☺" else "☻";"space"->"";"qwerty"->"ABC";"中"->"中";"发送"->"发送";"符"->"符";else->if(prefs.uppercaseLabels)key.uppercase() else key }
        val baseline = rect.centerY() - (paint.ascent()+paint.descent())/2
        paint.getTextBounds(label, 0, label.length, labelInk)
        val labelTop = if (label.isEmpty()) Float.POSITIVE_INFINITY else baseline + labelInk.top
        if (key == "enter") ReferenceReturnIcon.draw(canvas,rect.centerX(),rect.centerY(),minOf(dp(29f),rect.width()*.7f,rect.height()*.76f),ink)
        else if (key == "emoji")
            ReferenceEmojiIcon.draw(canvas, rect.centerX(), rect.centerY(),
                minOf(dp(21f)*displayPrefs.keyTextSize/24f, rect.width()*.6f, rect.height()*.66f), ink)
        else canvas.drawText(label,rect.centerX(),baseline,paint)
        if (key == "space") {
            paint.textSize=dp(13f);paint.textAlign=Paint.Align.RIGHT
            // Chinese shows the active script, English shows EN, as on the live keyboard.
            val badge = runCatching {
                com.liyu.ime.smart.SpaceKeyLabel.of(
                    com.liyu.daemon.RimeDaemon.getFirstSessionOrNull()?.run { statusCached.isAsciiMode } == true,
                )
            }.getOrDefault(com.liyu.ime.smart.SpaceKeyLabel.SIMPLIFIED)
            canvas.drawText(badge,rect.right-dp(12f),rect.bottom-dp(8f)-paint.descent(),paint)
        }
        // 角标与实机同一个判据（KeyBadgePolicy）：方向、⌫ 单拨、角标开关、有没有可画的内容
        // 都在那一处算，预览不再自己加「拨动方向」这类额外条件，关掉开关也会真的消失。
        val direction = prefs.flickDirection
        val binding = if (showGestureHints) {
            prefs.binding(bindingKey, gestureUp ?: (direction == FlickDirection.UP))
        } else null
        val corner = if (showGestureHints) KeyBindingLabels.defaultHint(bindingKey, t9) else ""
        if (showGestureHints && KeyBadgePolicy.showsCornerBadge(
                smartFeaturesEnabled = true,
                direction = direction,
                backspaceOnly = prefs.flickBackspaceOnly,
                backspaceKey = bindingKey == "backspace",
                hideKeySymbol = hideKeySymbol,
                hasBinding = binding != null,
                mark = corner,
            )
        ) {
            val area = RectF(rect.left + dp(3f), rect.top + dp(1.5f), rect.right - dp(3f),
                minOf(rect.top + rect.height() * .27f, labelTop - dp(2f)))
            // Same 55% blend as the live key corner: a light grey that follows the face.
            val hintColor = androidx.core.graphics.ColorUtils.blendARGB(ink, faceColor, .55f)
            // Same anchor as the live key: the theme's mark is centred over the letter,
            // while a user binding and Shift's language label keep the right corner.
            bindingHint.draw(canvas, binding, corner, area, dp(10f), hintColor,
                centered = binding == null && bindingKey != "shift")
        }
        // 「显示按键提示」：实机画的是主题给键帽配的小字（键帽底边居中），预览此前没有
        // 对应绘制，开关在预览里永远看不出差别。这里按同一个主题记号取提示、同一条开关判据。
        val hint = KeyBadgePolicy.themeHint(bindingKey, t9)
        if (KeyBadgePolicy.showsKeyHint(state.keyHint, hint) && label.isNotEmpty()) {
            paint.textSize = dp(10f)
            paint.textAlign = Paint.Align.CENTER
            paint.color = androidx.core.graphics.ColorUtils.blendARGB(ink, faceColor, .35f)
            canvas.drawText(hint, rect.centerX(), rect.bottom - dp(5f) - paint.descent(), paint)
        }
    }
    private var pressedKey: String? = null
    private var downX=0f
    private var downY=0f
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 只读预览（设置页里绝大多数）不消费触摸：它有整宽面积，若一律返回 true，手指落在
        // 预览上就无法滚动页面。只有真正绑定了按键回调的交互预览才接管手势。
        if(onKey==null && onKeyAnchor==null) return false
        if(drawingScale<=0f)return true
        val xInDesign=(event.x-drawingOffsetX)/drawingScale
        val yInDesign=(event.y-drawingOffsetY)/drawingScale
        if(event.actionMasked==MotionEvent.ACTION_DOWN){
            downX=event.x;downY=event.y
            selectedAnchor=boxes.firstOrNull{it.second.contains(xInDesign,yInDesign)}
                ?.let { it.first to RectF(it.second) }
            pressedKey=selectedAnchor?.first
        } else if(event.actionMasked==MotionEvent.ACTION_MOVE && kotlin.math.hypot(event.x-downX,event.y-downY)>android.view.ViewConfiguration.get(context).scaledTouchSlop){
            pressedKey=null
        } else if(event.actionMasked==MotionEvent.ACTION_CANCEL || event.actionMasked==MotionEvent.ACTION_POINTER_DOWN){
            pressedKey=null
        } else if(event.actionMasked==MotionEvent.ACTION_UP){
            performClick()
            val key=pressedKey;pressedKey=null
            if(key!=null && keyBounds(key)?.contains(event.x,event.y)==true){
                onKey?.invoke(key)
                keyBounds(key)?.let { onKeyAnchor?.invoke(key,it) }
            }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick();return true }
}

/**
 * 预览的自适应几何：内容按固定设计尺寸画好，再整体缩放并居中。
 *
 * 只有两件事要做——「能不能同时放下」和「父给 WRAP_CONTENT 时多高」——都不碰 Android，
 * 所以单测可以直接验算「父给很矮的高度时内容仍然完整落在视图里、居中、不重叠」。
 */
internal object PreviewFit {
    /** 内容在设计坐标系里的落位：等比缩放，以及居中后的左上角偏移（px）。 */
    data class Placement(val scale: Float, val offsetX: Float, val offsetY: Float)

    /**
     * 把 `designWidth x designHeight` 完整放进 `viewWidth x viewHeight`。
     *
     * 缩放取两边都能放下的比例（`min(viewW/designW, viewH/designH)`），因此内容永远不裁剪、
     * 不越界；剩下的空隙左右/上下均分，内容居中。
     */
    fun place(viewWidth: Float, viewHeight: Float, designWidth: Float, designHeight: Float): Placement {
        if (viewWidth <= 0f || viewHeight <= 0f || designWidth <= 0f || designHeight <= 0f) {
            return Placement(0f, 0f, 0f)
        }
        val scale = minOf(viewWidth / designWidth, viewHeight / designHeight)
        return Placement(
            scale = scale,
            offsetX = (viewWidth - designWidth * scale) / 2f,
            offsetY = (viewHeight - designHeight * scale) / 2f,
        )
    }

    /** 字母页的内容设计高度（dp）：正文 + 候选条 + 底栏，与实机同一份高度口径。 */
    fun qwertyDesignHeightDp(bodyDp: Float, candidateDp: Float, footerDp: Float): Float =
        bodyDp + candidateDp + footerDp

    /** 父给 WRAP_CONTENT 时的自然高度（px）：按宽度等比。 */
    fun naturalHeight(designWidthPx: Float, designHeightPx: Float, widthPx: Int): Int {
        if (designWidthPx <= 0f || widthPx <= 0) return 0
        return (designHeightPx * widthPx / designWidthPx).roundToInt()
    }
}
