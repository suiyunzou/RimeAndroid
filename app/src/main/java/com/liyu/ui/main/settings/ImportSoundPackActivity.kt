// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ui.main.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.liyu.data.soundeffect.SoundEffectManager
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 导入音效包：半透明过渡页，负责一次「选文件 → 校验 → 安装」的流程。
 *
 * * 用 SAF（ACTION_OPEN_DOCUMENT）选 zip，不需要存储权限；
 * * 先解压到 cacheDir 的临时目录，zip 条目拒绝越界路径（zip-slip）；
 * * 校验交给 [SoundEffectManager.importPack]，失败整包拒绝并弹原因；
 * * 无论成败都 [finish]，本页不留痕迹，也不改动输入法当前音效选择。
 */
class ImportSoundPackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 转屏等重建场景不再重新弹文件选择器，避免死循环。
        if (savedInstanceState != null) {
            finish()
            return
        }
        val chooser =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed", "application/x-zip"),
                )
            }
        startActivityForResult(chooser, REQUEST_PICK)
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != REQUEST_PICK || uri == null) {
            finish()
            return
        }
        import(uri)
    }

    private fun import(uri: Uri) {
        MainScope().launch(Dispatchers.IO) {
            val message =
                runCatching {
                    val work = File(cacheDir, "soundpack-import-${System.currentTimeMillis()}").apply { mkdirs() }
                    try {
                        val zip = File(work, "pack.zip")
                        contentResolver.openInputStream(uri)!!.use { input ->
                            zip.outputStream().use(input::copyTo)
                        }
                        val extracted = File(work, "extracted").apply { mkdirs() }
                        unzip(zip, extracted)
                        SoundEffectManager.importPack(extracted).getOrElse { throw it }
                    } finally {
                        work.deleteRecursively()
                    }
                }.getOrElse { it.message ?: "导入失败" }
            android.util.Log.d("SoundPackImport", "result=$message")
            withContext(Dispatchers.Main) {
                Toast.makeText(this@ImportSoundPackActivity, message, Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    /** 解压 zip；任何条目的绝对路径离开 target 即拒绝。 */
    private fun unzip(
        zip: File,
        target: File,
    ) {
        val canonicalTarget = target.canonicalPath + File.separator
        java.util.zip.ZipInputStream(zip.inputStream().buffered()).use { zin ->
            var entry = zin.nextEntry
            while (entry != null) {
                val out = File(target, entry.name)
                if (!out.canonicalPath.startsWith(canonicalTarget)) {
                    error("压缩包含不安全路径 ${entry.name}")
                }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    zin.copyTo(out.outputStream())
                }
                entry = zin.nextEntry
            }
        }
    }

    private companion object {
        const val REQUEST_PICK = 4021
    }
}
