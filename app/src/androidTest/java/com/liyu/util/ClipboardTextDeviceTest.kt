/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.util

import android.content.ClipData
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipboardTextDeviceTest {
    @Test
    fun imageMimeWinsOverTextFallbackAndOrdinaryTextRemainsExact() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val imageUri = Uri.parse("content://clipboard-test.invalid/image.png")
        val image = ClipData("image", arrayOf("image/png", "text/plain"), ClipData.Item(imageUri.toString(), null, imageUri))
        assertNull("an image's URI fallback must never become keyboard text", ClipboardText.firstOrNull(context, image))
        val unreadable = ClipData("unreadable", arrayOf("text/plain"), ClipData.Item(imageUri))
        assertNull("unknown URI content must not be coerced to its address", ClipboardText.firstOrNull(context, unreadable))
        val text = "  真正的文字 🙋‍♀️\ncontent://a/literal-address  "
        assertEquals(text, ClipboardText.firstOrNull(context, ClipData.newPlainText("text", text)).toString())
        assertEquals(text, ClipboardText.firstOrNull(context, ClipData.newHtmlText("html", text, "<p>test</p>")).toString())
    }
}
