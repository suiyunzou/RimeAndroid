// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.keyboard

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.View
import androidx.annotation.RequiresApi

/** Mark custom keyboard pulses as touch feedback so Android applies the touch intensity. */
internal object KeyboardHaptics {
    private val legacyAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    @RequiresApi(33)
    private object TouchAttributes {
        val value = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
    }

    fun touchEnabled(context: Context): Boolean =
        Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0

    fun silent(context: Context): Boolean =
        (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.ringerMode == AudioManager.RINGER_MODE_SILENT

    fun allows(view: View): Boolean = view.isHapticFeedbackEnabled && touchEnabled(view.context) && !silent(view.context)

    @Suppress("DEPRECATION")
    fun vibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    @RequiresApi(26)
    @Suppress("DEPRECATION")
    fun vibrate(vibrator: Vibrator, effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= 33) vibrator.vibrate(effect, TouchAttributes.value)
        else vibrator.vibrate(effect, legacyAttributes)
    }

    @Suppress("DEPRECATION")
    fun vibrate(vibrator: Vibrator, duration: Long) {
        vibrator.vibrate(duration, legacyAttributes)
    }

    @Suppress("DEPRECATION")
    fun vibrate(vibrator: Vibrator, timings: LongArray) {
        vibrator.vibrate(timings, -1, legacyAttributes)
    }
}
