// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.core

import io.kotest.core.spec.style.FunSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets.UTF_8

// 规范固定的字面量：故意不复用 CandidateStream 的常量，否则实现改错常量时测试会跟着一起错
private const val STREAM_HEADER_SIZE = 40
private const val STREAM_RECORD_SIZE = 40

/** 一条待打包的候选：字段与线上记录一一对应，测试只关心值本身 */
private class Rec(
    val text: String = "",
    val comment: String = "",
    val label: String = "",
    val score: Float = 0f,
    val features: Int = 0,
    val ordinal: Int = 0,
    val bucket: Int = 0,
)

/**
 * 按规范手写 upper 帧：40 B 头部 + 40 B/记录 + 文本区，全部小端。
 * JVM 测试加载不了 .so，所以生产侧的打包只能在这里复刻，偏移写死不复用被测实现。
 */
private fun frame(
    vararg records: Rec,
    totalCount: Int = -1,
    highlighted: Int = 0,
    bucketCount: Int = 0,
    bucketBegin: IntArray = intArrayOf(0, 0, 0),
): ByteBuffer {
    val columns = records.map { record ->
        listOf(record.text, record.comment, record.label).map { it.toByteArray(UTF_8) }
    }
    val textBytes = columns.sumOf { row -> row.sumOf { it.size } }
    val capacity = STREAM_HEADER_SIZE + records.size * STREAM_RECORD_SIZE + textBytes
    val buffer = ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN)
    buffer.putInt(0x00, CandidateStream.MAGIC)
    buffer.putShort(0x04, CandidateStream.VERSION.toShort())
    buffer.putShort(0x06, STREAM_HEADER_SIZE.toShort())
    buffer.putInt(0x08, records.size)
    buffer.putInt(0x0C, textBytes)
    buffer.putInt(0x10, totalCount)
    buffer.putInt(0x14, highlighted)
    buffer.putInt(0x18, bucketCount)
    buffer.putInt(0x1C, bucketBegin[0])
    buffer.putInt(0x20, bucketBegin[1])
    buffer.putInt(0x24, bucketBegin[2])
    var textCursor = 0
    records.forEachIndexed { index, record ->
        val base = STREAM_HEADER_SIZE + index * STREAM_RECORD_SIZE
        val (text, comment, label) = columns[index]
        buffer.putInt(base + 0x00, textCursor)
        buffer.putInt(base + 0x04, text.size)
        textCursor += text.size
        buffer.putInt(base + 0x08, textCursor)
        buffer.putInt(base + 0x0C, comment.size)
        textCursor += comment.size
        buffer.putInt(base + 0x10, textCursor)
        buffer.putInt(base + 0x14, label.size)
        textCursor += label.size
        buffer.putFloat(base + 0x18, record.score)
        buffer.putInt(base + 0x1C, record.features)
        buffer.putInt(base + 0x20, record.ordinal)
        buffer.putInt(base + 0x24, record.bucket)
    }
    var blobCursor = STREAM_HEADER_SIZE + records.size * STREAM_RECORD_SIZE
    columns.forEach { row ->
        row.forEach { bytes ->
            buffer.position(blobCursor)
            buffer.put(bytes)
            blobCursor += bytes.size
        }
    }
    // 与 native 返回时一致：position=0、limit=总长
    buffer.position(0)
    return buffer
}

private fun expectIllegalState(action: () -> Unit): String {
    val failure = assertThrows(IllegalStateException::class.java) { action() }
    return failure.message.orEmpty()
}

