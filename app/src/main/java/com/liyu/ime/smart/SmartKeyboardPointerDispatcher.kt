package com.liyu.ime.smart

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.FrameLayout
import com.liyu.ime.core.TrimeInputMethodService
import com.liyu.ime.keyboard.Key
import com.liyu.ime.keyboard.KeyView
import com.liyu.ime.keyboard.KeyboardActionListener

/** Each finger owns a complete key stream; overlapping thumb taps must not cancel one another. */
class SmartKeyboardPointerDispatcher(
    private val host: FrameLayout,
    private val service: TrimeInputMethodService,
    private val keys: List<Key>,
    private val listener: KeyboardActionListener,
) {
    private class Stream(val controller: SmartKeyboardTouchController) {
        var pointerId = -1
        var downTime = 0L
        var key: KeyView? = null
        var keyIndex = -1
        var smart = false
        var x = 0f
        var y = 0f
        var seq = 0
        var downX = 0f
        var downY = 0f
    }
    private val streams = ArrayList<Stream>(2)
    internal val pinyinTouchLayout by lazy(LazyThreadSafetyMode.NONE) {
        val letters = keys.mapIndexedNotNull { index, key ->
            val action = key.click ?: return@mapIndexedNotNull null
            if (action.code !in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z || action.modifier != 0 ||
                action.text.isNotEmpty() || action.commit.isNotEmpty()
            ) return@mapIndexedNotNull null
            val view = host.getChildAt(index) as? KeyView ?: return@mapIndexedNotNull null
            val width = key.width + key.extraWidthLeft + key.extraWidthRight - view.paddingLeft - view.paddingRight
            val height = key.height - view.paddingTop - view.paddingBottom
            if (width <= 0 || height <= 0) return@mapIndexedNotNull null
            PinyinTouchKey(
                action.code, (key.x - key.extraWidthLeft + view.paddingLeft).toFloat(),
                (key.y + view.paddingTop).toFloat(), width.toFloat(), height.toFloat(),
            )
        }
        if (letters.size == 26 && letters.distinctBy { it.code }.size == 26) {
            PinyinTouchLayout(letters, host.resources.configuration.orientation, "qwerty")
        } else null
    }
    private var gestureDownTime = -1L
    private var latestGestureStart = -1L

    fun dispatch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (event.downTime < 0 || event.eventTime < event.downTime || event.downTime < latestGestureStart) {
                FluencyMetrics.noteStaleEvent()
                return true
            }
        } else if (!PointerEventPolicy.belongsToGesture(gestureDownTime, gestureDownTime, event.downTime, event.eventTime)) {
            // A delayed event from an old gesture must not recycle a reused pointer ID.
            // Counted because a burst of these is the signature of a blocked UI thread.
            FluencyMetrics.noteStaleEvent()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancel()
                gestureDownTime = event.downTime
                latestGestureStart = event.downTime
                begin(event, event.actionIndex, PinyinTouchCalibration.displayedPrompt)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // This finger went down before the older one can advance the prompt.
                val prompt = PinyinTouchCalibration.displayedPrompt
                for (slot in streams.indices) {
                    val stream = streams[slot]
                    if (stream.pointerId < 0 || !stream.smart) continue
                    val index = event.findPointerIndex(stream.pointerId)
                    if (index >= 0 && event.eventTime >= stream.downTime) {
                        // POINTER_DOWN can carry movement since the last MOVE.
                        // Replay it before deciding whether the older finger is
                        // a stationary tap, flick, cursor gesture, or glide.
                        deliver(stream, event, index, MotionEvent.ACTION_MOVE, settlingOverlap = true)
                        val settled = stream.controller.settleOverlappingTap(event.getX(index), event.getY(index), event.eventTime)
                        FastTypeTrace.log { "settle seq=${stream.seq} committed=$settled" }
                    }
                }
                begin(event, event.actionIndex, prompt)
            }
            MotionEvent.ACTION_MOVE -> for (slot in streams.indices) {
                val stream = streams[slot]
                if (stream.pointerId < 0) continue
                val index = event.findPointerIndex(stream.pointerId)
                if (index >= 0 && event.eventTime >= stream.downTime) deliver(stream, event, index, MotionEvent.ACTION_MOVE)
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val index = event.actionIndex
                streams.firstOrNull { it.pointerId == event.getPointerId(index) }?.let { stream ->
                    if (event.eventTime < stream.downTime) return@let
                    deliver(stream, event, index, PointerEventPolicy.releaseAction(event.flags))
                    stream.pointerId = -1
                    stream.key = null
                }
            }
            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return true
    }

    private fun begin(event: MotionEvent, pointerIndex: Int, prompt: PinyinTouchCalibration.Prompt?) {
        val stream = streams.firstOrNull { it.pointerId < 0 }
            ?: Stream(SmartKeyboardTouchController(host, service, keys, listener) { pinyinTouchLayout })
                .also { streams.add(it) }
        stream.pointerId = event.getPointerId(pointerIndex)
        stream.downTime = event.eventTime
        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)
        val keyIndex = keys.indexOfFirst { x >= it.x - it.extraWidthLeft && x < it.x + it.width + it.extraWidthRight && y >= it.y && y < it.y + it.height }
        stream.keyIndex = keyIndex
        stream.key = host.getChildAt(keyIndex) as? KeyView
        stream.seq = FastTypeTrace.nextPressSeq()
        stream.downX = x
        stream.downY = y
        stream.controller.traceSeq = stream.seq
        if (FastTypeTrace.isEnabled) {
            val modelKey = keys.getOrNull(keyIndex)
            val loc = IntArray(2)
            host.getLocationOnScreen(loc)
            FastTypeTrace.log { "down seq=${stream.seq} pid=${stream.pointerId} idx=$keyIndex " +
                    "label=${modelKey?.getLabel()} lag=${SystemClock.uptimeMillis() - event.eventTime}ms" }
            FastTypeTrace.log { "geo seq=${stream.seq} key.y=${modelKey?.y} key.h=${modelKey?.height} " +
                    "key.x=${modelKey?.x} key.w=${modelKey?.width} exL=${modelKey?.extraWidthLeft} exR=${modelKey?.extraWidthRight} " +
                    "ev.x=${event.x.toInt()} ev.y=${event.y.toInt()} rawY=${event.rawY.toInt()} " +
                    "host.screenTop=${loc[1]} host.h=${host.height} " +
                    "view.top=${stream.key?.top} view.h=${stream.key?.height} view.transY=${stream.key?.translationY?.toInt()}" }
        }
        deliver(stream, event, pointerIndex, MotionEvent.ACTION_DOWN, prompt = prompt)
    }

    private fun deliver(
        stream: Stream,
        event: MotionEvent,
        index: Int,
        action: Int,
        settlingOverlap: Boolean = false,
        prompt: PinyinTouchCalibration.Prompt? = null,
    ) {
        stream.x = event.getX(index)
        stream.y = event.getY(index)
        if (action == MotionEvent.ACTION_UP) {
            FastTypeTrace.log { "up seq=${stream.seq} pid=${stream.pointerId} smart=${stream.smart} " +
                    "dx=${stream.x - stream.downX} dy=${stream.y - stream.downY} " +
                    "hold=${event.eventTime - stream.downTime}ms lag=${SystemClock.uptimeMillis() - event.eventTime}ms" }
        }
        val single = if (action == MotionEvent.ACTION_MOVE && event.historySize > 0) {
            MotionEvent.obtain(stream.downTime, event.getHistoricalEventTime(0), action,
                event.getHistoricalX(index, 0), event.getHistoricalY(index, 0), event.metaState).apply {
                for (h in 1 until event.historySize) {
                    addBatch(event.getHistoricalEventTime(h), event.getHistoricalX(index, h),
                        event.getHistoricalY(index, h), 1f, 1f, event.metaState)
                }
                addBatch(event.eventTime, stream.x, stream.y, 1f, 1f, event.metaState)
            }
        } else MotionEvent.obtain(stream.downTime, event.eventTime, action, stream.x, stream.y, event.metaState)
        try {
            val isUnmodifiedFinger = event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) &&
                event.getToolType(index) == MotionEvent.TOOL_TYPE_FINGER && event.metaState == 0
            if (action == MotionEvent.ACTION_DOWN) {
                stream.smart = stream.controller.dispatch(single, stream.keyIndex, edgeEvidence = isUnmodifiedFinger, prompt = prompt)
                FastTypeTrace.log { "route seq=${stream.seq} smart=${stream.smart}" }
            } else if (stream.smart) {
                stream.controller.dispatch(single, settlingOverlap = settlingOverlap, edgeEvidence = isUnmodifiedFinger)
            }
            if (!stream.smart) stream.key?.let { key ->
                single.offsetLocation(-key.x, -key.y)
                key.dispatchTouchEvent(single)
            }
        } finally {
            single.recycle()
        }
    }

    fun cancel() {
        gestureDownTime = -1L
        val now = SystemClock.uptimeMillis()
        streams.forEach { stream ->
            if (stream.pointerId >= 0 && !stream.smart) stream.key?.let { key ->
                val event = MotionEvent.obtain(stream.downTime, now, MotionEvent.ACTION_CANCEL, stream.x - key.x, stream.y - key.y, 0)
                try { key.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            stream.controller.cancel()
            stream.pointerId = -1
            stream.key = null
        }
    }
}
