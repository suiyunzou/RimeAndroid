// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.liyu.ime.R

/**
 * 词联想（本地自学习二元联想）的设置项。
 *
 * 单独一个文件而不是塞进 [AppPrefs]：词联想是一份独立的数据集，键名、默认值与
 * 门控只有它自己用得上；[AppPrefs] 仍保存键盘、候选、数字记忆这些共用配置。
 * 两者用的是同一个 `SharedPreferences`（`PreferenceManager.getDefaultSharedPreferences`），
 * 所以设置页改动后输入法下一次读取就能看到，不需要额外通知。
 *
 * 数值范围与 [com.liyu.ime.smart.WordAssociationController] 的淘汰逻辑对齐：
 * 上限至少 1 对、过期天数至少 1 天；设置页只提供现实可用的几档（1000–10000 对、
 * 7–365 天），避免用户把表调到联想无意义的大小。
 */
class WordAssociationPrefs private constructor(
    shared: SharedPreferences,
) : PreferenceDelegateOwner(shared, R.string.word_association) {

    companion object {
        const val WORD_ASSOCIATION_ENABLED = "word_association_enabled"
        const val WORD_ASSOCIATION_LIMIT = "word_association_limit"
        const val WORD_ASSOCIATION_EXPIRE_DAYS = "word_association_expire_days"
        const val WORD_ASSOCIATION_MIN_COUNT = "word_association_min_count"

        /**
         * 通用后续词（语料/模型）开关。
         *
         * 默认开：新装没有任何自学习历史，只靠用户历史等于「联想行永远是空的」。
         * 关闭后只显示用户自己打出来的后续词，排序与升级前完全一致。
         */
        const val GENERIC_ASSOCIATION = "generic_association"

        /** 默认上限：5000 对词约 300–600 KB，够用且不占空间。 */
        const val DEFAULT_LIMIT = 5000

        /** 默认过期：30 天没再用过就淘汰。 */
        const val DEFAULT_EXPIRE_DAYS = 30

        /** 默认最小共现：1 次也出候选（越用越准，不必等第二遍）。 */
        const val DEFAULT_MIN_COUNT = 1

        @Volatile
        private var instance: WordAssociationPrefs? = null

        fun from(context: Context): WordAssociationPrefs =
            instance ?: synchronized(this) {
                instance ?: WordAssociationPrefs(
                    PreferenceManager.getDefaultSharedPreferences(context.applicationContext),
                ).also { instance = it }
            }
    }

    /** 总开关，默认开：只在本机记录，不联网、不上传。 */
    val enabled = bool(WORD_ASSOCIATION_ENABLED, true)

    /** 最多记多少对词；超出后按「次数 × 时间衰减」淘汰最低的。 */
    val limit = int(WORD_ASSOCIATION_LIMIT, DEFAULT_LIMIT)

    /** 多少天没用过就不参与联想，并在下一次写入时淘汰。 */
    val expireDays = int(WORD_ASSOCIATION_EXPIRE_DAYS, DEFAULT_EXPIRE_DAYS)

    /** 至少共现几次才当候选。 */
    val minCount = int(WORD_ASSOCIATION_MIN_COUNT, DEFAULT_MIN_COUNT)

    /**
     * 通用后续词（随包语料/模型 + 精选表）是否参与联想，默认开。
     *
     * 设置页在「词语联想（实验性）」那一行的正下方：标题「通用后续词（语料/模型）」，
     * 摘要「上屏一个词后，用随包语料表的常见搭配补位；关闭则只用本机学到的联想」，
     * 开关直接读写本偏好；总开关关掉时整组联想子项一起收起（与上限、天数等行同一处理）。
     */
    val genericAssociation = bool(GENERIC_ASSOCIATION, true)
}
