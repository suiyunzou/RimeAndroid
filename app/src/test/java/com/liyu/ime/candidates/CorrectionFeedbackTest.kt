// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

import com.osfans.trime.core.CandidateProto
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.io.File
import java.nio.file.Files
import kotlin.math.exp

/**
 * 纠错反馈学习的回归基线（[CorrectionFeedback] / [CorrectionFeedbackStore] /
 * [CorrectionFeedbackRecorder] + [CandidateLayering] 里的层内重排）。
 *
 * 全部纯 Kotlin、可 JVM 跑：没有引擎、没有 Android、没有真机。契约见
 * `docs/specs/candidate-layering.md` 的「反馈学习」一节。
 */
class CorrectionFeedbackTest : FunSpec({
    fun row(text: String, index: Int, comment: String = "") =
        IndexedCandidate(index, CandidateProto(text, comment, ""))

    fun correction(original: String, corrected: String): String =
        "\u2063local:correction|$original|$corrected"

    fun sentence(original: String, corrected: String): String =
        "\u2063local:sentence|$original|$corrected"

    fun texts(items: List<IndexedCandidate>) = items.map { it.candidate.text }

    fun indexes(items: List<IndexedCandidate>) = items.map { it.index }

    fun pair(input: String, corrected: String) = CorrectionFeedback.Pair(input, corrected)

    fun scores(vararg pairs: Pair<CorrectionFeedback.Pair, Double>) =
        CorrectionFeedbackScores.ofScores(pairs.toMap())

    val meifa = pair("meifa", "meida")
    val womeifa = pair("womeifa", "yemeida")

    // ---------------------------------------------------------------- 打分

    test("半衰期：等量正负归零，30 天前的净正分衰减到 1/e") {
        val day = 24L * 60L * 60L * 1000L
        val now = 1_767_225_600_000L
        // 等量的接受与拒绝 → 0，与年龄无关（30 天前也一样）。
        CorrectionFeedback.score(1, 1, now - 30 * day, now) shouldBe 0.0
        CorrectionFeedback.score(5, 5, now - 30 * day, now) shouldBe 0.0
        // 新鲜的正分就是净次数；30 天前同样计数只剩 1/e ≈ 0.3679。
        val fresh = CorrectionFeedback.score(3, 0, now, now)
        fresh shouldBe 3.0
        val aged = CorrectionFeedback.score(3, 0, now - 30 * day, now)
        (kotlin.math.abs(aged - 3.0 * exp(-1.0)) < 1e-9) shouldBe true
        (kotlin.math.abs(aged / fresh - exp(-1.0)) < 1e-9) shouldBe true
        // 未来时间戳（时钟跳变）不倒欠分数：age 下限 0。
        CorrectionFeedback.score(2, 0, now + 10 * day, now) shouldBe 2.0
    }

    test("分数入口：没有事件的对是 0，净负分是负、净正分是正") {
        val now = 1_767_225_600_000L
        CorrectionFeedback.score(0, 0, 0L, now) shouldBe 0.0
        CorrectionFeedback.score(0, 2, now, now) shouldBe -2.0
        CorrectionFeedback.score(2, 0, now, now) shouldBe 2.0
        val entry = CorrectionFeedback.Entry("meifa", "meida", 0, 3, 0L, now)
        CorrectionFeedback.score(entry, now) shouldBe -3.0
        entry.lastEventAt shouldBe now
        entry.accepted(now + 1).accepts shouldBe 1
        entry.rejected(now + 1).rejects shouldBe 4
    }

    test("读音对只从引擎协议头重算：没有头的行不学（宁可不学）") {
        CorrectionFeedback.pairOf(correction("meifa", "meida")) shouldBe pair("meifa", "meida")
        // 音节分隔符（空格 / 撇号）不参与比较。
        CorrectionFeedback.pairOf(correction("enen", "e ne en")) shouldBe pair("enen", "eneen")
        CorrectionFeedback.pairOf(correction("en'en", "e'ne'en")) shouldBe pair("enen", "eneen")
        // 句法通道也带协议头，同样能算出对。
        CorrectionFeedback.pairOf(sentence("wojuede", "wo jue de")) shouldBe pair("wojuede", "wojuede")
        // 没有协议头 / 协议头坏 → 不学。
        CorrectionFeedback.pairOf("") shouldBe null
        CorrectionFeedback.pairOf("ni hao") shouldBe null
        CorrectionFeedback.pairOf("\u2063local:repair|x|y") shouldBe null
        CorrectionFeedback.pairOf("\u2063local:correction|meifa") shouldBe null
    }

    // ---------------------------------------------------- 层内重排与隐藏

    test("层内重排：L1 内部按分数换位，L0 顺序一字不动") {
        val items = listOf(
            row("我", 0),
            row("恩呢", 1, correction("enni", "enne")), // 分数最低
            row("没发", 2),
            row("恩饿", 3, correction("eni", "ene")), // 分数最高
            row("没", 4),
        )
        val out = CandidateLayering.apply(
            items,
            scores(pair("enni", "enne") to 0.5, pair("eni", "ene") to 4.0),
        )
        // L0 三条仍在最前，且顺序与入参完全一致（0,2,4）。
        indexes(out).take(3) shouldContainExactly listOf(0, 2, 4)
        out.take(3).all { it.candidate.comment.isEmpty() } shouldBe true
        // L1 两条按分数从高到低：3（4.0）在 1（0.5）之前。
        indexes(out).drop(3) shouldContainExactly listOf(3, 1)
    }

    test("跨层不变：分数再高的纠错行也排不到任何 L0 行之前") {
        val items = listOf(
            row("也没打", 0, correction("womeifa", "yemeida")), // 分数极高
            row("我", 1),
            row("恩呢", 2, correction("enni", "enne")), // 分数极高
            row("没发", 3),
            row("没", 4),
        )
        val out = CandidateLayering.apply(
            items,
            scores(womeifa to 99.0, pair("enni", "enne") to 99.0),
        )
        texts(out).take(3) shouldContainExactly listOf("我", "没发", "没")
        out.map { it.layer } shouldContainExactly listOf(
            CandidateLayer.EXACT,
            CandidateLayer.EXACT,
            CandidateLayer.EXACT,
            CandidateLayer.LIGHT,
            CandidateLayer.HEAVY,
        )
        // 引擎原文顺序只在自己的层里生效。
        indexes(out) shouldContainExactly listOf(1, 3, 4, 2, 0)
    }

    test("新鲜负分：score <= -2 的纠错行不再显示，L0 一行不少") {
        val items = listOf(
            row("我", 0),
            row("也没打", 1, correction("meifa", "meida")), // -3 → 隐藏
            row("没发", 2),
            row("恩呢", 3, correction("enni", "enne")), // +1 → 保留
        )
        val out = CandidateLayering.apply(
            items,
            scores(meifa to -3.0, pair("enni", "enne") to 1.0),
        )
        texts(out) shouldContainExactly listOf("我", "没发", "恩呢")
        indexes(out) shouldContainExactly listOf(0, 2, 3)
    }

    test("隐藏的边界就是 -2：-2 藏、-1.9 留") {
        val hidden = CandidateLayering.apply(
            listOf(row("我", 0), row("也没打", 1, correction("meifa", "meida"))),
            scores(meifa to CorrectionFeedback.HIDE_SCORE),
        )
        indexes(hidden) shouldContainExactly listOf(0)
        val kept = CandidateLayering.apply(
            listOf(row("我", 0), row("也没打", 1, correction("meifa", "meida"))),
            scores(meifa to CorrectionFeedback.HIDE_SCORE + 0.1),
        )
        indexes(kept) shouldContainExactly listOf(0, 1)
    }

    test("引擎高亮行永不隐藏（否则会「看不见却被空格提交」）") {
        val items = listOf(
            row("我", 0),
            row("也没打", 1, correction("meifa", "meida")),
        )
        val out = CandidateLayering.apply(items, scores(meifa to -9.0), protectedIndex = 1)
        indexes(out) shouldContainExactly listOf(0, 1)
        // 不受保护时同一帧照常隐藏。
        CandidateLayering.apply(items, scores(meifa to -9.0), protectedIndex = 0)
            .let(::indexes) shouldContainExactly listOf(0)
    }

    test("整屏都是纠错行时不隐藏：候选栏不能变空，退回只重排") {
        val items = listOf(
            row("也没打", 0, correction("meifa", "meida")), // -9
            row("恩呢", 1, correction("enni", "enne")), // -2（也在阈值上）
        )
        // 两条都会被藏掉 → 退回「只重排、不隐藏」，按分数 -2 在 -9 之前。
        val out = CandidateLayering.apply(items, scores(meifa to -9.0, pair("enni", "enne") to -2.0))
        texts(out) shouldContainExactly listOf("恩呢", "也没打")
        // 只要还剩一条，就按阈值正常隐藏（候选栏没空，不需要兜底）。
        CandidateLayering.apply(items, scores(meifa to -9.0, pair("enni", "enne") to 0.5))
            .let(::texts) shouldContainExactly listOf("恩呢")
    }

    test("分数相同（含全都没学过）时保持引擎顺序：稳定性") {
        val items = listOf(
            row("我", 0),
            row("恩呢", 1, correction("enni", "enne")),
            row("没发", 2),
            row("恩饿", 3, correction("eni", "ene")),
        )
        // 两条都没学过 → 全是 0 → 顺序与入参一致。
        val untrained = CandidateLayering.apply(items, scores(pair("x", "y") to 1.0))
        indexes(untrained) shouldContainExactly listOf(0, 2, 1, 3)
        // 同分 → 仍是入参顺序（稳定排序，不是二次排序）。
        val tied = CandidateLayering.apply(
            items,
            scores(pair("enni", "enne") to 2.0, pair("eni", "ene") to 2.0),
        )
        indexes(tied) shouldContainExactly listOf(0, 2, 1, 3)
    }

    test("空快照等价于没有这个功能（行为逐项不变）") {
        val items = listOf(
            row("我", 0),
            row("也没打", 1, correction("meifa", "meida")),
            row("没发", 2),
        )
        texts(CandidateLayering.apply(items, CorrectionFeedbackScores.EMPTY)) shouldContainExactly
            texts(CandidateLayering.apply(items))
        // 全 L0 的快路径：空快照时原样返回入参（不复制列表）。
        val single = listOf(row("我", 0))
        CandidateLayering.apply(single, CorrectionFeedbackScores.EMPTY).shouldBeSameInstanceAs(single)
    }

    test("分数快照经过 CandidatePolicy：隐藏发生在综合显示策略之后仍然只动层内") {
        val items = listOf(
            row("我", 0),
            row("也没打", 1, correction("meifa", "meida")),
            row("没发", 2),
        )
        val applied = CandidatePolicy.apply(
            items,
            CandidatePolicy.Rules.NONE,
            CandidateGlyphs.EMPTY,
            highlightedIndex = -1,
            scores = scores(meifa to -3.0),
        )
        texts(applied) shouldContainExactly listOf("我", "没发")
    }

    // ------------------------------------------------------------ 存储

    fun tempDir(): File = Files.createTempDirectory("correction-feedback").toFile()

    test("TSV 往返：写→读→计数与时间一致") {
        val dir = tempDir()
        try {
            val store = CorrectionFeedbackStore(File(dir, CorrectionFeedbackRuntime.FILE_NAME))
            val rows = listOf(
                CorrectionFeedback.Entry("meifa", "meida", 2, 1, 1_767_225_600_000L, 1_767_311_999_999L),
                CorrectionFeedback.Entry("enni", "enne", 0, 3, 0L, 1_767_225_600_500L),
            )
            store.save(rows) shouldBe true
            store.load().sortedBy { it.input } shouldContainExactly rows.sortedBy { it.input }
        } finally {
            dir.deleteRecursively()
        }
    }

    test("脏行被忽略：缺列、多列、非数字、非法读音、计数越界只跳那一行") {
        val dir = tempDir()
        try {
            val file = File(dir, "correction-feedback.tsv")
            file.writeText(
                buildString {
                    append("# rime-liyu-correction-feedback 1\n")
                    append("meifa\tmeida\t2\t1\t1767225600000\t1767311999999\n") // 好行
                    append("broken\tline\twith\ttoo\tmany\tcolumns\there\n") // 多列
                    append("meifa\n") // 缺列
                    append("meifa\tmeida\tx\t1\t0\t0\n") // 计数不是数字
                    append("MeiFa\tmeida\t1\t0\t1\t0\n") // 大写读音不合法
                    append("meifa\tmeida\t-1\t0\t1\t0\n") // 负计数
                    append("meifa\tmeida\t0\t0\t1\t0\n") // 一次事件都没有
                    append("\n")
                },
                Charsets.UTF_8,
            )
            val loaded = CorrectionFeedbackStore(file).load()
            loaded.size shouldBe 1
            loaded[0] shouldBe CorrectionFeedback.Entry("meifa", "meida", 2, 1, 1_767_225_600_000L, 1_767_311_999_999L)
            // 文件没被删（只有整张表坏了才丢）。
            file.isFile shouldBe true
        } finally {
            dir.deleteRecursively()
        }
    }

    test("坏文件被丢弃：头不符或超大都不读，删掉重建，不抛异常") {
        val dir = tempDir()
        try {
            val badHeader = File(dir, "bad-header.tsv")
            badHeader.writeText("whatever\nmeifa\tmeida\t1\t0\t1\t0\n", Charsets.UTF_8)
            CorrectionFeedbackStore(badHeader).load() shouldBe emptyList()
            badHeader.isFile shouldBe false

            val oversize = File(dir, "oversize.tsv")
            val chunk = StringBuilder()
            chunk.append("# rime-liyu-correction-feedback 1\n")
            val filler = "a".repeat(200)
            while (chunk.length < 1_100_000) chunk.append("meifa\tmeida\t1\t0\t1\t0\t$filler\n")
            oversize.writeText(chunk.toString(), Charsets.UTF_8)
            CorrectionFeedbackStore(oversize).load() shouldBe emptyList()
            oversize.isFile shouldBe false
        } finally {
            dir.deleteRecursively()
        }
    }

    test("清空：文件删掉、再读为空") {
        val dir = tempDir()
        try {
            val file = File(dir, "correction-feedback.tsv")
            val store = CorrectionFeedbackStore(file)
            store.save(listOf(CorrectionFeedback.Entry("meifa", "meida", 1, 0, 5L, 0L))) shouldBe true
            store.clear() shouldBe true
            file.exists() shouldBe false
            store.load() shouldBe emptyList()
        } finally {
            dir.deleteRecursively()
        }
    }

    test("超限淘汰：只留最近有事件的 MAX_PAIRS 对，旧的先走") {
        val now = 1_767_225_600_000L
        val rows = (0 until CorrectionFeedback.MAX_PAIRS + 10).map { position ->
            CorrectionFeedback.Entry("in$position", "out$position", 1, 0, now + position, 0L)
        }
        val kept = CorrectionFeedback.prune(rows, CorrectionFeedback.MAX_PAIRS)
        kept.size shouldBe CorrectionFeedback.MAX_PAIRS
        // 最旧的 10 条被淘汰，最新的在里面。
        kept.none { it.input == "in0" } shouldBe true
        kept.any { it.input == "in${CorrectionFeedback.MAX_PAIRS + 9}" } shouldBe true
        CorrectionFeedback.prune(rows.take(3), CorrectionFeedback.MAX_PAIRS).size shouldBe 3
    }

    // ------------------------------------------------- 上屏归属（信号）

    test("一次上屏只记一次拒绝：同一提交里多个纠错行只各计一次") {
        var now = 1_000L
        val recorder = CorrectionFeedbackRecorder { now }
        val light = pair("enni", "enne")
        recorder.onFrame(
            "en'ni",
            listOf(
                CorrectionFeedbackRecorder.Row("恩呢", CandidateLayer.EXACT, null),
                CorrectionFeedbackRecorder.Row("恩饿", CandidateLayer.LIGHT, light),
                CorrectionFeedbackRecorder.Row("恩额", CandidateLayer.LIGHT, light), // 同一对的另一行
                CorrectionFeedbackRecorder.Row("嗯呢", CandidateLayer.HEAVY, pair("enni", "enni")),
            ),
        )
        val signal = recorder.onCommit("恩呢")
        signal shouldBe CorrectionFeedbackRecorder.Signal.Reject(
            listOf(light, pair("enni", "enni")),
        )
        // 帧被消费：连点 / 宿主重复回调不再放大。
        recorder.onCommit("恩呢") shouldBe CorrectionFeedbackRecorder.Signal.None
        recorder.hasFrame shouldBe false
    }

    test("接受：上屏纠错行就是接受那一对，且不重复计") {
        var now = 2_000L
        val recorder = CorrectionFeedbackRecorder { now }
        val light = pair("meifa", "meida")
        recorder.onFrame(
            "mei'fa",
            listOf(
                CorrectionFeedbackRecorder.Row("我", CandidateLayer.EXACT, null),
                CorrectionFeedbackRecorder.Row("也没打", CandidateLayer.LIGHT, light),
            ),
        )
        recorder.onCommit("也没打") shouldBe CorrectionFeedbackRecorder.Signal.Accept(light)
        recorder.onCommit("也没打") shouldBe CorrectionFeedbackRecorder.Signal.None
    }

    test("归属不明一律不记：帧里没有这一行、帧过期、空上屏") {
        var now = 1_000L
        val recorder = CorrectionFeedbackRecorder { now }
        recorder.onCommit("我") shouldBe CorrectionFeedbackRecorder.Signal.None
        recorder.onFrame(
            "mei'fa",
            listOf(
                CorrectionFeedbackRecorder.Row("我", CandidateLayer.EXACT, null),
                CorrectionFeedbackRecorder.Row("也没打", CandidateLayer.LIGHT, pair("meifa", "meida")),
            ),
        )
        // 上屏的是标点/英文/宿主改写：不是这一帧的行。
        recorder.onCommit("，") shouldBe CorrectionFeedbackRecorder.Signal.None
        recorder.hasFrame shouldBe true
        // 超时（> 2 分钟）后同样不记，并且现场作废。
        now += CorrectionFeedback.FRAME_MAX_AGE_MS + 1
        recorder.onCommit("我") shouldBe CorrectionFeedbackRecorder.Signal.None
        recorder.hasFrame shouldBe false
    }

    test("帧的替换规则：换输入整体替换，同输入的空帧不清现场") {
        val recorder = CorrectionFeedbackRecorder { 10L }
        val light = pair("meifa", "meida")
        recorder.onFrame("mei'fa", listOf(CorrectionFeedbackRecorder.Row("也没打", CandidateLayer.LIGHT, light)))
        // 同输入、没有纠错行的重发布（字装修好 / 已被隐藏）：保留现场。
        recorder.onFrame("meifa", emptyList())
        recorder.hasFrame shouldBe true
        // 换输入：旧现场作废（哪怕新帧没有纠错行）。
        recorder.onFrame("ni'hao", listOf(CorrectionFeedbackRecorder.Row("你好", CandidateLayer.EXACT, null)))
        recorder.onCommit("也没打") shouldBe CorrectionFeedbackRecorder.Signal.None
        // 空输入不建帧。
        recorder.reset()
        recorder.onFrame("", emptyList())
        recorder.hasFrame shouldBe false
    }

    test("闭环：被否掉两次的对，在下一帧里沉到同层最后并被隐藏") {
        val now = 1_767_225_600_000L
        val light = pair("meifa", "meida")
        val other = pair("enni", "enne")
        val rejected = CorrectionFeedback.Entry(light.input, light.corrected, 0, 2, 0L, now)
        val accepted = CorrectionFeedback.Entry(other.input, other.corrected, 1, 0, now, 0L)
        val snapshot = CorrectionFeedbackScores.of(listOf(rejected, accepted), now)
        snapshot.scoreOf(light) shouldBe -2.0
        snapshot.scoreOf(other) shouldBe 1.0

        val items = listOf(
            row("我", 0),
            row("恩呢", 1, correction("enni", "enne")),
            row("也没打", 2, correction("meifa", "meida")),
        )
        val out = CandidateLayering.apply(items, snapshot)
        // 被否掉的那条已隐藏（-2 正好在阈值上），L0 与另一条纠错行照常。
        texts(out) shouldContainExactly listOf("我", "恩呢")
    }
})
