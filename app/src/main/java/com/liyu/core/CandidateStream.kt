/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * `Rime.getRimeCandidateStream` 线上格式的读取器。
 *
 * native 侧把整页候选打包进一块 arena 并只跨边界一次，arena 的下一次按键会覆写这块内存。
 * 因此这里只做绝对读：既不复制整块数据，也不移动调用方的 `position`，调用方拿到同一个 buffer
 * 后还能按原游标继续用。字符串同理，只有非空 `len` 才真正解成 `String`。
 *
 * 格式（全部小端）：40 B 头部 + 40 B * recordCount 记录区 + 紧跟其后的 UTF-8 文本区，
 * 记录里的 `off` 一律相对文本区起点。
 */
object CandidateStream {
    const val MAGIC: Int = 0x43594C52
    const val VERSION: Int = 1
    const val HEADER_SIZE: Int = 40
    const val RECORD_SIZE: Int = 40

    // 头部字段偏移。顺序即打包顺序，改这里必须同步 native 侧的 candidate_stream.cc。
    private const val OFF_MAGIC = 0x00
    private const val OFF_VERSION = 0x04
    private const val OFF_HEADER_SIZE = 0x06
    private const val OFF_RECORD_COUNT = 0x08
    private const val OFF_TEXT_BYTES = 0x0C
    private const val OFF_TOTAL_COUNT = 0x10
    private const val OFF_HIGHLIGHTED = 0x14
    private const val OFF_BUCKET_COUNT = 0x18
    private const val OFF_BUCKET_BEGIN = 0x1C

    /** 记录区之后的文本区只是字节池，记录里只留 offset/len，避免逐条分配字节数组 */
    private const val REC_TEXT_OFF = 0x00
    private const val REC_TEXT_LEN = 0x04
    private const val REC_COMMENT_OFF = 0x08
    private const val REC_COMMENT_LEN = 0x0C
    private const val REC_LABEL_OFF = 0x10
    private const val REC_LABEL_LEN = 0x14
    private const val REC_SCORE = 0x18
    private const val REC_FEATURES = 0x1C
    private const val REC_ORDINAL = 0x20
    private const val REC_BUCKET = 0x24

    /** 桶数量：0 = 记录未分段（当前唯一会出现的值），3 = 按 `bucketBegin` 分段 */
    private const val BUCKET_COUNT = 3

    data class Entry(
        val text: String,
        val comment: String,
        val label: String,
        val score: Float,
        val features: Int,
        val ordinal: Int,
        val bucket: Int,
    )

    data class Frame(
        val totalCount: Int,
        val highlighted: Int,
        val entries: List<Entry>,
    )

