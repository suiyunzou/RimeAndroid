// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.liyu.core.RimeApi
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.data.prefs.AppPrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 候选排序契约的设备侧回归。
 *
 * 判据来自 2026-11-25 的真机数据集
 * （`scratch/20260417-candidate-caret-touch/raw/phone-badcases.jsonl`）：
 *
 * 1. `danshixuyao` 的首候选曾被 `short_correction` 的整词替换 `但是不要` 抢占，
 *    正确的整句结果 `但是需要` 被压到第 2 位，用户退格 10 次重打。
 * 2. `zai` 的顺序是 在(exact) / 摘(fuzzy zhāi) / 债 / 窄 / 宅 / 再(exact) / 载 / 灾，
 *    同音精确候选 `再` 被模糊音挤到第 6 位。
 * 3. `zhanli` 里精确的 `战力`（zhàn lì）掉到第 8 位，前面全是 `粘腻`、`占你`、`詹妮`
 *    这类靠 zh/z、an/in 模糊规则命中的词。
 *
 * 判据写成「精确必须让位」的形状而不是硬编码某本词典的完整菜单：只要菜单里存在
 * 拼写与输入完全一致（去声调后相等）的候选，它就必须排在任何仅靠模糊规则命中
 * 的候选之前。词典增删同音字不会让用例失效。
 *
 * 读数：`adb logcat -d -s CandidateRankingContract:I`
 */
@RunWith(AndroidJUnit4::class)
class CandidateRankingContractDeviceTest {
    /**
     * 就绪等待上限。
     *
     * 默认的 300 s 足够跑出货的 `RelWithDebInfo` 原生库；但本用例也用来验证从源码
     * 重建的原生库，而 Gradle 的 debug 变体把原生目标编成 `CMAKE_BUILD_TYPE=Debug`
     * （无优化），同一份 schema 的部署耗时在模拟器上会放大一个数量级。上限按
     * "冷部署 + 优化关闭"来定，避免把部署慢误判成候选排序失败。
     */
    private fun withEngine(timeoutMs: Long = 1_500_000, test: suspend RimeApi.() -> Unit) = runBlocking {
        val name = "CandidateRankingContractDeviceTest"
        val preferences = AppPrefs.defaultInstance()
        val previousStorage = preferences.profile.dataStorageMode.getValue()
        preferences.profile.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
        val session = RimeDaemon.createSession(name)
        try {
            withTimeout(timeoutMs) {
                session.runOnReady {
                    while (selectedSchemaId().let { it.isBlank() || it.startsWith('.') }) {
                        delay(50)
                    }
                    val previousSchema = selectedSchemaId()
                    val options = listOf(
                        "ascii_mode",
                        "candidate_key_repair",
                        "candidate_parse_repair",
                        "candidate_prefix_diversity",
                        "candidate_prefix_rank_legacy",
                        "candidate_prefix_wide",
                        "candidate_typo_prefix",
                        "emoji",
                        "experimental_candidate_ranker",
                        "short_correction",
                        "short_correction_low_quality",
                        "short_correction_probe",
                        "smart_correction",
                        "smart_sensitive_input",
                        "strict_local_repair_disabled",
                        "strict_local_repair_probe",
                        "traditionalization",
                    ).associateWith { getRuntimeOption(it) }
                    try {
                        assertTrue("bundled wanxiang schema must be deployed", selectSchema("wanxiang"))
                        setRuntimeOption("ascii_mode", false)
                        setRuntimeOption("emoji", false)
                        setRuntimeOption("traditionalization", false)
                        setRuntimeOption("experimental_candidate_ranker", false)
                        // 与出厂设置一致：两个纠错开关都打开，被测的正是默认体验。
                        setRuntimeOption("short_correction", true)
                        setRuntimeOption("short_correction_low_quality", false)
                        setRuntimeOption("short_correction_probe", false)
                        setRuntimeOption("smart_correction", true)
                        setRuntimeOption("smart_sensitive_input", false)
                        setRuntimeOption("strict_local_repair_disabled", false)
                        setRuntimeOption("strict_local_repair_probe", false)
                        // SmartLanguageOptions.apply() 在运行期推的就是这一组；不带上它们
                        // 测到的是 schema 默认值，而不是用户真正看到的菜单。
                        setRuntimeOption("candidate_prefix_diversity", true)
                        setRuntimeOption("candidate_prefix_rank_legacy", false)
                        setRuntimeOption("candidate_prefix_wide", false)
                        setRuntimeOption("candidate_parse_repair", true)
                        setRuntimeOption("candidate_key_repair", true)
                        setRuntimeOption("candidate_typo_prefix", true)
                        clearComposition()
                        test()
                    } finally {
                        clearComposition()
                        options.forEach { (option, value) -> setRuntimeOption(option, value) }
                        selectSchema(previousSchema)
                    }
                }
            }
        } finally {
            RimeDaemon.destroySession(name)
            preferences.profile.dataStorageMode.setValue(previousStorage)
        }
    }

