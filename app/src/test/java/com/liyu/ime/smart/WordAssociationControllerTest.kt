// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.io.File

/**
 * 词联想（本地自学习二元联想）的纯逻辑验收。
 *
 * 全部用例只跑 JVM：时钟、设置、存储路径都是注入的，不碰 Android 运行时，也不碰
 * 真实用户目录——临时目录在测试开始前创建。
 */
class WordAssociationControllerTest : FunSpec({
    val day = 24L * 60L * 60L * 1000L
    val temp = createTempDirectory().toFile()

    var now = 1_700_000_000_000L
    var enabled = true
    var sensitive = false
    var limit = WordAssociationController.DEFAULT_LIMIT
    var expireDays = WordAssociationController.DEFAULT_EXPIRE_DAYS
    var minCount = WordAssociationController.DEFAULT_MIN_COUNT
    var counter = 0

    fun file(): File = File(temp, "word-association-${counter++}.tsv")

    /** 生产同构的控制器：同步持久化，文件写入立刻可见。 */
    fun controller(store: WordAssociationStore? = null) = WordAssociationController(
        settings = {
            WordAssociationController.Settings(
                enabled = enabled,
                limit = limit,
                expireDays = expireDays,
                minCount = minCount,
                sensitive = sensitive,
            )
        },
        clock = { now },
        store = store,
        persist = { task -> task() },
    )

    fun WordAssociationController.type(vararg words: String) {
        words.forEach { record(null, it) }
    }

    beforeTest {
        now = 1_700_000_000_000L
        enabled = true
        sensitive = false
        limit = WordAssociationController.DEFAULT_LIMIT
        expireDays = WordAssociationController.DEFAULT_EXPIRE_DAYS
        minCount = WordAssociationController.DEFAULT_MIN_COUNT
    }

    test("上屏两个词后再次上屏第一个词，给出后续候选") {
        val c = controller()
        c.record(null, "今天") shouldBe false
        c.record(null, "天气") shouldBe true
        c.record(null, "今天") shouldBe true
        val suggestions = c.suggestions()
        suggestions.size shouldBe 1
        suggestions.single().from shouldBe "今天"
        suggestions.single().text shouldBe "天气"
    }

    test("链式联想：上屏候选后它自己成为新的前缀") {
        val c = controller()
        c.type("今天", "天气", "很好")
        c.record(null, "今天") shouldBe true
        c.suggestions().map { it.text } shouldBe listOf("天气")
        // 点按「天气」就是一次普通上屏，之后查的就是「天气」的后续。
        c.record(null, "天气") shouldBe true
        c.suggestions().map { it.text } shouldBe listOf("很好")
    }

    test("排序：共现次数多的优先") {
        val c = controller()
        c.type("今天", "A", "今天", "A", "今天", "B")
        c.record(null, "今天") shouldBe true
        c.suggestions().map { it.text } shouldContainExactly listOf("A", "B")
    }

    test("排序：次数相同时更近用过的在前") {
        val c = controller()
        c.type("今天", "X")
        now += 10 * day
        c.type("今天", "Y")
        c.record(null, "今天") shouldBe true
        c.suggestions().map { it.text } shouldContainExactly listOf("Y", "X")
    }

    test("时间衰减能压过次数：很久以前的高频词让位给新词") {
        val c = controller()
        repeat(3) { c.type("今天", "X") }
        now += 29 * day
        c.type("今天", "Y")
        c.record(null, "今天") shouldBe true
        c.suggestions().map { it.text } shouldContainExactly listOf("Y", "X")
    }

    test("候选最多三条") {
        val c = controller()
        listOf("A", "B", "C", "D").forEach { c.type("今天", it) }
        c.record(null, "今天") shouldBe true
        c.suggestions().size shouldBe 3
    }

    test("总开关关闭：既不记录也不出候选") {
        enabled = false
        val c = controller()
        c.record(null, "今天") shouldBe false
        c.record(null, "天气") shouldBe false
        c.entryCount() shouldBe 0
        c.suggestions().shouldBeEmpty()
        enabled = true
        c.suggestions().shouldBeEmpty()
    }

    test("敏感输入框：既不记录也不出候选") {
        sensitive = true
        val c = controller()
        c.record(null, "今天") shouldBe false
        c.record(null, "天气") shouldBe false
        c.entryCount() shouldBe 0
        c.suggestions().shouldBeEmpty()
    }

    test("T9 方案不记录也不出候选，切回普通方案后恢复") {
        val c = controller()
        c.onSchema("t9_pinyin")
        c.record(null, "今天") shouldBe false
        c.entryCount() shouldBe 0
        c.suggestions().shouldBeEmpty()
        c.onSchema("luna_pinyin")
        c.record(null, "今天") shouldBe false
        c.record(null, "天气") shouldBe true
        c.record(null, "今天")
        c.suggestions().map { it.text } shouldBe listOf("天气")
    }

    test("纯数字、纯标点、空白、超长、含控制字符都不算词，并且断开链") {
        val c = controller()
        c.record(null, "今天") shouldBe false
        c.record(null, "12345") shouldBe false
        c.record(null, "天气") shouldBe false
        c.record(null, "。") shouldBe false
        c.record(null, "很好") shouldBe false
        c.record(null, "   ") shouldBe false
        c.record(null, "字".repeat(WordAssociationController.MAX_WORD_LENGTH + 1)) shouldBe false
        c.record(null, "带\n换行") shouldBe false
        c.entryCount() shouldBe 0
    }

    test("超过 30 秒没上屏就不再配对") {
        val c = controller()
        c.record(null, "今天") shouldBe false
        now += WordAssociationController.IDLE_TIMEOUT_MS + 1
        c.record(null, "天气") shouldBe false
        c.entryCount() shouldBe 0
        // 链从「天气」重新开始。
        c.record(null, "很好") shouldBe true
        c.entryCount() shouldBe 1
    }

    test("光标前不是上一个词时不配对（移动光标、换输入框、宿主改写）") {
        val c = controller()
        c.record(null, "今天") shouldBe false
        // 光标前就是「今天」，配对成立。
        c.record("我在今天天气", "天气") shouldBe true
        c.record(null, "今天") shouldBe true
        // 光标前不是「今天」，说明用户挪过光标或被宿主改写，不配对。
        c.record("别处天气", "天气") shouldBe false
        c.entryCount() shouldBe 2
    }

    test("超过上限时淘汰分数最低、最久没用的那一对") {
        limit = 2
        val store = WordAssociationStore(file())
        store.save(
            listOf(
                WordAssociationController.Entry("今天", "A", 1, now - 2 * day),
                WordAssociationController.Entry("今天", "B", 1, now - day),
                WordAssociationController.Entry("今天", "C", 1, now),
            ),
        ) shouldBe true
        val c = controller(store)
        // 载入即按上限淘汰最久没用的那条。
        c.entryCount() shouldBe 2
        c.record(null, "今天") shouldBe false
        c.suggestions().map { it.text } shouldContainExactly listOf("C", "B")
        // 写入路径同样受上限约束：新增一条就挤掉分数最低的一条。
        c.record(null, "今天") shouldBe true
        c.record(null, "D") shouldBe true
        c.entryCount() shouldBe 2
        c.suggestions().map { it.text }.contains("B") shouldBe false
    }

    test("超过保留天数的一对不再参与，并在下次写入时淘汰") {
        expireDays = 1
        val c = controller()
        c.type("今天", "天气")
        c.record(null, "今天") shouldBe true
        c.suggestions().map { it.text } shouldBe listOf("天气")
        now += 2 * day
        // 空闲超时：链断开，只重新起头。
        c.record(null, "今天") shouldBe false
        c.record(null, "好吗") shouldBe true
        // 「今天 → 天气」与「天气 → 今天」都过期，被同一次写入淘汰。
        c.entryCount() shouldBe 1
        c.record(null, "今天") shouldBe true
        c.suggestions().map { it.text } shouldBe listOf("好吗")
        c.entryCount() shouldBe 2
    }

    test("忘记一条：只删那一对，并且下一次还在") {
        val c = controller()
        c.type("今天", "A")
        c.record(null, "今天") shouldBe true
        c.suggestions().size shouldBe 1
        c.forget("今天", "A") shouldBe true
        c.suggestions().shouldBeEmpty()
        c.forget("今天", "A") shouldBe false
    }

    test("文件损坏时丢弃重建，不崩溃") {
        val damaged = File(temp, "damaged-${counter++}.tsv")
        damaged.writeText("这不是 TSV\n随便几行\t也没有头\n")
        val store = WordAssociationStore(damaged)
        val c = controller(store)
        c.entryCount() shouldBe 0
        damaged.exists() shouldBe false
        c.type("今天", "天气")
        damaged.exists() shouldBe true
        store.load().size shouldBe 1
    }

    test("TSV 往返：新实例从同一文件恢复共现") {
        val store = WordAssociationStore(file())
        val c = controller(store)
        c.type("今天", "天气")
        store.load().size shouldBe 1
        val reloaded = controller(store)
        reloaded.entryCount() shouldBe 1
        reloaded.record(null, "今天") shouldBe false
        reloaded.suggestions().map { it.text } shouldBe listOf("天气")
    }

    test("写入 → 重新加载 → 记录仍在（路径、次数与时间戳都保留）") {
        val path = file()
        val store = WordAssociationStore(path)
        val c = controller(store)
        c.type("今天", "天气")
        // 生产路径是 <externalFilesDir>/rime/word-association.tsv；这里只验证同一份
        // 文件被写出来、头行正确，且新实例能读回。
        path.isFile shouldBe true
        path.readText(Charsets.UTF_8).lineSequence().first() shouldBe
            "# rime-liyu-word-association 1"
        val reloaded = controller(store)
        reloaded.entryCount() shouldBe 1
        val entry = store.load().single()
        entry.from shouldBe "今天"
        entry.to shouldBe "天气"
        entry.count shouldBe 1
        entry.lastUsed shouldBe now
        // 重新加载后链从零开始：第一个词只起头，第二个词才配对。
        reloaded.record(null, "天气") shouldBe false
        reloaded.record(null, "今天") shouldBe true
        val third = controller(store)
        third.entryCount() shouldBe 2
        store.load().first { it.from == "今天" && it.to == "天气" }.count shouldBe 1
    }

    test("持久化不延迟：上屏后立刻把写入任务交给调度器，并合并同一批改动") {
        val store = WordAssociationStore(file())
        val queued = ArrayList<() -> Unit>()
        val c = WordAssociationController(
            settings = { WordAssociationController.Settings.DEFAULTS },
            clock = { now },
            store = store,
            persist = { task -> queued += task },
        )
        c.type("今天", "天气", "今天")
        // 三次上屏（今天→天气、天气→今天）都发生在第一次写入任务执行之前：
        // 任务只排一次，执行时写的是当时的最新整表。
        queued.size shouldBe 1
        queued.removeAt(0)()
        store.load().map { it.from to it.to } shouldContainExactly listOf("今天" to "天气", "天气" to "今天")
        // 写完不再留临时文件（rename 原子替换）。
        File(store.path.absolutePath + ".tmp").exists() shouldBe false
    }

    test("文件超过 4 MiB 视为损坏并丢弃") {
        val huge = File(temp, "huge-${counter++}.tsv")
        huge.writeBytes(ByteArray(4 * 1024 * 1024 + 1) { 'x'.code.toByte() })
        val store = WordAssociationStore(huge)
        store.load().shouldBeEmpty()
        huge.exists() shouldBe false
    }

    test("清理已学联想后表为空，并且不再出候选") {
        val store = WordAssociationStore(file())
        val c = controller(store)
        c.type("今天", "天气")
        c.entryCount() shouldBe 1
        c.clear()
        c.entryCount() shouldBe 0
        c.suggestions().shouldBeEmpty()
        store.load().shouldBeEmpty()
    }

    test("通用联想用的上下文：只在允许联想时给出上一个词") {
        val c = controller()
        c.activeContext() shouldBe null
        c.record(null, "今天") shouldBe false
        c.activeContext() shouldBe "今天"
        // 空闲超时后链已断，上下文不再成立。
        now += WordAssociationController.IDLE_TIMEOUT_MS + 1
        c.activeContext() shouldBe null
        // 敏感框与总开关同样是否决项。
        c.record(null, "今天") shouldBe false
        sensitive = true
        c.activeContext() shouldBe null
        sensitive = false
        enabled = false
        c.activeContext() shouldBe null
    }

    test("融合证据：后续词、全表最大次数与对数一次给出") {
        val c = controller()
        c.type("今天", "A", "今天", "A", "今天", "B", "明天", "C", "明天", "C", "明天", "C")
        c.record(null, "今天") shouldBe true
        val evidence = c.evidenceFor("今天")
        evidence.pairs.map { it.first } shouldContainExactly listOf("A", "B")
        evidence.pairs.map { it.second } shouldContainExactly listOf(2, 1)
        evidence.maxCount shouldBe 3
        evidence.pairCount shouldBe c.entryCount()
        // 其它上下文的后续词不会混进来。
        c.evidenceFor("明天").pairs.map { it.first } shouldContainExactly listOf("C")
        // 别的上下文没有任何共现时返回空表，但最大次数与对数仍然成立。
        c.evidenceFor("后天").pairs.shouldBeEmpty()
        c.evidenceFor("后天").maxCount shouldBe 3
    }

    test("融合证据：开关关闭或敏感框时不外泄任何历史") {
        val c = controller()
        c.type("今天", "A")
        c.record(null, "今天") shouldBe true
        sensitive = true
        c.evidenceFor("今天").pairs.shouldBeEmpty()
        c.evidenceFor("今天").pairCount shouldBe 0
        sensitive = false
        enabled = false
        c.evidenceFor("今天").pairs.shouldBeEmpty()
    }
})

/** JUnit 临时目录；不依赖 Android 的 `Instrumentation`。 */
private fun createTempDirectory(): java.nio.file.Path =
    java.nio.file.Files.createTempDirectory("word-association-test")