class CandidateStreamTest {
    @Test
    fun normalFrameRoundTripsEveryField() {
        val first = Rec("你好", "ni hao", "1", 12.5f, -1, 7, 0)
        val second = Rec("拟好", "", "2", -1.25f, 0x01020304, 0, 1)
        val third = Rec("你号", "ni hao", "3", 0f, 0x7FFFFFFF, 99, 2)
        val buffer = frame(
            first, second, third,
            totalCount = 3, highlighted = 1,
            bucketCount = 3, bucketBegin = intArrayOf(0, 1, 2),
        )
        // 调用方游标不在 0：read 必须只做绝对读，不能顺手 reset 掉它
        buffer.position(7)
        val parsed = CandidateStream.read(buffer)
        assertEquals(3, parsed.totalCount)
        assertEquals(1, parsed.highlighted)
        assertEquals(3, parsed.entries.size)
        listOf(first, second, third).forEachIndexed { index, expected ->
            val actual = parsed.entries[index]
            assertEquals(expected.text, actual.text)
            assertEquals(expected.comment, actual.comment)
            assertEquals(expected.label, actual.label)
            assertEquals(expected.score, actual.score, 0f)
            assertEquals(expected.features, actual.features)
            assertEquals(expected.ordinal, actual.ordinal)
            // bucket 由 bucketBegin 区间推出：{0,1,2} 正好是三桶各一条
            assertEquals(expected.bucket, actual.bucket)
        }
        assertEquals(7, buffer.position())
        assertEquals(buffer.capacity(), buffer.limit())
    }

    @Test
    fun countsPassThroughIncludingUnknownTotal() {
        val unknown = CandidateStream.read(frame(Rec("甲"), totalCount = -1, highlighted = 0))
        assertEquals(-1, unknown.totalCount)
        assertEquals(0, unknown.highlighted)
        val known = CandidateStream.read(frame(Rec("甲"), totalCount = 13, highlighted = 2))
        assertEquals(13, known.totalCount)
        assertEquals(2, known.highlighted)
    }

    @Test
    fun emptyFrameReturnsNoEntries() {
        val parsed = CandidateStream.read(frame(totalCount = 0, highlighted = 0))
        assertEquals(0, parsed.entries.size)
        assertTrue(parsed.entries.isEmpty())
        assertEquals(0, parsed.totalCount)
    }

    @Test
    fun emptyStringsDecodeToEmptyButNeighbourRoundTrips() {
        val buffer = frame(Rec(), Rec("甲", "jia", "1"))
        // 空串的 off 允许任意：把 0 号记录三个 off 全改成不可能的值，读取方只能看 len
        buffer.putInt(STREAM_HEADER_SIZE + 0x00, Int.MAX_VALUE)
        buffer.putInt(STREAM_HEADER_SIZE + 0x08, Int.MAX_VALUE)
        buffer.putInt(STREAM_HEADER_SIZE + 0x10, Int.MAX_VALUE)
        val parsed = CandidateStream.read(buffer)
        assertEquals(2, parsed.entries.size)
        assertEquals("", parsed.entries[0].text)
        assertEquals("", parsed.entries[0].comment)
        assertEquals("", parsed.entries[0].label)
        assertEquals("甲", parsed.entries[1].text)
        assertEquals("jia", parsed.entries[1].comment)
        assertEquals("1", parsed.entries[1].label)
    }

    @Test
    fun nonAsciiTextRoundTripsByteExactly() {
        val text = "你好"
        val comment = "nǐ hǎo"
        val parsed = CandidateStream.read(frame(Rec(text, comment, "1")))
        assertEquals(text, parsed.entries[0].text)
        assertEquals(comment, parsed.entries[0].comment)
        // 逐字节比较：UTF-8 多字节序列不能在读取时被截断或替换
        assertTrue(parsed.entries[0].text.toByteArray(UTF_8).contentEquals(text.toByteArray(UTF_8)))
        assertEquals(6, parsed.entries[0].text.toByteArray(UTF_8).size)
    }

    @Test
    fun badMagicThrows() {
        val buffer = frame(Rec("甲"))
        buffer.putInt(0x00, 0x12345678)
        assertTrue(expectIllegalState { CandidateStream.read(buffer) }.contains("magic"))
    }

    @Test
    fun wrongVersionThrows() {
        val buffer = frame(Rec("甲"))
        buffer.putShort(0x04, 2.toShort())
        assertTrue(expectIllegalState { CandidateStream.read(buffer) }.contains("version"))
    }

