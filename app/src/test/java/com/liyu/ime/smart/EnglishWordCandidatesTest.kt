// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.io.File

/**
 * 中文模式英文词候选的验收：整串英文词、前缀补全、中英混排、大小写归一，以及
 * 随包索引资产与词典的一致性。
 *
 * 全部跑在 JVM 上：索引正文直接给字符串，组合缓存直接构造，不碰 Android 运行时。
 */
class EnglishWordCandidatesTest : FunSpec({

    fun indexOf(vararg rows: String): EnglishWordIndex = EnglishWordIndex.parse(rows.asSequence())

    /** 与随包资产同形的四行：文字、小写键、词频。 */
    val sample = indexOf(
        "# 注释行没有制表符，解析时跳过",
        "ChatGPT\tchatgpt\t16",
        "GitHub\tgithub\t7",
        "GitHub Actions\tgithubactions\t6",
        "iPhone\tiphone\t1",
        "MacBook\tmacbook\t3",
        "MacBook Air\tmacbookair\t2",
        "work\twork\t9",
        "Wi-Fi\twifi\t4",
        "'tis\ttis\t3",
    )

    fun frame(key: String, chinese: String) = MixedCompositionFrames.Frame(key, chinese)

    test("输入归一：空格与撇号是音节分隔，软光标提示要剔掉") {
        EnglishWordCandidates.keyOf("wo de i phone") shouldBe "wodeiphone"
        EnglishWordCandidates.keyOf("cha't g p t\u2038") shouldBe "chatgpt"
        EnglishWordCandidates.keyOf("MacBook") shouldBe "macbook"
    }

    test("输入归一：汉字、数字、标点、空串都不是纯字母键") {
        listOf("", null, "我", "wo1", "wo,", "wo-de").forEach {
            EnglishWordCandidates.keyOf(it).shouldBeNull()
        }
    }

    test("英文查找键：不成拼音的 ASCII 串才成立") {
        listOf("chatgpt", "chatg", "github", "iphone", "macbook", "wodeiphone")
            .forEach { EnglishWordCandidates.isEnglishLookupKey(it) shouldBe true }
    }

    test("英文查找键：能整串切成拼音的输入一律不出英文候选") {
        // 这几个都是合法拼音串；`you` 同时是英文词，但候选顺序必须以拼音为准。
        listOf("you", "nihao", "zhongguo", "shanghai", "xian", "wode")
            .forEach { EnglishWordCandidates.isEnglishLookupKey(it) shouldBe false }
    }

    test("英文查找键：长度边界与非法字符") {
        EnglishWordCandidates.isEnglishLookupKey("ab") shouldBe false
        EnglishWordCandidates.isEnglishLookupKey("abc") shouldBe true
        EnglishWordCandidates.isEnglishLookupKey("chatgpt1") shouldBe false
        EnglishWordCandidates.isEnglishLookupKey("a".repeat(EnglishWordIndex.MAX_KEY_LENGTH + 1)) shouldBe false
    }

    test("索引解析：跳过注释/坏行，只留带大小写或空格的词条") {
        sample.size shouldBe 7
        sample.canonical("chatgpt") shouldBe "ChatGPT"
        sample.canonical("iphone") shouldBe "iPhone"
        // 全小写普通词与以标点开头的词条不收。
        sample.canonical("work").shouldBeNull()
        sample.canonical("tis").shouldBeNull()
    }

    test("索引解析：同一键取词频最高的规范写法") {
        val index = indexOf("Github\tgithub\t1", "GitHub\tgithub\t7")
        index.canonical("github") shouldBe "GitHub"
    }

    test("索引前缀：按词频降序，不含键本身") {
        sample.withPrefix("macbook", 2) shouldContainExactly listOf("MacBook Air")
        sample.withPrefix("github", 2) shouldContainExactly listOf("GitHub Actions")
        sample.withPrefix("zzz", 2).shouldBeEmpty()
    }

    test("整串候选：精确命中只有一条") {
        EnglishWordCandidates.wholeRows("chatgpt", sample) shouldBe
            listOf(EnglishWordCandidates.Suggestion("ChatGPT", EnglishWordCandidates.Kind.WORD))
    }

    test("整串候选：前缀补全补足词条") {
        val rows = EnglishWordCandidates.wholeRows("chatg", sample)
        rows shouldBe listOf(EnglishWordCandidates.Suggestion("ChatGPT", EnglishWordCandidates.Kind.COMPLETION))
    }

    test("整串候选：拼音串与太短的串没有候选") {
        EnglishWordCandidates.wholeRows("you", sample).shouldBeEmpty()
        EnglishWordCandidates.wholeRows("ni", sample).shouldBeEmpty()
    }

    test("混排候选：缓存里的首选中文 + 尾部英文词") {
        val frames = listOf(frame("wode", "我的"), frame("wodei", "我得"))
        EnglishWordCandidates.mixedRows("wodeiphone", frames, sample) shouldBe
            listOf(EnglishWordCandidates.Suggestion("我的iPhone", EnglishWordCandidates.Kind.MIXED))
    }

    test("混排候选：英文后缀越长越优先（等价于最短中文前缀）") {
        // 两个切法都成立时（`wode` + `iphone` 与 `wodei` + `phone`），尾部长的那条先出。
        val tie = indexOf("iPhone\tiphone\t1", "Phone\tphone\t2")
        val frames = listOf(frame("wodei", "我得"), frame("wode", "我的"))
        EnglishWordCandidates.mixedRows("wodeiphone", frames, tie)
            .map { it.text } shouldContainExactly listOf("我的iPhone", "我得Phone")
    }

    test("混排候选：中文前缀必须纯汉字、尾部必须是完整英文词") {
        EnglishWordCandidates.mixedRows("wodeiphone", listOf(frame("wode", "我的a")), sample).shouldBeEmpty()
        EnglishWordCandidates.mixedRows("wodeiph", listOf(frame("wode", "我的")), sample).shouldBeEmpty()
    }

    test("混排候选：不认识的英文尾部不拼候选") {
        EnglishWordCandidates.mixedRows("wodechardata", listOf(frame("wode", "我的")), sample).shouldBeEmpty()
    }

    test("整串命中时不再给混排候选") {
        val frames = listOf(frame("wode", "我的"))
        val rows = EnglishWordCandidates.suggestions("chatgpt", frames, sample)
        rows.map { it.text } shouldContainExactly listOf("ChatGPT")
        rows.map { it.text } shouldNotContain "我的ChatGPT"
    }

    test("含大写字母的组合不插候选（大写混排由原生通道负责）") {
        // `ChatGPT` 归一后就是 `chatgpt`，本来能整串命中；含大写时让位给原生通道。
        EnglishWordCandidates.suggestions("ChatGPT", emptyList(), sample).shouldBeEmpty()
        EnglishWordCandidates.suggestions("woDeiPhone", emptyList(), sample).shouldBeEmpty()
    }

    test("大小写归一：候选里的英文段换成词典型写法") {
        EnglishWordCandidates.canonicalSubstitute("我给买MACBOOK", sample) shouldBe "我给买MacBook"
        EnglishWordCandidates.canonicalSubstitute("我给买Macbook", sample) shouldBe "我给买MacBook"
        EnglishWordCandidates.canonicalSubstitute("我买了IPHONE", sample) shouldBe "我买了iPhone"
        EnglishWordCandidates.canonicalSubstitute("GITHUB仓库", sample) shouldBe "GitHub仓库"
    }

    test("大小写归一：本来就对、没有英文段、或含多词词条时不动") {
        EnglishWordCandidates.canonicalSubstitute("我给买MacBook", sample).shouldBeNull()
        EnglishWordCandidates.canonicalSubstitute("我买了手机", sample).shouldBeNull()
        EnglishWordCandidates.canonicalSubstitute("我觉得还可以", sample).shouldBeNull()
        // `GitHubActions` 的规范写法带空格，不能直接塞进句子中间。
        EnglishWordCandidates.canonicalSubstitute("我给买GITHUBACTIONS", sample).shouldBeNull()
        // 短段（<3）与非 ASCII 混排不动。
        EnglishWordCandidates.canonicalSubstitute("Wi-Fi", sample).shouldBeNull()
    }

    test("组合缓存：只保留当前输入的前缀帧，且有界") {
        val frames = MixedCompositionFrames(maxFrames = 3)
        frames.record("w", "我")
        frames.record("wo", "我")
        frames.record("wod", "我的")
        frames.record("wode", "我的")
        frames.record("wodei", "我得")
        frames.snapshot().map { it.key } shouldContainExactly listOf("wod", "wode", "wodei")
        frames.record("wodeiphone", "我的爱疯")
        frames.snapshot().size shouldBe 3
        frames.record(null, null)
        frames.snapshot().shouldBeEmpty()
    }

    test("组合缓存：退格后留下的帧仍是前缀，超长输入清空") {
        val frames = MixedCompositionFrames()
        frames.record("wode", "我的")
        frames.record("wod", "我的")
        frames.snapshot().map { it.key } shouldContainExactly listOf("wod")
        frames.record("x".repeat(EnglishWordCandidates.MAX_INPUT_LENGTH + 1), "我")
        frames.snapshot().shouldBeEmpty()
    }

    test("空格改写提交：只有高亮行被改写且帧仍成立才交回改写文本") {
        val corrected = mapOf(0 to "我给买MacBook", 2 to "GitHub仓库")
        val lookup: (Int) -> String? = { corrected[it] }
        EnglishWordCandidates.spaceCommitText(0, frameCurrent = true, lookup) shouldBe "我给买MacBook"
        EnglishWordCandidates.spaceCommitText(2, frameCurrent = true, lookup) shouldBe "GitHub仓库"
        // 高亮行没被改写（例如普通拼音候选）：空格必须回到引擎语义。
        EnglishWordCandidates.spaceCommitText(1, frameCurrent = true, lookup).shouldBeNull()
        // 列表刷新中 / 组合已变：宁可退回引擎，也不提交用户没看到的文本。
        EnglishWordCandidates.spaceCommitText(0, frameCurrent = false, lookup).shouldBeNull()
        // 高亮未知（-1）：不能按位置猜。
        var asked = false
        EnglishWordCandidates.spaceCommitText(-1, frameCurrent = true) {
            asked = true
            "x"
        }.shouldBeNull()
        asked shouldBe false
    }

    test("第一枚是英文注入行时空格提交它；符号行与失效帧不接管") {
        EnglishWordCandidates.firstRowSpaceCommit(true, true, "ChatGPT") shouldBe "ChatGPT"
        EnglishWordCandidates.firstRowSpaceCommit(true, true, "我的iPhone") shouldBe "我的iPhone"
        // 符号/时间/数字联想行不是英文注入行：空格必须回到引擎语义（`jiahao` 仍提交中文）。
        EnglishWordCandidates.firstRowSpaceCommit(true, false, "+").shouldBeNull()
        // 帧失效或没有可提交文本：不接管。
        EnglishWordCandidates.firstRowSpaceCommit(false, true, "ChatGPT").shouldBeNull()
        EnglishWordCandidates.firstRowSpaceCommit(true, true, null).shouldBeNull()
        EnglishWordCandidates.firstRowSpaceCommit(true, true, "").shouldBeNull()
    }

    test("真实资产：随包索引存在、可解析，并且与词典推出的条目一致") {
        val index = runCatching { englishIndexFile()?.readLines()?.asSequence() }.getOrNull()
            ?: return@test
        val parsed = EnglishWordIndex.parse(index)
        parsed.size shouldBe 9738
        parsed.canonical("chatgpt") shouldBe "ChatGPT"
        parsed.canonical("github") shouldBe "GitHub"
        parsed.canonical("iphone") shouldBe "iPhone"
        parsed.canonical("macbook") shouldBe "MacBook"

        val dict = englishDictFile() ?: return@test
        val fromDict = EnglishWordIndex.parse(dict.readLines().asSequence())
        fromDict.size shouldBe parsed.size
        listOf("chatgpt", "github", "iphone", "macbook", "python", "githubactions").forEach { key ->
            fromDict.canonical(key) shouldBe parsed.canonical(key)
        }
    }
})

/** 生成的索引资产；Gradle 单测工作目录是模块目录，同时兼容仓库根目录。 */
private fun englishIndexFile(): File? = listOf(
    "src/main/assets/english/word-index.txt",
    "app/src/main/assets/english/word-index.txt",
).map(::File).firstOrNull { it.isFile }

/** 生成索引的来源词典；缺失时集成用例跳过词典一致性检查。 */
private fun englishDictFile(): File? = listOf(
    "src/main/assets/shared/dicts/en.dict.yaml",
    "app/src/main/assets/shared/dicts/en.dict.yaml",
).map(::File).firstOrNull { it.isFile }
