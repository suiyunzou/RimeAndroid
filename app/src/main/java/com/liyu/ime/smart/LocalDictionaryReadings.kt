// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.content.res.AssetManager

/**
 * 读音表的进程内入口。
 *
 * 数据文件 `assets/candidate-policy/pinyin-readings.txt` 由
 * `scripts/gen-pinyin-readings.py` 从 `dicts/zi.dict.yaml` 生成。文件缺失或损坏时退化为
 * [PinyinReadings.EMPTY]（只做「音节数 = 读音单元数」的结构校验），导入流程不会因此失败。
 */
object LocalDictionaryReadings {
    const val ASSET = "candidate-policy/pinyin-readings.txt"

    @Volatile
    private var cached: PinyinReadings? = null

    fun load(assets: AssetManager): PinyinReadings = cached ?: synchronized(this) {
        cached ?: runCatching {
            assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { reader ->
                PinyinReadings.parse(reader.readLines().asSequence())
            }
        }.getOrDefault(PinyinReadings.EMPTY).also { cached = it }
    }
}
