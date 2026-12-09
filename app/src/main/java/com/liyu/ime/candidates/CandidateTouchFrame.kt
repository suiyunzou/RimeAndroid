// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.liyu.core.CandidateSelection
import com.liyu.ime.keyboard.GestureFrame
import com.liyu.ime.smart.PointerEventPolicy

/** Keep a candidate gesture bound across list diffs without changing keyboard gestures. */
class CandidateTouchFrame(context: Context) : GestureFrame(context) {
    private val press = CandidatePressGuard<CandidateSelection>()
    private val commitPress = CandidatePressGuard<LocalCommit>()
    private val path = CandidateTouchPath(ViewConfiguration.get(context).scaledTouchSlop.toFloat())
    private var binding: CandidateSelection? = null
    private var commitBinding: LocalCommit? = null

    fun bindSelection(value: CandidateSelection?) {
        press.rebind(value)
        binding = value
    }

    /** Local symbol/time candidate: bound text instead of an engine selection. */
    fun bindDirectCommit(value: LocalCommit?) {
        commitPress.rebind(value)
        commitBinding = value
    }

    fun selectionForAction(): CandidateSelection? = if (isEnabled) press.resolve(binding) else null

    /** Guarded read for the tap handler, symmetric to [selectionForAction]. */
    fun directCommitForAction(): LocalCommit? = if (isEnabled) commitPress.resolve(commitBinding) else null

    fun cancelSelection() {
        press.cancel()
        commitPress.cancel()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            if (!isEnabled || event.pointerCount != 1 ||
                !path.begin(event.getPointerId(0), event.downTime, event.eventTime, event.x, event.y)) {
                return cancelTouch(event)
            }
            press.begin(binding)
            commitPress.begin(commitBinding)
        } else {
            // Ignore orphan/old events. In particular, never forward an orphan UP
            // to GestureFrame, whose click callback also serves accessibility.
            if (!path.owns(event.downTime, event.eventTime)) return true
            if (!isEnabled || action == MotionEvent.ACTION_CANCEL ||
                action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP ||
                PointerEventPolicy.releaseAction(event.flags) == MotionEvent.ACTION_CANCEL) return cancelTouch(event)
            val index = event.findPointerIndex(path.pointerId)
            if (index < 0 || event.pointerCount != 1) return cancelTouch(event)
            for (sample in 0 until event.historySize) {
                if (!path.sample(event.getHistoricalEventTime(sample), event.getHistoricalX(index, sample),
                        event.getHistoricalY(index, sample))) return cancelTouch(event)
            }
            if (!path.sample(event.eventTime, event.getX(index), event.getY(index))) return cancelTouch(event)
        }
        try {
            // Click and long-click callbacks read the original binding synchronously.
            return super.onTouchEvent(event)
        } finally {
            if (action == MotionEvent.ACTION_UP) finishTouch()
        }
    }

    private fun cancelTouch(event: MotionEvent): Boolean {
        press.cancel()
        commitPress.cancel()
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        try {
            return super.onTouchEvent(cancel)
        } finally {
            cancel.recycle()
            finishTouch()
        }
    }

    private fun finishTouch() {
        path.finish()
        press.finish()
        commitPress.finish()
    }

    override fun onDetachedFromWindow() {
        finishTouch()
        super.onDetachedFromWindow()
    }
}
