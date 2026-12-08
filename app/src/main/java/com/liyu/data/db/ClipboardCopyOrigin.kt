/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.data.db

import android.content.ClipData
import android.os.Build
import android.os.PersistableBundle
import com.liyu.ime.BuildConfig
import java.util.UUID

/** Prevents a history copy from being captured as a new record, including on Android 5/6. */
internal object ClipboardCopyOrigin {
    private const val EXTRA = "com.liyu.clipboard.HISTORY_COPY"
    private val origin = UUID.randomUUID().toString()
    private val legacyMime = "application/vnd.${BuildConfig.APPLICATION_ID}.clipboard-history"

    fun mark(clip: ClipData): ClipData {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return markLegacy(clip)
        clip.description.extras = PersistableBundle().apply { putString(EXTRA, origin) }
        return clip
    }

    /** The original text/image MIME stays first; the extra type is metadata, never visible text. */
    internal fun markLegacy(clip: ClipData): ClipData {
        val types = (0 until clip.description.mimeTypeCount).map(clip.description::getMimeType) + legacyMime
        return ClipData(clip.description.label, types.toTypedArray(), clip.getItemAt(0)).apply {
            for (index in 1 until clip.itemCount) addItem(clip.getItemAt(index))
        }
    }

    fun isMarked(clip: ClipData): Boolean {
        if (clip.description.hasMimeType(legacyMime)) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            !clip.description.extras?.getString(EXTRA).isNullOrBlank()
    }
}