    private suspend fun RimeApi.menu(input: String, limit: Int = 40): List<Pair<String, String>> {
        clearComposition()
        assertTrue("synthetic sequence must be handled: $input", simulateKeySequence(input))
        assertEquals(input, getRawInput())
        val candidates = getCandidates(0, limit)
        Log.i(TAG, "BEGIN input=$input count=${candidates.size}")
        candidates.forEachIndexed { index, candidate ->
            Log.i(
                TAG,
                "CAND input=$input idx=$index exact=${isExactSpelling(input, candidate.comment)} " +
                    "text=${candidate.text.replace("\n", "\\n")} " +
                    "comment=${candidate.comment.replace("\n", "\\n")}",
            )
        }
        Log.i(TAG, "END input=$input")
        clearComposition()
        return candidates.map { it.text to it.comment }
    }

    /** 去声调后的音节串与输入完全一致即为精确命中；这是引擎自己判断 exact 的口径。 */
    private fun isExactSpelling(input: String, comment: String): Boolean =
        tonelessSpelling(comment) == input.lowercase()

    /**
     * 候选的拼音拼写（去声调）。emoji、英文、词库这类没有拼音注释的候选返回空串，
     * 它们在排序契约里既不是 exact 也不是 fuzzy，必须排除在两类之外，否则
     * 一个夹在中间的 emoji 会被误判成「模糊命中插进了精确区间」。
     */
    private fun tonelessSpelling(comment: String): String {
        val syllables = comment.trim().split(Regex("\\s+"))
            .map(::tonelessSyllable)
            .filter { it.isNotEmpty() }
        if (syllables.isEmpty()) return ""
        val joined = syllables.joinToString("")
        return if (joined.all { it in 'a'..'z' }) joined else ""
    }

    private enum class SpellingClass { EXACT, FUZZY, OTHER }

    private fun classify(input: String, comment: String): SpellingClass {
        val spelling = tonelessSpelling(comment)
        return when {
            spelling.isEmpty() -> SpellingClass.OTHER
            spelling == input.lowercase() -> SpellingClass.EXACT
            else -> SpellingClass.FUZZY
        }
    }

    /** 声调元音回落成基础韵母；`ü` 落回 `v`，与输入法把 ü 打成 v 的习惯一致。 */
    private fun tonelessSyllable(token: String): String = buildString(token.length) {
        for (raw in token) {
            val mapped = when (raw) {
                'ā', 'á', 'ǎ', 'à', 'a' -> 'a'
                'ē', 'é', 'ě', 'è', 'e' -> 'e'
                'ī', 'í', 'ǐ', 'ì', 'i' -> 'i'
                'ō', 'ó', 'ǒ', 'ò', 'o' -> 'o'
                'ū', 'ú', 'ǔ', 'ù', 'u' -> 'u'
                'ü', 'ǖ', 'ǘ', 'ǚ', 'ǜ', 'v' -> 'v'
                'ń', 'ň', 'ǹ', 'n' -> 'n'
                else -> null
            }
            when {
                mapped != null -> append(mapped)
                raw in 'a'..'z' -> append(raw)
                raw in 'A'..'Z' -> append(raw.lowercaseChar())
                else -> Unit
            }
        }
    }

