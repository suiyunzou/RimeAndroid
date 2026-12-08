// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.ln

/**
 * 通用后续词的验收：表解析（缺文件/坏行/重复/乱序）、融合排序、槽位规则，以及
 * 真实资产的集成检查。
 *
 * 全部跑在 JVM 上：表正文直接给字符串，用户历史直接给 [GenericAssociationStore.UserEvidence]，
 * 不碰 Android 运行时、assets 或真实用户目录。
 */
class GenericAssociationStoreTest : FunSpec({

    fun table(gram: String?, curated: String? = null) = GenericAssociationTable.parse(
        gram?.toByteArray(Charsets.UTF_8),
        curated?.toByteArray(Charsets.UTF_8),
    )

    fun store(
        gram: String?,
        curated: String? = null,
        user: GenericAssociationStore.UserEvidence = GenericAssociationStore.UserEvidence.EMPTY,
    ) = GenericAssociationStore(
        table = { table(gram, curated) },
        userEvidence = { user },
    )

    fun pairs(vararg rows: Pair<String, Int>) = rows.toList()

    // ------------------------------------------------------------------ 解析 --

    test("解析表头与数据行：lookup 按 count 归一化排序") {
        val t = table(
            """
            context	next	count
            今天	下午	4
            今天	晚上	2
            明天	早上	3
            """.trimIndent(),
        )
        t.isEmpty shouldBe false
        t.contextCount shouldBe 2
        val rows = t.lookup("今天")
        rows.map { it.text } shouldContainExactly listOf("下午", "晚上")
        rows[0].score shouldBe 1.0
        rows[1].score shouldBe (ln(3.0) / ln(5.0) plusOrMinus 1e-9)
        t.lookup("明天").map { it.text } shouldContainExactly listOf("早上")
        t.lookup("昨天").shouldBeEmpty()
        t.lookup("").shouldBeEmpty()
    }

    test("没有表头也能读；坏行逐条跳过") {
        val t = table(
            "今天\t下午\t2\n" +
                "只有一列\n" +
                "今天\t晚上\tabc\n" +
                "今天\t早上\t0\n" +
                "今天\t\t3\n" +
                "今天\t中午\t2\textra\n" +
                "今天\t傍晚\t3\n",
        )
        t.lookup("今天").map { it.text } shouldContainExactly listOf("傍晚", "下午")
    }

    test("gram 缺失时只剩精选表；curated 缺失时只有 gram") {
        val curated = "context\tnext\tweight\tsource\n今天\t下雨\t90\tmanual\n"
        table(null, curated).lookup("今天").single().let {
            it.text shouldBe "下雨"
            it.score shouldBe (0.9 plusOrMinus 1e-9)
        }
        table("今天\t下午\t2\n", null).lookup("今天").single().text shouldBe "下午"
        table(null, null).isEmpty shouldBe true
        table("", "").isEmpty shouldBe true
    }

    test("精选表：weight 超过 100 截到 1.0，与 gram 同词取高分") {
        val curated = "context\tnext\tweight\n今天\t下午\t260\n今天\t下雨\t40\n"
        val t = table("今天\t下午\t2\n今天\t晚上\t2\n", curated)
        val rows = t.lookup("今天").associate { it.text to it.score }
        rows.getValue("下午") shouldBe (1.0 plusOrMinus 1e-9)
        rows.getValue("下雨") shouldBe (0.4 plusOrMinus 1e-9)
        t.lookup("今天").first().text shouldBe "下午"
    }

    test("同一 context 内重复的 next 取高分那份，不重复出行") {
        val t = table("今天\t下午\t2\n今天\t下午\t5\n")
        val rows = t.lookup("今天")
        rows.size shouldBe 1
        rows.single().score shouldBe 1.0
    }

    test("文件不是按 context 升序时整张表作废（宁可不出联想，也不给错的）") {
        val t = table("明天\t早上\t2\n今天\t下午\t2\n")
        t.isEmpty shouldBe true
        t.lookup("今天").shouldBeEmpty()
        t.lookup("明天").shouldBeEmpty()
    }

    test("只有表头或只有注释时是空表") {
        table("context\tnext\tcount\n").isEmpty shouldBe true
        table("# 注释\n").isEmpty shouldBe true
    }

    // ------------------------------------------------------------------ 打分 --

    test("用户历史权重 warm 从 0 到 1") {
        GenericAssociationStore.warmLevel(0) shouldBe 0.0
        GenericAssociationStore.warmLevel(-3) shouldBe 0.0
        GenericAssociationStore.warmLevel(1) shouldBe (ln(2.0) / ln(201.0) plusOrMinus 1e-9)
        GenericAssociationStore.warmLevel(GenericAssociationStore.WARM_FULL_PAIRS) shouldBe 1.0
        GenericAssociationStore.warmLevel(10_000) shouldBe 1.0
        (GenericAssociationStore.warmLevel(5) < GenericAssociationStore.warmLevel(50)) shouldBe true
    }

    test("同源归一化：count 等于上限时为 1，0 次为 0") {
        GenericAssociationStore.normalize(1, 1) shouldBe 1.0
        GenericAssociationStore.normalize(1, 3) shouldBe (0.5 plusOrMinus 1e-9)
        GenericAssociationStore.normalize(0, 10) shouldBe 0.0
        GenericAssociationStore.normalize(3, 0) shouldBe 0.0
    }

    test("融合：没有历史时就是通用源分数；两路都给出时有 0.15 的加成") {
        GenericAssociationStore.fuse(warm = 0.0, userScore = 0.0, genericScore = 0.6, agree = false) shouldBe
            (0.6 plusOrMinus 1e-9)
        val agreed = GenericAssociationStore.fuse(warm = 0.0, userScore = 0.4, genericScore = 0.6, agree = true)
        agreed shouldBe (0.6 + GenericAssociationStore.AGREE_BONUS plusOrMinus 1e-9)
        val solo = GenericAssociationStore.fuse(warm = 0.0, userScore = 0.4, genericScore = 0.6, agree = false)
        (agreed > solo) shouldBe true
    }

    // -------------------------------------------------------------- 融合排序 --

    test("冷启动：历史为空时按通用源排序") {
        val s = store(
            """
            context	next	count
            今天	这一	6
            今天	下午	4
            今天	我们	2
            """.trimIndent(),
        )
        val out = s.suggestions("今天")
        out.map { it.text } shouldContainExactly listOf("这一", "下午", "我们")
        out.forEach { it.fromUserHistory shouldBe false }
    }

    test("上下文不匹配：通用表没有、历史也没有时返回空") {
        store("今天\t下午\t2\n").suggestions("明天").shouldBeEmpty()
        store("今天\t下午\t2\n").suggestions("").shouldBeEmpty()
        store("今天\t下午\t2\n").suggestions("今天", limit = 0).shouldBeEmpty()
    }

    test("历史够硬（count>=2 且 warm*u>=1.5*g）时用户历史排到通用源前面") {
        // 全表上限 50，今天 最好的那条 g=ln11/ln51≈0.61；历史 2 次、上限 2 -> u=1、
        // warm=1，于是 1*1 >= 1.5*0.61，历史可以挤掉通用源。
        val s = store(
            """
            context	next	count
            今天	下午	10
            明天	早上	50
            """.trimIndent(),
            user = GenericAssociationStore.UserEvidence(
                pairs = pairs("天气" to 2),
                maxCount = 2,
                pairCount = 300,
            ),
        )
        val out = s.suggestions("今天")
        out.first().text shouldBe "天气"
        out.first().fromUserHistory shouldBe true
        out.map { it.text } shouldContain "下午"
    }

    test("历史只有一次性共现时排在通用源之后，但仍保留在候选里") {
        val s = store(
            """
            context	next	count
            今天	下午	10
            明天	早上	50
            """.trimIndent(),
            user = GenericAssociationStore.UserEvidence(
                pairs = pairs("天气" to 1),
                maxCount = 1,
                pairCount = 300,
            ),
        )
        val out = s.suggestions("今天")
        out.map { it.text } shouldContainExactly listOf("下午", "天气")
        out.first().fromUserHistory shouldBe false
        out.last().fromUserHistory shouldBe true
    }

    test("槽位规则：warm<1 时三条历史都在前面，最后一条让给通用源") {
        // 表上限 20000 让通用源只有 0.11；warm≈0.19、u=1 时三条历史都满足挤位条件，
        // 但历史还没满格，「至少一条通用源」生效，最后一条被换掉。
        val s = store(
            """
            context	next	count
            今天	下午	2
            明天	早上	20000
            """.trimIndent(),
            user = GenericAssociationStore.UserEvidence(
                pairs = pairs("A" to 2, "B" to 2, "C" to 2),
                maxCount = 2,
                pairCount = 2,
            ),
        )
        val out = s.suggestions("今天")
        out.size shouldBe GenericAssociationStore.MAX_SUGGESTIONS
        out.map { it.text } shouldContainExactly listOf("A", "B", "下午")
        out.count { !it.fromUserHistory } shouldBe 1
    }

    test("槽位规则：warm=1（两百对以上）后历史可以占满三条") {
        val s = store(
            """
            context	next	count
            今天	下午	2
            明天	早上	20000
            """.trimIndent(),
            user = GenericAssociationStore.UserEvidence(
                pairs = pairs("A" to 2, "B" to 2, "C" to 2),
                maxCount = 2,
                pairCount = 300,
            ),
        )
        val out = s.suggestions("今天")
        out.map { it.text } shouldContainExactly listOf("A", "B", "C")
        out.forEach { it.fromUserHistory shouldBe true }
    }

    test("槽位规则：历史还没满格时，一次性共现的候选排在通用源之后") {
        // warm = ln(3)/ln(201) ≈ 0.19，三条历史都只有一次性证据。
        val s = store(
            """
            context	next	count
            今天	下午	10
            今天	晚上	8
            明天	早上	50
            """.trimIndent(),
            user = GenericAssociationStore.UserEvidence(
                pairs = pairs("A" to 1, "B" to 1, "C" to 1),
                maxCount = 1,
                pairCount = 2,
            ),
        )
        val out = s.suggestions("今天")
        out.size shouldBe 3
        out.any { !it.fromUserHistory } shouldBe true
        out.first().text shouldBe "下午"
    }

    test("通用表为空时整条逻辑退化为纯用户历史，不额外插入内容") {
        val s = store(
            null,
            user = GenericAssociationStore.UserEvidence(
                pairs = pairs("天气" to 3, "小雨" to 2),
                maxCount = 3,
                pairCount = 5,
            ),
        )
        val out = s.suggestions("今天")
        out.map { it.text } shouldContainExactly listOf("天气", "小雨")
        out.forEach { it.fromUserHistory shouldBe true }
    }

    test("两路都给出同一个词时只出一行，标记为来自用户历史并拿到加成") {
        val s = store(
            "今天\t下午\t10\n",
            user = GenericAssociationStore.UserEvidence(
                pairs = pairs("下午" to 3),
                maxCount = 3,
                pairCount = 300,
            ),
        )
        val out = s.suggestions("今天")
        out.size shouldBe 1
        out.single().text shouldBe "下午"
        out.single().fromUserHistory shouldBe true
        out.single().score shouldBe (GenericAssociationStore.fuse(1.0, 1.0, 1.0, true) plusOrMinus 1e-9)
    }

    test("候选不会等于上下文自己；最多给三条") {
        val s = store(
            """
            context	next	count
            今天	今天	9
            今天	A	8
            今天	B	7
            今天	C	6
            今天	D	5
            """.trimIndent(),
        )
        val out = s.suggestions("今天")
        out.size shouldBe GenericAssociationStore.MAX_SUGGESTIONS
        out.map { it.text } shouldNotContain "今天"
        out.map { it.text } shouldContainExactly listOf("A", "B", "C")
    }

    test("limit 生效：要几条给几条") {
        val s = store("今天\tA\t3\n今天\tB\t2\n今天\tC\t2\n")
        s.suggestions("今天", limit = 1).size shouldBe 1
        s.suggestions("今天", limit = 2).size shouldBe 2
        s.suggestions("今天", limit = 9).size shouldBe 3
    }

    // -------------------------------------------------------------- 加载器 --

    test("加载器：资产读成功后一次性装表并回调一次") {
        val latch = CountDownLatch(1)
        val source = object : GenericAssociationSource {
            override fun readGramPairs(): ByteArray = "今天\t下午\t2\n".toByteArray()
            override fun readCuratedPairs(): ByteArray? = null
        }
        val loader = GenericAssociationLoader(source)
        loader.current().isEmpty shouldBe true
        loader.ensureLoaded { latch.countDown() }
        latch.await(5, TimeUnit.SECONDS) shouldBe true
        loader.isFinished shouldBe true
        loader.current().lookup("今天").single().text shouldBe "下午"
        // 装好之后再登记回调不会执行（没有第二次「加载完成」）。
        val again = CountDownLatch(1)
        loader.ensureLoaded { again.countDown() }
        again.await(200, TimeUnit.MILLISECONDS) shouldBe false
    }

    test("加载器：资产读取抛异常时保持空表且不回调") {
        val never = CountDownLatch(1)
        val source = object : GenericAssociationSource {
            override fun readGramPairs(): ByteArray? = throw IllegalStateException("boom")
            override fun readCuratedPairs(): ByteArray? = null
        }
        val loader = GenericAssociationLoader(source)
        loader.ensureLoaded { never.countDown() }
        // 等加载线程结束（轮询 isFinished，避免依赖回调）。
        val deadline = System.currentTimeMillis() + 5_000
        while (!loader.isFinished && System.currentTimeMillis() < deadline) Thread.sleep(5)
        loader.isFinished shouldBe true
        loader.current().isEmpty shouldBe true
        never.await(100, TimeUnit.MILLISECONDS) shouldBe false
        // 失败原因不再被静默吞掉。
        loader.loadFailure shouldBe "boom"
        (loader.loadElapsedMs >= 0L) shouldBe true
    }

    test("加载器：awaitReady 有界等待并在完成后给出耗时") {
        val source = object : GenericAssociationSource {
            override fun readGramPairs(): ByteArray = "今天\t下午\t2\n".toByteArray()
            override fun readCuratedPairs(): ByteArray? = null
        }
        val loader = GenericAssociationLoader(source)
        loader.ensureLoaded()
        loader.awaitReady(5_000) shouldBe true
        loader.isFinished shouldBe true
        loader.loadFailure shouldBe null
        (loader.loadElapsedMs >= 0L) shouldBe true
        loader.current().lookup("今天").single().text shouldBe "下午"
    }

    // -------------------------------------------------------------- 来源分档 --

    test("分档：挖掘数据够硬时精选只补空位，不参与前三条竞争") {
        // 乙 的 1000 把全表上限抬到 1000：甲 最好的 gram 分是 ln501/ln1001≈0.90，
        // 超过 0.5 的置信阈值；精选的 C 有 0.9 分也只能排在 A/B 之后。
        val s = store(
            """
            context	next	count
            丙	Z	1000
            甲	A	500
            甲	B	10
            """.trimIndent(),
            curated = "context\tnext\tweight\tsource\n甲\tC\t90\tcurated\n",
        )
        val out = s.suggestions("甲")
        out.map { it.text } shouldContainExactly listOf("A", "B", "C")
        out[0].fromGram shouldBe true
        out[1].fromGram shouldBe true
        out[2].fromGram shouldBe false
    }

    test("分档：挖掘数据不够硬（低于阈值）时精选进主档") {
        // 甲 最好的 gram 分只有 ln4/ln1001≈0.20，低于 0.5：精选的 C 排第一。
        val s = store(
            """
            context	next	count
            丙	Z	1000
            甲	A	3
            """.trimIndent(),
            curated = "context\tnext\tweight\tsource\n甲\tC\t90\tcurated\n",
        )
        s.suggestions("甲").map { it.text } shouldContainExactly listOf("C", "A")
    }

    test("分档：挖掘档内同分时，精选也给出过的词先排（tie-break）") {
        val s = store(
            """
            context	next	count
            丙	Z	1000
            甲	A	50
            甲	B	50
            """.trimIndent(),
            curated = "context\tnext\tweight\tsource\n甲\tB\t100\tcurated\n",
        )
        s.suggestions("甲").map { it.text } shouldContainExactly listOf("B", "A")
    }

    test("分档：两表同词时挖掘档用挖掘分，不被精选抬高") {
        // 甲 A 的精选 100 分比挖掘分高，但挖掘档说了算时仍按挖掘分排序。
        val s = store(
            """
            context	next	count
            丙	Z	1000
            甲	A	50
            甲	B	60
            """.trimIndent(),
            curated = "context\tnext\tweight\tsource\n甲\tA\t100\tcurated\n",
        )
        s.suggestions("甲").map { it.text } shouldContainExactly listOf("B", "A")
    }

    test("分档：阈值是 0.5") {
        GenericAssociationStore.GRAM_CONFIDENT_SCORE shouldBe 0.5
    }

    test("撞车：两表点名同一个第一名时按分数混合，精选补第 2、3 位") {
        // 甲 A 的挖掘分 ln61/ln1001≈0.60 超过阈值，但精选也把 A 排第一（100 分 =
        // 1.0 = 全表最高），于是两路对「先接什么」没有分歧：混合后 精选 B(0.9)
        // 排在挖掘 C(0.2) 之前。旧的分档会把 C 顶上去（A/C/B）。
        val s = store(
            """
            context	next	count
            丙	Z	1000
            甲	A	60
            甲	C	20
            """.trimIndent(),
            curated = "context\tnext\tweight\tsource\n甲\tA\t100\tcurated\n甲\tB\t90\tcurated\n",
        )
        s.suggestions("甲").map { it.text } shouldContainExactly listOf("A", "B", "C")
    }

    // -------------------------------------------------------------- 碎片过滤 --

    test("碎片判定：子句尾巴与定语片段是真，虚字开头的实词是假") {
        listOf("都不", "样的", "是不", "也没", "都能", "都是", "一大", "一上", "一个的", "就是")
            .forEach { GenericAssociationStore.isFragment(it) shouldBe true }
        listOf(
            "一个", "一下", "一样", "一起", "一直", "一些", "一定", "一边", "一会",
            "地方", "觉得", "过去", "了解", "着急", "可以", "没有", "会议", "得到",
            "目的", "真的", "的话", "很好", "关于",
        ).forEach { GenericAssociationStore.isFragment(it) shouldBe false }
    }

    test("碎片行不进候选，但整条上下文只有碎片时仍然给出来") {
        // 都不/也没 都是子句尾巴；整条上下文只剩它们时不清空（宁可给一条不理想
        // 的，也不要凭空少一条联想）。
        val onlyFragments = store("甲\t都不\t9\n甲\t也没\t8\n")
        onlyFragments.suggestions("甲").map { it.text } shouldContainExactly listOf("都不", "也没")

        val mixed = store("乙\t时候\t9\n乙\t都不\t8\n乙\t意思\t7\n")
        mixed.suggestions("乙").map { it.text } shouldContainExactly listOf("时候", "意思")
    }

    // -------------------------------------------------------- 真实资产集成 --

    test("真实资产：契约成立（表头、升序、行数、count>=2）") {
        val file = associationAsset() ?: return@test
        val bytes = file.readBytes()
        val text = String(bytes, Charsets.UTF_8)
        val lines = text.split('\n').filter { it.isNotEmpty() }
        lines.first() shouldBe "context\tnext\tcount"
        var previous = ""
        var contexts = 0
        for (index in 1 until lines.size) {
            val parts = lines[index].split('\t')
            parts.size shouldBe 3
            val context = parts[0]
            if (context != previous) {
                (context > previous) shouldBe true
                contexts++
                previous = context
            }
            parts[1].length.let { (it == 2 || it == 3) shouldBe true }
            parts[2].all { it in '0'..'9' } shouldBe true
            (parts[2].toInt() >= 2) shouldBe true
            (parts[1].none { it == ' ' || it == '\t' }) shouldBe true
        }
        contexts shouldBe GenericAssociationTable.parse(bytes, null).contextCount
        GenericAssociationTable.parse(bytes, null).gramRowCount shouldBe lines.size - 1
        (bytes.size < 3 * 1024 * 1024) shouldBe true
    }

    test("真实资产：今天 在挖掘表里不够硬，走精选（天气/晚上/下午）") {
        val file = associationAsset() ?: return@test
        val curated = associationCuratedAsset()?.readBytes()
        val table = GenericAssociationTable.parse(file.readBytes(), curated)
        // 今天 最好的一条 gram 覆盖度只有 38（归一化 0.43 < 0.5），表里多是「今天这一」
        // 这类片段；这个上下文交给精选表更自然。
        val rows = table.lookup("今天").map { it.text }
        rows.take(3) shouldContainExactly listOf("天气", "晚上", "下午")
        rows shouldContain "这一"
    }

    test("真实资产：中国 的前三条回到挖掘表高频共现") {
        val file = associationAsset() ?: return@test
        val curated = associationCuratedAsset()?.readBytes()
        val table = GenericAssociationTable.parse(file.readBytes(), curated)
        val store = GenericAssociationStore(
            table = { table },
            userEvidence = { GenericAssociationStore.UserEvidence.EMPTY },
        )
        val rows = store.suggestions("中国").map { it.text }
        // 经济/文化/历史 精选分更高，但它们在挖掘档里只能排到 第一/移动/联通 之后。
        rows shouldContainExactly listOf("第一", "移动", "联通")
        // 精选行不会消失，只是进不了前三条：它排在全部挖掘行之后。
        val tail = store.suggestions("中国", limit = 8).map { it.text }
        tail shouldContain "经济"
        (tail.indexOf("经济") > tail.indexOf("联通")) shouldBe true
        (tail.indexOf("经济") > tail.indexOf("银行")) shouldBe true
    }

    test("真实资产：可以 的前三条是 选择/直接/使用") {
        val file = associationAsset() ?: return@test
        val curated = associationCuratedAsset()?.readBytes()
        val table = GenericAssociationTable.parse(file.readBytes(), curated)
        val store = GenericAssociationStore(
            table = { table },
            userEvidence = { GenericAssociationStore.UserEvidence.EMPTY },
        )
        store.suggestions("可以").map { it.text } shouldContainExactly listOf("选择", "直接", "使用")
    }

    test("真实资产：什么/这个/知道 的前三条不含子句碎片") {
        val file = associationAsset() ?: return@test
        val curated = associationCuratedAsset()?.readBytes()
        val table = GenericAssociationTable.parse(file.readBytes(), curated)
        val store = GenericAssociationStore(
            table = { table },
            userEvidence = { GenericAssociationStore.UserEvidence.EMPTY },
        )
        val suggestions = mapOf(
            "什么" to store.suggestions("什么").map { it.text },
            "这个" to store.suggestions("这个").map { it.text },
            "知道" to store.suggestions("知道").map { it.text },
        )
        // 碎片（`都不`/`样的`/`是不`）是句子成分，不是能独立成词的后续词。
        listOf("都不", "样的", "是不", "也不", "都能", "是不是").forEach { fragment ->
            GenericAssociationStore.isFragment(fragment) shouldBe true
            suggestions.values.forEach { texts -> texts shouldNotContain fragment }
        }
        // 两表对第一名没有分歧时混合排序：挖掘表的第一名不动，精选补第 2、3 位。
        suggestions.getValue("什么") shouldContainExactly listOf("时候", "意思", "问题")
        suggestions.getValue("这个") shouldContainExactly listOf("问题", "时候", "地方")
        suggestions.getValue("知道") shouldContainExactly listOf("怎么", "答案", "原因")
    }

    test("真实资产：碎片过滤器不会误杀 一个/一起/一下/一样") {
        val file = associationAsset() ?: return@test
        listOf("一个", "一起", "一下", "一样").forEach {
            GenericAssociationStore.isFragment(it) shouldBe false
        }
        val table = GenericAssociationTable.parse(file.readBytes(), associationCuratedAsset()?.readBytes())
        // 这几个词都以 `next` 身份留在表里，生成侧与运行时都没有把它们当成一X片段。
        table.lookup("有").map { it.text } shouldContain "一个"
        table.lookup("我们").map { it.text } shouldContain "一起"
        table.lookup("请问").map { it.text } shouldContain "一下"
        table.lookup("和你").map { it.text } shouldContain "一样"
    }

    test("真实资产：下午 仍含 三点（精选进主档）") {
        val file = associationAsset() ?: return@test
        val curated = associationCuratedAsset()?.readBytes()
        val table = GenericAssociationTable.parse(file.readBytes(), curated)
        val store = GenericAssociationStore(
            table = { table },
            userEvidence = { GenericAssociationStore.UserEvidence.EMPTY },
        )
        store.suggestions("下午").map { it.text }.first() shouldBe "三点"
        store.suggestions("下午").map { it.text } shouldContain "开会"
    }

    test("真实资产：我爱/你好 没有够硬的挖掘数据，用精选补充") {
        val file = associationAsset() ?: return@test
        val curated = associationCuratedAsset() ?: return@test
        val table = GenericAssociationTable.parse(file.readBytes(), curated.readBytes())
        val iLove = table.lookup("我爱").map { it.text }
        iLove shouldContain "我家"
        iLove.take(3) shouldContainExactly listOf("我家", "北京", "我的")
        table.lookup("你好").map { it.text } shouldContain "朋友"
        table.lookup("你好").map { it.text } shouldContain "请问"
    }

    test("真实资产：只有挖掘表时 今天 的前三条是 这一/我们/下午") {
        val file = associationAsset() ?: return@test
        val table = GenericAssociationTable.parse(file.readBytes(), null)
        val rows = table.lookup("今天").map { it.text }
        rows.take(3) shouldContainExactly listOf("这一", "我们", "下午")
        rows shouldContain "晚上"
        rows shouldContain "早上"
    }

    test("真实资产：常驻内存与查表延迟都在预算内") {
        val file = associationAsset() ?: return@test
        val readStartedAt = System.nanoTime()
        val bytes = file.readBytes()
        val readMs = (System.nanoTime() - readStartedAt) / 1_000_000.0
        val parseStartedAt = System.nanoTime()
        val table = GenericAssociationTable.parse(bytes, null)
        val parseMs = (System.nanoTime() - parseStartedAt) / 1_000_000.0
        // 表正文按 UTF-8 原始字节常驻，外加每上下文 4 B 偏移：3 MB 的表约 3.2 MB。
        (table.byteSize < 8 * 1024 * 1024) shouldBe true
        val contexts = listOf("今天", "我们", "中国", "但是", "可以", "没有", "现在", "什么", "为什么", "不是")
        // 预热一次，再计时 2000 次二分查找；只做一个宽松上界，避免 CI 抖动误报。
        contexts.forEach { table.lookup(it) }
        val startedAt = System.nanoTime()
        var hits = 0
        repeat(2000) { index -> if (table.lookup(contexts[index % contexts.size]).isNotEmpty()) hits++ }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000.0
        println(
            "association: byteSize=%d contextCount=%d read=%.1f ms parse=%.1f ms 2000 lookups=%.1f ms".format(
                table.byteSize, table.contextCount, readMs, parseMs, elapsedMs,
            ),
        )
        (hits > 1500) shouldBe true
        (elapsedMs < 5_000.0) shouldBe true
    }

    test("真实资产 + 空历史：直接给出通用后续词（冷启动可用）") {
        val file = associationAsset() ?: return@test
        val table = GenericAssociationTable.parse(file.readBytes(), null)
        val s = GenericAssociationStore(
            table = { table },
            userEvidence = { GenericAssociationStore.UserEvidence.EMPTY },
        )
        s.suggestions("中国").map { it.text } shouldContain "移动"
        s.suggestions("我们").map { it.text } shouldContain "一起"
    }
})

/**
 * 仓库内真实资产；Gradle 单测的工作目录是模块目录，同时兼容仓库根目录。
 * 资产缺失（例如只 checkout 了部分路径）时返回 `null`，集成用例自行跳过。
 */
private fun associationAsset(): File? = listOf(
    "src/main/assets/association/gram-pairs.tsv",
    "app/src/main/assets/association/gram-pairs.tsv",
).map(::File).firstOrNull { it.isFile }

/** 精选表的同款定位；集成用例缺它时跳过。 */
private fun associationCuratedAsset(): File? = listOf(
    "src/main/assets/association/curated-pairs.tsv",
    "app/src/main/assets/association/curated-pairs.tsv",
).map(::File).firstOrNull { it.isFile }
