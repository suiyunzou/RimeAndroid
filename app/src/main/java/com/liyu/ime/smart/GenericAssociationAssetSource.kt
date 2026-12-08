// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.res.AssetManager
import timber.log.Timber
import java.io.FileNotFoundException
import java.io.IOException

/**
 * 从 APK assets 读通用后续词的两张表。
 *
 * * `association/gram-pairs.bin` —— `gram-pairs.tsv` 的预编译索引（由
 *   `scripts/association/build-association-index.py` 生成）。设备端只读文件 + 校验头部，
 *   不再扫 300 万字节、切 19 万行，冷启动装载从 4.7 s 压到几十毫秒；
 * * `association/gram-pairs.tsv` —— 索引缺失或版本不符时的回退路径（旧包、手改过的表）；
 * * `association/curated-pairs.tsv` —— 人工精选表，**可以不存在**（另一条支线在补），
 *   缺失时只按挖掘表联想。
 *
 * 缺失与读失败都返回 `null`，由 [GenericAssociationLoader] 退化为
 * [GenericAssociationTable.EMPTY]：通用联想静默关闭，词联想退回纯用户历史。
 * 精选表缺失是预期状态，只记 info 级日志，不当异常刷屏。
 */
class GenericAssociationAssetSource(private val assets: AssetManager) : GenericAssociationSource {
    override fun readGramPairs(): ByteArray? =
        // 索引优先；它不存在（老资产、裁剪过的包）时回退到 TSV，行为与改造前一致。
        read(GRAM_INDEX, optional = true) ?: read(GRAM_ASSET, optional = false)

    override fun readCuratedPairs(): ByteArray? = read(CURATED_ASSET, optional = true)

    private fun read(name: String, optional: Boolean): ByteArray? = try {
        assets.open(name).use { stream -> stream.readBytes() }
    } catch (error: FileNotFoundException) {
        if (!optional) Timber.w("通用联想表缺失：%s", name)
        null
    } catch (error: IOException) {
        Timber.w(error, "通用联想表读取失败：%s", name)
        null
    } catch (error: IllegalArgumentException) {
        // 路径非法时系统抛这个；同样按缺失处理。
        Timber.w(error, "通用联想表路径非法：%s", name)
        null
    }

    private companion object {
        const val DIRECTORY = "association"
        const val GRAM_INDEX = "$DIRECTORY/gram-pairs.bin"
        const val GRAM_ASSET = "$DIRECTORY/gram-pairs.tsv"
        const val CURATED_ASSET = "$DIRECTORY/curated-pairs.tsv"
    }
}