    @Test
    fun exactSpellingOutranksFuzzyMatch() = withEngine {
        for (input in listOf("zai", "zhanli", "fouze", "queding")) {
            val menu = menu(input)
            val exact = menu.indices.filter { classify(input, menu[it].second) == SpellingClass.EXACT }
            val fuzzy = menu.indices.filter { classify(input, menu[it].second) == SpellingClass.FUZZY }
            val dump = menu.joinToString(" / ") { "${it.first}(${it.second})" }
            Log.i(TAG, "RANK input=$input exactIdx=$exact fuzzyIdx=$fuzzy")
            if (exact.isEmpty()) continue
            assertEquals("$input: 精确候选必须占据首屏 ($dump)", 0, exact.first())
            // 首页前 3 位是硬预算：exact 不足 3 条时 fuzzy 紧跟其后，够 3 条时从第 4 位开始。
            // 「所有 exact 排完再轮到 fuzzy」是错的——`xunxianshi` 这种输入用户要的正是
            // 跨音节的模糊读法（虚拟现实），把 fuzzy 推到全部 exact 之后会让它掉出首页。
            val budget = minOf(exact.size, TOP_SLOTS)
            val early = fuzzy.filter { it < budget }
            assertTrue(
                "$input: 首页前 $budget 位不得出现模糊命中，越位的 idx=$early ($dump)",
                early.isEmpty(),
            )
        }
    }

    @Test
    fun wholeWordSubstitutionMustNotTakeFirstSlot() = withEngine {
        val input = "danshixuyao"
        val menu = menu(input)
        val texts = menu.map { it.first }
        assertEquals(
            "整词替换不得抢占首屏，实际顺序：$texts",
            "但是需要",
            texts.firstOrNull(),
        )
    }

    @Test
    fun lowercaseExactControlCasesUnchanged() = withEngine {
        val controls = mapOf("zhongguo" to "中国", "nihaoma" to "你好吗", "queding" to "确定")
        for ((input, expected) in controls) {
            val texts = menu(input).map { it.first }
            assertEquals("$input 的首候选不得变化", expected, texts.firstOrNull())
        }
    }

    @Test
    fun fuzzyRecallStillWorksWhenNoExactCandidateExists() = withEngine {
        // zongguo 里 zong 没有精确词，必须仍然能靠 zh/z 模糊规则召回中国。
        val texts = menu("zongguo").map { it.first }
        assertTrue("模糊召回不得被排序修复掐死，实际顺序：$texts", texts.take(20).contains("中国"))
    }

    /**
     * 同码词必须并列出现。
     *
     * `你好吗`(jichu.dict.yaml:470619)、`你号码`(:470620)、`你好嘛`(:470621) 属同一条
     * ni-hao-ma 词桶，前两条连声调都完全相同。`uniquifier` 只按候选文本去重
     * (uniquifier.cc:33-42)，不同字不会被合并；`max_homophones` 只在造句路径被
     * `ScriptTranslation::EnrollEntries`(script_translator.cc:695) 消费，全长精确命中
     * 走 `Evaluate` 的 `Dictionary::Lookup`，压根不过那里。所以三条都该出现。
     *
     * 只剩第一条时，问题不在排序，而在于设备上的 `wanxiang.table.bin` /
     * `wanxiang_pinyin.prism.bin` / `wanxiang_exact.prism.bin` 没部署完整（缺 prism
     * 时 `ScriptTranslator::Query` 直接返回空），或菜单没走到 `pinyin_main` /
     * `exact_main` 通道。打开 `strict_local_repair_probe` 后 logcat 里没有
     * `strict_full` 就是这一情形的判据。
     */
    @Test
    fun sameCodeHomophonesAppearTogether() = withEngine {
        val texts = menu("nihaoma").map { it.first }
        for (expected in listOf("你好吗", "你号码", "你好嘛")) {
            assertTrue("nihaoma 的同码词 $expected 未出现，实际：$texts", texts.contains(expected))
        }
    }

