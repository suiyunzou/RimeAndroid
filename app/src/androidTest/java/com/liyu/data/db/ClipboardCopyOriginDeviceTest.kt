/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.data.db

import android.content.ClipData
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipboardCopyOriginDeviceTest {
    @Test
    fun legacyMetadataPreservesPayloadAndDetectsTheCopyWithoutApi24Extras() {
        val original = ClipData.newPlainText("验收", "原文 🙂🙋‍♂️")
        original.addItem(ClipData.Item("第二条"))
        val marked = ClipboardCopyOrigin.markLegacy(original)
        assertFalse(ClipboardCopyOrigin.isMarked(original))
        assertTrue(ClipboardCopyOrigin.isMarked(marked))
        assertEquals("text/plain", marked.description.getMimeType(0))
        assertEquals(2, marked.itemCount)
        assertEquals(original.getItemAt(0).text, marked.getItemAt(0).text)
        assertEquals(original.getItemAt(1).text, marked.getItemAt(1).text)
        assertFalse(ClipboardCopyOrigin.isMarked(ClipData.newPlainText("外部复制", original.getItemAt(0).text)))

        val uri = Uri.parse("content://local.synthetic.fixture/image.png")
        val image = ClipData("验收图片", arrayOf("image/png", "text/uri-list"), ClipData.Item(uri))
        val markedImage = ClipboardCopyOrigin.markLegacy(image)
        assertTrue(ClipboardCopyOrigin.isMarked(markedImage))
        assertEquals("image/png", markedImage.description.getMimeType(0))
        assertEquals(uri, markedImage.getItemAt(0).uri)
        assertEquals(null, markedImage.getItemAt(0).text)

        val currentPlatformCopy = ClipboardCopyOrigin.mark(ClipData.newPlainText("验收", "原文 🙂🙋‍♂️"))
        assertTrue(ClipboardCopyOrigin.isMarked(currentPlatformCopy))
        assertEquals("原文 🙂🙋‍♂️", currentPlatformCopy.getItemAt(0).text.toString())
    }
}
