// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.util.Log
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fast-typing instrumentation. Every touch decision from DOWN to commit can be
 * logged under one tag so an on-device timeline is reconstructed with:
 *
 *   adb logcat -s FASTTYPE
 *
 * Toggled at runtime from 设置 → 开发者 → 快速打字追踪. It used to be a compile-time
 * constant, which meant a device session could not be observed without rebuilding
 * and reinstalling, so past fast-typing reports had no timeline behind them.
 *
 * [pressSeq] is allocated whether or not logging is on: the ordering metric in
 * [FluencyMetrics] needs the DOWN clock even when the log is silent.
 */
object FastTypeTrace {
    const val TAG = "FASTTYPE"

    // @PublishedApi because the lambda-taking log() is inline: a per-call lambda allocation
    // on every touch event would be paid even while the trace is off.
    // Debug 构建默认开启，运行期可由开发者选项实时开关。
    @PublishedApi
    @Volatile
    internal var logging = com.liyu.ime.BuildConfig.DEBUG

    /** Logger state, readable from the settings page without touching a log line. */
    val isEnabled: Boolean get() = logging

    fun setEnabled(value: Boolean) {
        logging = value
    }

    private val pressCounter = AtomicInteger()

    /** Monotonic press order. A DOWN and its UP share one number. */
    fun nextPressSeq(): Int = pressCounter.incrementAndGet()

    inline fun log(message: () -> String) {
        if (logging) Log.d(TAG, message())
    }

    fun log(message: String) {
        if (logging) Log.d(TAG, message)
    }
}
