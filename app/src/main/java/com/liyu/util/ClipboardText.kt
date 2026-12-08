/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.util

import android.content.ClipData
import android.content.Context

/** Text-only keyboard actions must never turn an image or an unreadable URI into pasted text. */
object ClipboardText {
    fun firstOrNull(context: Context, clip: ClipData?): CharSequence? {
        if (clip == null || clip.itemCount == 0 || clip.description.hasMimeType("image/*")) return null
        val item = clip.getItemAt(0)
        val uri = item.uri ?: return item.text
        val resolver = context.contentResolver
        val mime = try { resolver.getType(uri) } catch (_: Exception) { null }
        // MIME is checked before the optional text fallback: some image clips carry both.
        if (mime?.startsWith("text/", ignoreCase = true) != true) return null
        item.text?.let { return it }
        return try {
            resolver.openTypedAssetFileDescriptor(uri, "text/*", null)?.use { descriptor ->
                descriptor.createInputStream().bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
        } catch (_: Exception) {
            null
        }
    }
}