    /**
     * 纠错重排过滤器打开时的同一组契约。
     *
     * 上面四个用例都显式把 `experimental_candidate_ranker` 关掉，测的是 schema 自身的
     * 菜单。注意：这个开关**并不改变上屏排序**——`liyu_correction_ranker` /
     * `liyu_correction_context` 编译进了 librime_jni，但没有挂在任何 engine/filters
     * 列表里，出厂默认 true 也不生效。本用例与上面四个用例因此断言的是同一份菜单，
     * 它守的是“打开开关不会把菜单改坏”，而不是“重排后的菜单”。
     *
     * 读数：`adb logcat -d -s CandidateRankingContract:I`，`RANKON` 前缀是本用例的 dump。
     */
    @Test
    fun rankerEnabledKeepsTheSameContract() = withEngine {
        setRuntimeOption("experimental_candidate_ranker", true)
        try {
            for (input in listOf("zai", "zhanli", "fouze", "queding")) {
                val menu = menu(input)
                val exact = menu.indices.filter { classify(input, menu[it].second) == SpellingClass.EXACT }
                val fuzzy = menu.indices.filter { classify(input, menu[it].second) == SpellingClass.FUZZY }
                val dump = menu.joinToString(" / ") { "${it.first}(${it.second})" }
                Log.i(TAG, "RANKON input=$input exactIdx=$exact fuzzyIdx=$fuzzy dump=$dump")
                if (exact.isEmpty()) continue
                assertEquals("$input: 重排打开后精确候选仍须占据首位 ($dump)", 0, exact.first())
                val budget = minOf(exact.size, TOP_SLOTS)
                assertTrue(
                    "$input: 重排打开后首页前 $budget 位不得出现模糊命中 ($dump)",
                    fuzzy.filter { it < budget }.isEmpty(),
                )
            }
            val texts = menu("danshixuyao").map { it.first }
            Log.i(TAG, "RANKON input=danshixuyao dump=${texts.joinToString(" / ")}")
            assertEquals("重排打开后整词替换仍不得抢占首位，实际：$texts", "但是需要", texts.firstOrNull())
            for ((input, expected) in mapOf("zhongguo" to "中国", "nihaoma" to "你好吗", "queding" to "确定")) {
                val control = menu(input).map { it.first }
                assertEquals("$input 的首候选在重排打开后不得变化", expected, control.firstOrNull())
            }
        } finally {
            setRuntimeOption("experimental_candidate_ranker", false)
        }
    }

    /**
     * 诊断用：打开 `short_correction_probe`，把每个输入的门控决策打到 logcat。
     * 读法 `adb logcat -d -s rime.trime:I | findstr SHORT_CORRECTION`。
     * 断言只要求输入被吃下，不锁定具体值——这里要的是可对照的现场，不是阈值。
     */
    @Test
    fun dumpShortCorrectionGateProbe() = withEngine {
        setRuntimeOption("short_correction_probe", true)
        try {
            for (input in listOf(
                "danshixuyao", "danshixu", "wocaiga", "wozuiqi",
                "zhonggup", "xunxianshi", "zaikanka", "yaoaya",
            )) {
                menu(input)
            }
        } finally {
            setRuntimeOption("short_correction_probe", false)
        }
    }

    private companion object {
        const val TAG = "CandidateRankingContract"

        /** 首页前 3 位是既有契约（`CandidateMenuProbeDeviceTest` 的 "first three slots"）。 */
        const val TOP_SLOTS = 3
    }
}