    @Test
    fun wrongHeaderSizeThrows() {
        val buffer = frame(Rec("甲"))
        // 36 是旧规范的头部长度，必须被 40 B 的现行格式拒绝
        buffer.putShort(0x06, 36.toShort())
        assertTrue(expectIllegalState { CandidateStream.read(buffer) }.contains("headerSize"))
    }

    @Test
    fun truncatedBufferThrows() {
        val buffer = frame(Rec("甲"), Rec("乙"), Rec("丙"))
        // 只剩头部，但 header 里仍声称 recordCount = 3
        buffer.limit(STREAM_HEADER_SIZE)
        assertTrue(expectIllegalState { CandidateStream.read(buffer) }.contains("recordCount"))
    }

    @Test
    fun textBytesOverrunThrows() {
        val buffer = frame(Rec("甲"))
        val textBytes = buffer.getInt(0x0C)
        buffer.putInt(0x0C, textBytes + 64)
        assertTrue(expectIllegalState { CandidateStream.read(buffer) }.contains("textBytes"))
    }

    @Test
    fun bucketBeginOutOfOrderThrows() {
        val buffer = frame(
            Rec("甲"), Rec("乙"), Rec("丙"),
            bucketCount = 3, bucketBegin = intArrayOf(0, 2, 1),
        )
        assertTrue(expectIllegalState { CandidateStream.read(buffer) }.contains("bucketBegin"))
    }

    @Test
    fun invalidBucketCountThrows() {
        val buffer = frame(Rec("甲"), Rec("乙"), bucketCount = 2)
        assertTrue(expectIllegalState { CandidateStream.read(buffer) }.contains("bucketCount"))
    }

    @Test
    fun unsegmentedFrameRejectsNonZeroBucketBegin() {
        val buffer = frame(Rec("甲"), bucketCount = 0, bucketBegin = intArrayOf(0, 0, 1))
        assertTrue(expectIllegalState { CandidateStream.read(buffer) }.contains("bucketBegin"))
    }

    @Test
    fun unsegmentedFrameUsesRecordBucket() {
        // bucketCount = 0 是当前 native 唯一会产出的形态：顺序来自 librime，桶只是记录上的标注
        val buffer = frame(
            Rec("甲", bucket = 0),
            Rec("乙", bucket = 1),
            Rec("丙", bucket = 2),
            bucketCount = 0,
        )
        val parsed = CandidateStream.read(buffer)
        assertEquals(listOf("甲", "乙", "丙"), parsed.entries.map { it.text })
        assertEquals(listOf(0, 1, 2), parsed.entries.map { it.bucket })
    }

    @Test
    fun segmentedFrameDerivesBucketFromRanges() {
        val buffer = frame(
            Rec("甲", bucket = 2),
            Rec("乙", bucket = 2),
            Rec("丙", bucket = 2),
            Rec("丁", bucket = 2),
            bucketCount = 3,
            bucketBegin = intArrayOf(0, 1, 3),
        )
        val parsed = CandidateStream.read(buffer)
        assertEquals(4, parsed.entries.size)
        // 记录自带 bucket 全是 2（故意写错），分段模式下必须被区间 {0,1,3} 覆盖
        assertEquals(listOf(0, 1, 1, 2), parsed.entries.map { it.bucket })
    }
}

/**
 * 本仓库 `:app:testDebugUnitTest` 走 `useJUnitPlatform()` 且没有 junit-vintage-engine，
 * 纯 JUnit 4 类只会被编译、不会被平台发现执行（既有多处测试注释记录了同一事实）。
 * 这里把 [CandidateStreamTest] 的每个 `@Test` 方法挂到 Kotest 上，让 V2 验收的断言真正跑起来。
 */
class CandidateStreamPlatformTest : FunSpec({
    val subject = CandidateStreamTest()
    CandidateStreamTest::class.java.methods
        .filter { it.isAnnotationPresent(Test::class.java) }
        .sortedBy { it.name }
        .forEach { method ->
            test(method.name) { method.invoke(subject) }
        }
})