    fun read(buffer: ByteBuffer): Frame {
        // duplicate() 与调用方共享内容但游标独立；顺序显式锁小端，因为
        // NewDirectByteBuffer 给出的 direct buffer 默认是大端，不能依赖调用方设置。
        val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val limit = view.limit()
        check(limit >= HEADER_SIZE) {
            "candidate stream 头部不足：limit=$limit < HEADER_SIZE=$HEADER_SIZE"
        }
        val magic = view.getInt(OFF_MAGIC)
        check(magic == MAGIC) {
            "candidate stream magic 不匹配：0x${Integer.toHexString(magic)}" +
                " != 0x${Integer.toHexString(MAGIC)}"
        }
        val version = view.getShort(OFF_VERSION).toInt() and 0xFFFF
        check(version == VERSION) {
            "candidate stream version 不匹配：$version != $VERSION"
        }
        val headerSize = view.getShort(OFF_HEADER_SIZE).toInt() and 0xFFFF
        check(headerSize == HEADER_SIZE) {
            "candidate stream headerSize 不匹配：$headerSize != $HEADER_SIZE"
        }
        val recordCount = view.getInt(OFF_RECORD_COUNT)
        check(recordCount >= 0) {
            "candidate stream recordCount=$recordCount 非法"
        }
        val textBytes = view.getInt(OFF_TEXT_BYTES)
        check(textBytes >= 0) {
            "candidate stream textBytes=$textBytes 非法"
        }

        // 用 Long 累加：recordCount 是原生给的整数，直接乘 RECORD_SIZE 会在越界输入上溢出成负数
        val recordsEnd = HEADER_SIZE.toLong() + recordCount.toLong() * RECORD_SIZE
        check(recordsEnd <= limit.toLong()) {
            "candidate stream 记录区越界：HEADER_SIZE + recordCount * RECORD_SIZE" +
                " = $recordsEnd > limit=$limit"
        }
        val blobEnd = recordsEnd + textBytes
        check(blobEnd <= limit.toLong()) {
            "candidate stream 文本区越界：HEADER_SIZE + recordCount * RECORD_SIZE +" +
                " textBytes = $blobEnd > limit=$limit"
        }

        val totalCount = view.getInt(OFF_TOTAL_COUNT)
        val highlighted = view.getInt(OFF_HIGHLIGHTED)
        val bucketCount = view.getInt(OFF_BUCKET_COUNT)
        val bucketBegin = IntArray(BUCKET_COUNT) { view.getInt(OFF_BUCKET_BEGIN + it * Int.SIZE_BYTES) }
        val segmented = bucketCount == BUCKET_COUNT
        check(bucketCount == 0 || segmented) {
            "candidate stream bucketCount=$bucketCount 非法：只允许 0（未分段）或 $BUCKET_COUNT（分段）"
        }
        if (segmented) {
            check(bucketBegin[0] == 0) {
                "candidate stream bucketBegin[0]=${bucketBegin[0]} 必须为 0"
            }
            check(bucketBegin[0] <= bucketBegin[1] && bucketBegin[1] <= bucketBegin[2]) {
                "candidate stream bucketBegin 必须单调不减：${bucketBegin.joinToString()}"
            }
            check(bucketBegin[2] <= recordCount) {
                "candidate stream bucketBegin[2]=${bucketBegin[2]} 超过 recordCount=$recordCount"
            }
        } else {
            check(bucketBegin.all { it == 0 }) {
                "candidate stream bucketCount=0 时 bucketBegin 必须全为 0：${bucketBegin.joinToString()}"
            }
        }

        // 文本区整体切一次，之后每条字符串只做一次 slice()，避免逐条重新定位
        val blob = view.duplicate()
        blob.position(recordsEnd.toInt())
        blob.limit(blobEnd.toInt())
        val textRegion = blob.slice()

        val entries = ArrayList<Entry>(recordCount)
        for (index in 0 until recordCount) {
            val base = HEADER_SIZE + index * RECORD_SIZE
            val recordBucket = view.getInt(base + REC_BUCKET)
            val bucket = if (segmented) {
                bucketOf(index, bucketBegin)
            } else {
                check(recordBucket in 0..2) {
                    "candidate stream record[$index].bucket=$recordBucket 非法"
                }
                recordBucket
            }
            entries += Entry(
                text = decodeString(
                    textRegion, view.getInt(base + REC_TEXT_OFF), view.getInt(base + REC_TEXT_LEN),
                    textBytes, index, "text",
                ),
                comment = decodeString(
                    textRegion, view.getInt(base + REC_COMMENT_OFF), view.getInt(base + REC_COMMENT_LEN),
                    textBytes, index, "comment",
                ),
                label = decodeString(
                    textRegion, view.getInt(base + REC_LABEL_OFF), view.getInt(base + REC_LABEL_LEN),
                    textBytes, index, "label",
                ),
                score = view.getFloat(base + REC_SCORE),
                features = view.getInt(base + REC_FEATURES),
                ordinal = view.getInt(base + REC_ORDINAL),
                bucket = bucket,
            )
        }
        return Frame(totalCount = totalCount, highlighted = highlighted, entries = entries)
    }

    /** 记录顺序即输出顺序；分段时桶由区间推出，未分段时桶来自记录自身 */
    private fun bucketOf(index: Int, bucketBegin: IntArray): Int = when {
        index >= bucketBegin[2] -> 2
        index >= bucketBegin[1] -> 1
        else -> 0
    }

    /**
     * 空串（`len == 0`）直接给 `""`，连 `off` 都不校验：规范允许空串的 `off` 任意，
     * 读取方只能看 `len`，这样 native 不必为占位字符串维护偏移。
     */
    private fun decodeString(
        region: ByteBuffer,
        off: Int,
        len: Int,
        textBytes: Int,
        index: Int,
        name: String,
    ): String {
        check(len >= 0) {
            "candidate stream record[$index].${name}Len=$len 非法"
        }
        if (len == 0) return ""
        check(off >= 0 && off.toLong() + len <= textBytes.toLong()) {
            "candidate stream record[$index].$name 越界：off=$off len=$len textBytes=$textBytes"
        }
        // slice() 只建视图，编码时才发生一次解码；不经过 byte[] 中转
        val slice = region.duplicate()
        slice.position(off)
        slice.limit(off + len)
        return Charsets.UTF_8.decode(slice.slice()).toString()
    }
}
