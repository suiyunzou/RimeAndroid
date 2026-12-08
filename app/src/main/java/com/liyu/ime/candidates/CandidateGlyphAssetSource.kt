// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import android.content.res.AssetManager
import timber.log.Timber
import java.io.IOException

/**
 * 从 APK assets 读候选策略的三个资产（当前是两个纯文本表）。
 *
 * 读取失败（资产缺失、打开异常、编码损坏）返回 `null`，由
 * [CandidateGlyphLoader][com.liyu.ime.candidates.CandidateGlyphLoader] 退化成
 * [CandidateGlyphs.EMPTY]：策略静默失效，输入法照常工作。
 */
class CandidateGlyphAssetSource(private val assets: AssetManager) : CandidateGlyphSource {
    override fun readTraditionalToSimplified(): String? = read(TRADITIONAL_ASSET)

    override fun readCommon(): String? = read(COMMON_ASSET)

    private fun read(name: String): String? = try {
        assets.open(name).use { stream ->
            stream.bufferedReader(Charsets.UTF_8).use { reader -> reader.readText() }
        }
    } catch (error: IOException) {
        Timber.w(error, "候选策略资产缺失：%s", name)
        null
    } catch (error: IllegalArgumentException) {
        // 路径非法时系统抛这个；同样按缺失处理。
        Timber.w(error, "候选策略资产路径非法：%s", name)
        null
    }

    private companion object {
        const val DIRECTORY = "candidate-policy"
        const val TRADITIONAL_ASSET = "$DIRECTORY/t2s.txt"
        const val COMMON_ASSET = "$DIRECTORY/common-chars.txt"
    }
}
