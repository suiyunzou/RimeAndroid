// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.liyu.core.RimeApi
import com.liyu.core.data.DataStorageMode
import com.liyu.daemon.RimeDaemon
import com.liyu.data.prefs.AppPrefs
import com.osfans.trime.core.CandidateProto
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M0 probe for the candidate-diversity roadmap step.
 *
 * Dumps the full candidate menu (index, text, comment) for a fixed set of
 * acceptance inputs so the schema switch under test can be judged from raw
 * engine output instead of UI screenshots. Read the dump with
 * `adb logcat -d -s CandidateMenuProbe:I`.
 */
@RunWith(AndroidJUnit4::class)
class CandidateMenuProbeDeviceTest {
    private fun withEngine(
        localRepair: Boolean = true,
        prefixDiversity: Boolean = false,
        prefixRankLegacy: Boolean = false,
        prefixWide: Boolean = false,
        shortCorrection: Boolean = false,
        lowQuality: Boolean = false,
        repairProbe: Boolean = false,
        parseRepair: Boolean = false,
        keyRepair: Boolean = false,
        typoPrefix: Boolean = false,
        timeoutMs: Long = 300_000,
        test: suspend RimeApi.() -> Unit,
    ) = runBlocking {
        val name = "CandidateMenuProbeDeviceTest"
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
                        "experimental_correction_context",
                        "experimental_correction_context_reset",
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
                        setRuntimeOption("experimental_candidate_ranker", false)
                        setRuntimeOption("experimental_correction_context", false)
                        setRuntimeOption("experimental_correction_context_reset", false)
                        setRuntimeOption("short_correction", shortCorrection)
                        setRuntimeOption("short_correction_low_quality", lowQuality)
                        setRuntimeOption("short_correction_probe", shortCorrection)
                        setRuntimeOption("smart_correction", true)
                        setRuntimeOption("smart_sensitive_input", false)
                        setRuntimeOption("strict_local_repair_disabled", !localRepair)
                        setRuntimeOption("strict_local_repair_probe", repairProbe)
                        setRuntimeOption("traditionalization", false)
                        setRuntimeOption("candidate_prefix_diversity", prefixDiversity)
                        setRuntimeOption("candidate_prefix_rank_legacy", prefixRankLegacy)
                        setRuntimeOption("candidate_prefix_wide", prefixWide)
                        setRuntimeOption("candidate_parse_repair", parseRepair)
                        setRuntimeOption("candidate_key_repair", keyRepair)
                        setRuntimeOption("candidate_typo_prefix", typoPrefix)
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

    private suspend fun RimeApi.menu(input: String, limit: Int = 40): List<CandidateProto> {
        clearComposition()
        assertTrue("synthetic sequence must be handled: $input", simulateKeySequence(input))
        assertEquals(input, getRawInput())
        val candidates = getCandidates(0, limit)
        Log.i(TAG, "BEGIN input=$input count=${candidates.size}")
        candidates.forEachIndexed { index, candidate ->
            val text = candidate.text.replace("\n", "\\n")
            val comment = candidate.comment.replace("\n", "\\n")
            Log.i(TAG, "CAND input=$input idx=$index text=$text comment=$comment label=${candidate.label}")
        }
        Log.i(TAG, "END input=$input")
        clearComposition()
        return candidates.toList()
    }

    private suspend fun RimeApi.dump(input: String, limit: Int = 40): List<String> =
        menu(input, limit).map { it.text }

    @Test
    fun dumpCandidateMenus() = withEngine {
        // Roadmap M0 acceptance strings first; the rest describe the same gap.
        for (input in INPUTS) dump(input)
    }

    @Test
    fun dumpCandidateMenusWithoutLocalRepair() = withEngine(localRepair = false) {
        for (input in INPUTS) dump(input)
    }

    @Test
    fun dumpCandidateMenusWithPrefixDiversity() = withEngine(prefixDiversity = true) {
        for (input in INPUTS) dump(input)
    }

    @Test
    fun dumpRichMenus() = withEngine(
        prefixDiversity = true,
        shortCorrection = true,
        parseRepair = true,
        keyRepair = true,
    ) {
        for (input in RICH_INPUTS) dump(input, 32)
    }

    // M8: the prefix stage must rank by an absolute score, but the menu dump
    // only shows text.  With strict_local_repair_probe on, the Lua side logs
    // `prefix_weight <input> <text> <quality>` and `typo_weight <spelling>
    // <text> <quality>` for every candidate it adds, which is what tells 我
    // (strong) and 握/沃 (weak) apart.
    @Test
    fun measurePrefixQuality() = withEngine(
        prefixDiversity = true,
        repairProbe = true,
        typoPrefix = true,
        prefixWide = InstrumentationRegistry.getArguments().getString("wide")?.toBoolean() ?: false,
    ) {
        for (input in PREFIX_QUALITY_INPUTS) dump(input, 12)
    }

    @Test
    fun selectPrefixCandidateKeepsRemainder() = withEngine(prefixDiversity = true) {
        val input = "wozhidaole"
        clearComposition()
        assertTrue("synthetic sequence must be handled: $input", simulateKeySequence(input))
        val candidates = getCandidates(0, 40)
        val leader = candidates.firstOrNull()?.text.orEmpty()
        val index = candidates.indexOfFirst { it.text.length < leader.length && leader.startsWith(it.text) }
        Log.i(TAG, "PICK input=$input leader=$leader count=${candidates.size} index=$index")
        if (index >= 0) {
            Log.i(TAG, "PICK text=${candidates[index].text}")
            // 索引取自整份菜单，必须按全局下标提交：分页索引只在 page_size 内有效，
            // 菜单变长后会越界（本轮新增部分跨度通道后 `index` 已超过 9）。
            assertTrue(selectCandidate(index, true))
            delay(120)
            val remaining = getRawInput()
            val composition = compositionCached
            val after = getCandidates(0, 10).joinToString("|") { it.text }
            Log.i(
                TAG,
                "AFTER input=$input raw=$remaining preedit=${composition.preedit} " +
                    "length=${composition.length} composing=${statusCached.isComposing} candidates=$after",
            )
            assertEquals("我知道le", composition.preedit)
            val remainder = getCandidates(0, 10)
            assertTrue(remainder.isNotEmpty() && remainder.first().text == "了")
            Log.i(TAG, "FINAL input=$input raw=${getRawInput()} composing=${statusCached.isComposing}")
            assertTrue(selectCandidate(0, false))
            delay(120)
            Log.i(
                TAG,
                "COMMIT input=$input raw=${getRawInput()} composing=${statusCached.isComposing} " +
                    "preedit=${compositionCached.preedit} preview=${compositionCached.commitTextPreview}",
            )
        }
        clearComposition()
    }

    /**
     * The shortcut a user actually takes on `woxiangni`: pick the single
     * character 我 and keep typing. The one-syllable prefix only earns its place
     * if the rest of the spelling survives the commit.
     */
    @Test
    fun selectSingleCharacterPrefixKeepsRemainder() = withEngine(
        prefixDiversity = true,
        shortCorrection = true,
        parseRepair = true,
        keyRepair = true,
    ) {
        val input = "woxiangni"
        clearComposition()
        assertTrue("synthetic sequence must be handled: $input", simulateKeySequence(input))
        val candidates = getCandidates(0, 40)
        val index = candidates.indexOfFirst { it.text == "我" }
        Log.i(TAG, "PICK1 input=$input index=$index count=${candidates.size} menu=${candidates.joinToString("|") { it.text }}")
        assertTrue("the single-character prefix must be offered", index >= 0)
        // 同上：`index` 是整份菜单的全局下标，不能用分页下标提交。
        assertTrue(selectCandidate(index, true))
        delay(120)
        val composition = compositionCached
        Log.i(
            TAG,
            "AFTER1 input=$input raw=${getRawInput()} preedit=${composition.preedit} " +
                "length=${composition.length} composing=${statusCached.isComposing} " +
                "candidates=${getCandidates(0, 10).joinToString("|") { it.text }}",
        )
        assertTrue("the committed character must stay in the preedit", composition.preedit.orEmpty().startsWith("我"))
        assertTrue("the remaining syllables must survive the commit", composition.preedit.orEmpty().contains("xiang"))
        assertTrue("the remaining syllables must still be composed", statusCached.isComposing)
        assertTrue(getCandidates(0, 4).first().text == "想你")
        clearComposition()
    }

    @Test
    fun dumpShortCorrectionMenus() = withEngine(shortCorrection = true) {
        for (input in SHORT_INPUTS) dump(input, 10)
    }

    @Test
    fun dumpShortCorrectionMenusLowQuality() = withEngine(shortCorrection = true, lowQuality = true) {
        for (input in SHORT_INPUTS) dump(input, 10)
    }

    @Test
    fun dumpRepairBranches() = withEngine(repairProbe = true) {
        for (input in BRANCH_INPUTS) dump(input, 5)
    }

    /**
     * Inputs of 8-11 letters used to fall between the two correction paths. The
     * expected text is what the offline audit picked for a rebuilt index, so a
     * failure here means the asset and the rule disagree with the measurement.
     */
    @Test
    fun dumpExtendedLengthMenus() = withEngine(shortCorrection = true) {
        for ((input, expected) in EXTENDED_INPUTS) {
            val texts = dump(input, 10)
            Log.i(TAG, "EXTENDED input=$input expected=$expected top=${texts.joinToString("|")}")
            assertTrue(
                "$input should offer $expected in the first three slots, got ${texts.take(3)}",
                texts.take(3).contains(expected),
            )
        }
    }

    /**
     * M2: a spelling whose every syllable is legal used to stop the repair path
     * before the sentence was even looked at. The switch must only emit an extra
     * candidate and never move the leader.
     */
    @Test
    fun dumpParseRepairMenus() = withEngine(repairProbe = true) {
        for ((typo, expected) in PARSE_REPAIR_INPUTS) {
            val off = dump(typo, 6)
            setRuntimeOption("candidate_parse_repair", true)
            delay(60)
            val on = dump(typo, 6)
            setRuntimeOption("candidate_parse_repair", false)
            Log.i(
                TAG,
                "PARSE_REPAIR input=$typo expected=$expected off=${off.joinToString("|")} on=${on.joinToString("|")}",
            )
            assertEquals("$typo: the switch must not move the leader", off.first(), on.first())
            assertTrue("$typo: the repair must be offered when enabled, got $on", on.contains(expected))
            assertTrue(
                "$typo: the repair must come after the sentence candidates",
                on.indexOf(expected) > on.indexOf(off.first()),
            )
        }
    }

    /**
     * Contrast set: legal spellings whose sentence the engine already gets right.
     * The repair path must not invent an alternative here; a hit is a false
     * positive, which is the risk of offering a swap for a valid parse.
     */
    @Test
    fun dumpParseRepairControls() = withEngine(repairProbe = true) {
        for (control in PARSE_REPAIR_CONTROLS) {
            val off = dump(control, 6)
            setRuntimeOption("candidate_parse_repair", true)
            delay(60)
            val rows = menu(control, 6)
            setRuntimeOption("candidate_parse_repair", false)
            val repairs = rows.filter { it.comment.contains("local:correction") }
            Log.i(
                TAG,
                "REPAIR_CONTROL input=$control off=${off.joinToString("|")} " +
                    "on=${rows.map { it.text }.joinToString("|")} repairs=${repairs.size}",
            )
            assertEquals("$control: the switch must not change a correct menu", off, rows.map { it.text })
            assertTrue(
                "$control: no repair should be invented, got ${repairs.map { it.text }}",
                repairs.isEmpty(),
            )
        }
    }

    /**
     * The integration contract of this build: [SmartInputPrefs]' defaults must reach the
     * engine through [SmartLanguageOptions.apply]. Every other test sets the two options
     * by hand, so an unwired preference would slip past all of them.
     */
    /**
     * Inputs captured from a real 100-character typing session (live-session.log).
     * They are the user's own sloppy keys, so the menu shows what the shipped
     * configuration does with them, not what clean pinyin yields.
     */
    @Test
    fun dumpLiveSessionMenus() = withEngine(
        prefixDiversity = true,
        shortCorrection = true,
        parseRepair = true,
    ) {
        for (input in LIVE_INPUTS) dump(input, 10)
    }

    /**
     * The 2026-11-23 report: the user wanted 的效果 (`dexiaoguo`) and hit `j`
     * instead of `i`, producing `dexjaoguo`, which the engine renders as the
     * single candidate 得闲就熬过 (de|x|j|ao|guo — two one-letter abbreviations).
     * The neighbours below probe how far that generalises.
     */
    @Test
    fun dumpUserTypoMenus() {
        for (config in listOf("off" to false, "on" to true)) {
            Log.i(TAG, "KEYREPAIR ${config.first}")
            withEngine(
                prefixDiversity = true,
                shortCorrection = true,
                parseRepair = true,
                keyRepair = config.second,
            ) {
                for (input in USER_TYPO_INPUTS) dump(input, 10)
            }
        }
    }

    /**
     * A sample of the 66 single-candidate rows of the M6 replay: every one of
     * them fails `syllables.analyze(input).complete`, so M6's prefix path could
     * not reach them. M7 must widen the menu without moving the top.
     */
    private val TYPO_PREFIX_INPUTS = listOf(
        "toayan", "raunjian", "tognshi", "xitpmg",
        "chabidup", "yundpmg", "xeusheng", "zhognguo",
        "jaiban", "gognzuo", "sjii",
    )

    /**
     * M7: an unsegmentable spelling must still offer partial-commit entries
     * after the whole-word candidate. Both switch states run over the same
     * inputs, so every added entry is attributable to `candidate_typo_prefix`.
     */
    @Test
    fun dumpTypoPrefixMenus() {
        for (config in listOf("off" to false, "on" to true)) {
            Log.i(TAG, "TYPO_PREFIX ${config.first}")
            withEngine(
                prefixDiversity = true,
                shortCorrection = true,
                parseRepair = true,
                typoPrefix = config.second,
            ) {
                for (input in TYPO_PREFIX_INPUTS) dump(input, 12)
            }
        }
    }

    /**
     * Diagnosis for a live report ("woshishi gives 我只是 first and only eight
     * rows"): dump every candidate for one arbitrary spelling, twice for the
     * same empty context and once after one committed character. Two identical
     * dumps mean ordering is deterministic per state, so a difference the user
     * sees can only come from context, the user dictionary, or a different raw
     * sequence; the third dump is the cheapest way to move the context.
     * Pass `-e input <spelling>` to override the default and `-e short false` to\n     * drop the short-correction translator (M4) from the pipeline.
     */
    @Test
    fun dumpSingleInputMenu() {
        val arguments = InstrumentationRegistry.getArguments()
        val input = arguments.getString("input")?.takeIf { it.isNotBlank() } ?: "woshishi"
        val shortCorrection = arguments.getString("short")?.toBoolean() ?: true
        withEngine(
            prefixDiversity = true,
            shortCorrection = shortCorrection,
            parseRepair = true,
            keyRepair = true,
            typoPrefix = true,
            repairProbe = true,
        ) {
            dumpPhase("empty-1", input)
            dumpPhase("empty-2", input)
            assertTrue(simulateKeySequence("wo"))
            assertTrue(selectCandidate(0, false))
            dumpPhase("after-wo", input)
            // Picking the identity sentence is what a user does when the
            // correction entry is wrong; the dump then shows whether learning
            // is what moves it.
            assertTrue(simulateKeySequence(input))
            assertTrue(selectCandidate(1, false))
            dumpPhase("after-learn", input)
        }
    }

    private suspend fun RimeApi.dumpPhase(phase: String, input: String, limit: Int = 100) {
        clearComposition()
        assertTrue("synthetic sequence must be handled: $input", simulateKeySequence(input))
        assertEquals(input, getRawInput())
        val candidates = getCandidates(0, limit)
        Log.i(TAG, "PHASE name=$phase input=$input count=${candidates.size}")
        candidates.forEachIndexed { index, candidate ->
            val text = candidate.text.replace("\n", "\\n")
            val comment = candidate.comment.replace("\n", "\\n")
            Log.i(TAG, "PHASECAND phase=$phase idx=$index text=$text comment=$comment label=${candidate.label}")
        }
    }

    /**
     * Cost of M7: one `syllables.analyze`, at most one dictionary query for the
     * literal prefix, and one transposition scan when that query is empty.
     */
    @Test
    fun measureTypoPrefixLatency() {
        for (config in listOf("off" to false, "on" to true)) {
            withEngine(shortCorrection = true, typoPrefix = config.second) {
                val warm = menu("toayan", 12).size
                val start = System.nanoTime()
                repeat(20) { menu("toayan", 12) }
                val elapsed = (System.nanoTime() - start) / 1_000_000.0 / 20
                Log.i(TAG, "TYPOPREFIXLAT cfg=${config.first} candidates=$warm perQueryMs=%.2f".format(elapsed))
            }
        }
    }

    /**
     * Cost of the neighbour-key search: the engine is queried for each
     * substitution, so a keystroke that cannot be parsed pays for it.
     */
    @Test
    fun measureKeyRepairLatency() {
        for (config in listOf("off" to false, "on" to true)) {
            withEngine(shortCorrection = true, keyRepair = config.second) {
                val warm = menu("dexjaoguo", 10).size
                val start = System.nanoTime()
                repeat(20) { menu("dexjaoguo", 10) }
                val elapsed = (System.nanoTime() - start) / 1_000_000.0 / 20
                Log.i(TAG, "LATENCY keyRepair=${config.first} candidates=$warm perQueryMs=%.2f".format(elapsed))
            }
        }
    }

    // A fresh engine answers from a half-loaded dictionary for a few seconds,
    // and a `count=1` engine also answers fast, so timing runs must wait for the
    // real dictionary first.  The probe is a word the menu always carries.
    private suspend fun RimeApi.awaitEngineReady(timeoutMs: Long = 90_000) {
        val start = System.nanoTime()
        while (true) {
            clearComposition()
            val ready = simulateKeySequence("nihao") && getCandidates(0, 10).any { it.text == "你好" }
            clearComposition()
            if (ready) {
                Log.i(TAG, "ENGINE_READY waitedMs=${(System.nanoTime() - start) / 1_000_000}")
                return
            }
            if ((System.nanoTime() - start) / 1_000_000 > timeoutMs) {
                Log.i(TAG, "ENGINE_READY timeoutMs=$timeoutMs")
                return
            }
            delay(200)
        }
    }

    @Test
    fun measurePrefixLatency() = withEngine(
        prefixDiversity = true,
        shortCorrection = true,
        parseRepair = true,
        keyRepair = true,
    ) {
        // Both implementations run in one session: a fresh session reloads the
        // 56 MB dictionary and its cache warmth would show up as a per-config
        // difference.  `legacy` keeps M7's yield-in-boundary-order path inside
        // the same Lua file, so the only difference between the rows is the M8
        // ranking work.  The order alternates per round so a warm-up drift
        // inside the session cannot favour either one.
        awaitEngineReady()
        val iterations = InstrumentationRegistry.getArguments().getString("iter")?.toIntOrNull() ?: 60
        val implementations = listOf("m9" to false, "m7" to true)
        // Interleaved measurement: the implementations alternate on every single
        // query, so warm-up and thermal drift inside the session are shared
        // equally instead of landing on whichever block ran last.
        for (input in listOf("woxiangni", "jintiantianqi", "womenzaiyiqi")) {
            repeat(3) {
                for (config in implementations) {
                    setRuntimeOption("candidate_prefix_rank_legacy", config.second)
                    val warm = menu(input, 40)
                    if (config.first == "m9") {
                        Log.i(
                            TAG,
                            "PREFIXMENU cfg=m9 input=$input texts=" +
                                warm.joinToString("|") { it.text },
                        )
                    }
                }
            }
            repeat(iterations) { iteration ->
                for (config in implementations) {
                    setRuntimeOption("candidate_prefix_rank_legacy", config.second)
                    val start = System.nanoTime()
                    menu(input, 40)
                    val ms = (System.nanoTime() - start) / 1_000_000.0
                    Log.i(
                        TAG,
                        "PREFIXLAT2 cfg=${config.first} input=$input iteration=$iteration ms=%.2f"
                            .format(ms),
                    )
                }
            }
        }
        setRuntimeOption("candidate_prefix_rank_legacy", false)
    }

    private val USER_TYPO_INPUTS = listOf(
        "dexjaoguo",   // what the device received: de|x|j|ao|guo
        "dexiaoguo",   // what the user meant: de|xiao|guo
        "dexkaoguo",   // i -> k (one row below, next column)
        "dexlaoguo",   // i -> l
        "dexiaohuo",   // g -> h
        "dxiaoguo",    // a dropped o
        "dexjaohuo",   // two typos
        "dexjaguo",
    )

    /**
     * Attribution for the same inputs: which translator contributes the odd
     * entries seen in the real session (gai to 在, nizhi to 一直).
     */
    @Test
    fun dumpLiveSessionAttribution() {
        val short3 = listOf("gai", "nizhi", "gaipinyin", "womwnde")
        val configs = listOf(
            "none" to { withEngine(localRepair = false, shortCorrection = false, parseRepair = false) {
                for (i in short3) dump(i, 6)
            } },
            "short" to { withEngine(localRepair = false, shortCorrection = true, parseRepair = false) {
                for (i in short3) dump(i, 6)
            } },
            "parse" to { withEngine(localRepair = true, shortCorrection = false, parseRepair = true) {
                for (i in short3) dump(i, 6)
            } },
            "parseoff" to { withEngine(localRepair = true, shortCorrection = false, parseRepair = false) {
                for (i in short3) dump(i, 6)
            } },
        )
        configs.forEach { (name, run) ->
            Log.i(TAG, "CONFIG $name")
            run()
        }
    }

    // The scarcity complaint: a three-syllable input should offer the whole
    // sentence plus shorter prefixes (我想 / 我) and single characters.
    private val RICH_INPUTS = listOf(
        "woxiangni", "woxiang", "xiangni", "woxihuanni", "woaini",
        "nihaoma", "wobuzhidao", "woxiangnile", "womenzaiyiqi",
        "wozhidaole", "jintiantianqi", "nihao", "xiexie",
    )

    // M8 samples: inputs whose prefix section carries weak single characters
    // (握/沃 for `wo`), a long tail (`woxiangchifan`), and typo inputs where the
    // repaired prefix is the only one available.
    private val PREFIX_QUALITY_INPUTS = listOf(
        "woxiangni", "wozhidaole", "woshishi", "nihaoma", "woxihuan",
        "woxiangchifan", "jintiantianqi", "toayan", "raunjian", "xitpmg", "sjii",
    )

    private val LIVE_INPUTS = listOf(
        "womwnde", "nizhegw", "danshinjde", "gaipinyin",
        "gai", "nizhi", "lilajile", "meiyou", "wenti",
    )

    @Test
    fun preferencesReachEngineThroughApply() = withEngine {
        val prefs = SmartInputPrefs(InstrumentationRegistry.getInstrumentation().targetContext)
        SmartLanguageOptions.apply(this, prefs)
        Log.i(TAG, "PREFS correction=${prefs.correction} rerank=${prefs.charGrammarRerank}")
        assertEquals(prefs.correction, getRuntimeOption("smart_correction"))
        assertEquals(prefs.charGrammarRerank, getRuntimeOption("char_grammar_rerank"))
        // The five menu-shaping switches that used to be asserted here were deleted
        // with the paths they gated (S4 ablation); `apply()` no longer pushes them.
        val menu = dump("wozhidaole")
        Log.i(TAG, "PREFS_WIRED menu=${menu.joinToString("|")}")
        assertTrue("the engine must still produce a menu, got $menu", menu.isNotEmpty())
    }

    /**
     * What the repair path costs: the switch adds up to six dictionary queries
     * per keystroke. Off and on are interleaved so neither side pays the cold
     * start, and each edit is timed on its own.
     */
    @Test
    fun measureParseRepairCost() = withEngine(repairProbe = false) {
        val input = PARSE_REPAIR_INPUTS.first().first
        val rounds = 20
        simulateKeySequence(input)
        repeat(3) { getCandidates(0, 6) }
        clearComposition()
        var off = 0L
        var on = 0L
        repeat(rounds) {
            setRuntimeOption("candidate_parse_repair", false)
            simulateKeySequence(input)
            var started = System.nanoTime()
            getCandidates(0, 6)
            off += System.nanoTime() - started
            clearComposition()

            setRuntimeOption("candidate_parse_repair", true)
            simulateKeySequence(input)
            started = System.nanoTime()
            getCandidates(0, 6)
            on += System.nanoTime() - started
            clearComposition()
        }
        setRuntimeOption("candidate_parse_repair", false)
        val offMs = off / 1_000_000.0 / rounds
        val onMs = on / 1_000_000.0 / rounds
        Log.i(TAG, "PARSE_REPAIR_COST input=$input rounds=$rounds off_ms=${"%.2f".format(offMs)} on_ms=${"%.2f".format(onMs)}")
        assertTrue("repair must stay inside the keystroke budget, got $onMs ms", onMs < 60.0)
    }

    /**
     * M3 replay: the D13 frozen corpus (700 + 248 rows, exported to
     * `assets/d13-corpus.json`) typed through the real engine. M7 changed the two
     * configurations to `typooff` / `typoon`, so they differ only in
     * `candidate_typo_prefix` while every other menu switch keeps the M6
     * baseline (`keyoff`): the single-candidate rate is then comparable with the
     * 66 measured before the change. Each row logs its candidate count and top
     * candidate so the rate and the top-1 conservation are computed offline.
     */
    @Test
    fun replayD13Corpus() = withEngine(timeoutMs = 1_500_000) {
        val corpus = InstrumentationRegistry.getInstrumentation().context.assets
            .open("d13-corpus.json").bufferedReader().use { JSONArray(it.readText()) }
        val configs = listOf(
            "typooff" to false,
            "typoon" to true,
        )
        Log.i(TAG, "REPLAY_START rows=${corpus.length()} configs=${configs.size}")
        for ((name, typoPrefix) in configs) {
            setRuntimeOption("candidate_prefix_diversity", true)
            setRuntimeOption("candidate_parse_repair", true)
            setRuntimeOption("short_correction", true)
            setRuntimeOption("candidate_key_repair", false)
            setRuntimeOption("candidate_typo_prefix", typoPrefix)
            delay(100)
            var singles = 0
            var skipped = 0
            var totalNanos = 0L
            for (index in 0 until corpus.length()) {
                val row = corpus.getJSONObject(index)
                val input = row.getString("input")
                val bucket = row.getString("bucket")
                val id = row.getString("id")
                clearComposition()
                if (!simulateKeySequence(input)) {
                    skipped++
                    Log.i(TAG, "REPLAY cfg=$name id=$id bucket=$bucket len=${input.length} skipped=1")
                    clearComposition()
                    continue
                }
                val started = System.nanoTime()
                val candidates = getCandidates(0, 40)
                totalNanos += System.nanoTime() - started
                if (candidates.size == 1) singles++
                val top = candidates.firstOrNull()?.text?.replace("\n", "\\n").orEmpty()
                Log.i(TAG, "REPLAY cfg=$name id=$id bucket=$bucket len=${input.length} count=${candidates.size} top=$top")
                clearComposition()
            }
            Log.i(
                TAG,
                "REPLAY_SUM cfg=$name rows=${corpus.length()} singles=$singles skipped=$skipped " +
                    "total_ms=${totalNanos / 1_000_000}",
            )
            setRuntimeOption("candidate_prefix_diversity", false)
            setRuntimeOption("candidate_parse_repair", false)
            setRuntimeOption("short_correction", false)
            setRuntimeOption("candidate_key_repair", false)
            setRuntimeOption("candidate_typo_prefix", false)
        }
    }

    /**
     * M8 acceptance: the first six texts of every D13 row, with the same switch
     * set as `replayD13Corpus`'s `typoon` config. The single-candidate count
     * cannot show whether a weak single character (握/沃 for `wo`) survived in
     * the visible strip, so the texts are logged and the unigram floor is
     * checked offline.
     */
    @Test
    fun dumpD13PrefixMenus() = withEngine(timeoutMs = 1_500_000) {
        val arguments = InstrumentationRegistry.getArguments()
        val limit = arguments.getString("limit")?.toIntOrNull() ?: 6
        val wide = arguments.getString("wide")?.toBoolean() ?: false
        val corpus = InstrumentationRegistry.getInstrumentation().context.assets
            .open("d13-corpus.json").bufferedReader().use { JSONArray(it.readText()) }
        setRuntimeOption("candidate_prefix_diversity", true)
        setRuntimeOption("candidate_parse_repair", true)
        setRuntimeOption("short_correction", true)
        setRuntimeOption("candidate_key_repair", false)
        setRuntimeOption("candidate_typo_prefix", true)
        setRuntimeOption("candidate_prefix_wide", wide)
        Log.i(TAG, "MENUDUMP_START rows=${corpus.length()} limit=$limit wide=$wide")
        delay(100)
        for (index in 0 until corpus.length()) {
            val row = corpus.getJSONObject(index)
            val input = row.getString("input")
            val id = row.getString("id")
            clearComposition()
            if (!simulateKeySequence(input)) {
                Log.i(TAG, "MENU6 id=$id input=$input skipped=1")
                clearComposition()
                continue
            }
            val candidates = getCandidates(0, limit)
            val texts = candidates.joinToString("|") { it.text.replace("\n", "\\n") }
            Log.i(TAG, "MENU6 id=$id input=$input count=${candidates.size} texts=$texts")
            clearComposition()
        }
        setRuntimeOption("candidate_prefix_diversity", false)
        setRuntimeOption("candidate_parse_repair", false)
        setRuntimeOption("short_correction", false)
        setRuntimeOption("candidate_typo_prefix", false)
        setRuntimeOption("candidate_prefix_wide", false)
    }

    /**
     * B-plan replay: the D13 corpus typed with the short-correction translator
     * off (`old`) and on (`new`), every other switch at the M6 baseline. M4
     * measured 190 top-1 fixes against 21 rows it pushed from right to wrong;
     * the identity gate must keep the first class (a typo no full spelling
     * produces) and drop the second (a legal spelling the engine can already
     * finish on its own).
     */
    @Test
    fun replayShortCorrectionCorpus() = withEngine(timeoutMs = 1_500_000) {
        val corpus = InstrumentationRegistry.getInstrumentation().context.assets
            .open("d13-corpus.json").bufferedReader().use { JSONArray(it.readText()) }
        val configs = listOf("old" to false, "new" to true)
        Log.i(TAG, "REPLAY_START rows=${corpus.length()} configs=${configs.size}")
        for ((name, shortCorrection) in configs) {
            setRuntimeOption("candidate_prefix_diversity", true)
            setRuntimeOption("candidate_parse_repair", true)
            setRuntimeOption("short_correction", shortCorrection)
            setRuntimeOption("short_correction_probe", true)
            setRuntimeOption("candidate_key_repair", false)
            setRuntimeOption("candidate_typo_prefix", false)
            delay(100)
            var singles = 0
            var skipped = 0
            var totalNanos = 0L
            for (index in 0 until corpus.length()) {
                val row = corpus.getJSONObject(index)
                val input = row.getString("input")
                val bucket = row.getString("bucket")
                val id = row.getString("id")
                clearComposition()
                if (!simulateKeySequence(input)) {
                    skipped++
                    Log.i(TAG, "REPLAY cfg=$name id=$id bucket=$bucket len=${input.length} skipped=1")
                    clearComposition()
                    continue
                }
                val started = System.nanoTime()
                val candidates = getCandidates(0, 40)
                totalNanos += System.nanoTime() - started
                if (candidates.size == 1) singles++
                val top = candidates.firstOrNull()?.text?.replace("\n", "\\n").orEmpty()
                Log.i(TAG, "REPLAY cfg=$name id=$id bucket=$bucket len=${input.length} count=${candidates.size} top=$top")
                clearComposition()
            }
            Log.i(
                TAG,
                "REPLAY_SUM cfg=$name rows=${corpus.length()} singles=$singles skipped=$skipped " +
                    "total_ms=${totalNanos / 1_000_000}",
            )
            setRuntimeOption("candidate_prefix_diversity", false)
            setRuntimeOption("candidate_parse_repair", false)
            setRuntimeOption("short_correction", false)
            setRuntimeOption("candidate_key_repair", false)
            setRuntimeOption("candidate_typo_prefix", false)
        }
    }

    /**
     * M5 replay: the D13 rows typed with one neighbouring-key substitution.
     * The frozen corpus records what the user meant, so injecting a typical
     * slip (i to j, a to s, ...) measures whether a one-key repair can win the
     * first slot back. Both switch states run over the same derived spellings.
     */
    @Test
    fun replayNeighbourTypoCorpus() = withEngine(timeoutMs = 1_800_000) {
        val corpus = InstrumentationRegistry.getInstrumentation().context.assets
            .open("d13-corpus.json").bufferedReader().use { JSONArray(it.readText()) }
        for (config in listOf("off" to false, "on" to true)) {
            setRuntimeOption("candidate_key_repair", config.second)
            delay(100)
            var hits = 0
            var single = 0
            var skipped = 0
            var changed = 0
            for (index in 0 until corpus.length()) {
                val row = corpus.getJSONObject(index)
                val typo = neighbourTypo(row.getString("input")) ?: continue
                val target = row.getString("target")
                val id = row.getString("id")
                clearComposition()
                if (!simulateKeySequence(typo)) {
                    skipped++
                    continue
                }
                val candidates = getCandidates(0, 40)
                if (candidates.size == 1) single++
                val top = candidates.firstOrNull()?.text?.replace("\n", "\\n").orEmpty()
                if (top.isNotEmpty() && (top == target || top.startsWith(target) || target.startsWith(top))) hits++
                if (top != target) changed++
                Log.i(TAG, "TYPOREPLAY cfg=${config.first} id=$id typo=$typo target=$target count=${candidates.size} top=$top")
                clearComposition()
            }
            Log.i(
                TAG,
                "TYPOREPLAY_SUM cfg=${config.first} hits=$hits singles=$single skipped=$skipped notTarget=$changed",
            )
            setRuntimeOption("candidate_key_repair", false)
        }
    }

    /** First letter of the input that has a keyboard neighbour, replaced by it. */
    private fun neighbourTypo(input: String): String? {
        val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val offsets = doubleArrayOf(0.0, 0.25, 0.75)
        fun position(ch: Char): Pair<Double, Double>? {
            for ((row, letters) in rows.withIndex()) {
                val column = letters.indexOf(ch)
                if (column >= 0) return column.toDouble() to offsets[row]
            }
            return null
        }
        for (index in input.indices) {
            val ch = input[index]
            val origin = position(ch) ?: continue
            for (row in rows) {
                for (candidate in row) {
                    if (candidate == ch) continue
                    val there = position(candidate) ?: continue
                    val dx = origin.first - there.first
                    val dy = origin.second - there.second
                    if (dx * dx + dy * dy <= 2.5625) {
                        return input.substring(0, index) + candidate + input.substring(index + 1)
                    }
                }
            }
        }
        return null
    }

    private companion object {
        const val TAG = "CandidateMenuProbe"
        val INPUTS = listOf(
            "wozhidaole",
            "wozhidao",
            "wodeshijiekaishixaixue",
            "wodeshijieksixiaxue",
            "nihaoma",
            "jintiantianqihenhao",
            "mingtianwoyaoqubeijing",
            "xianzai",
            "daonizhelimaiyige",
            "daonizjelimaiyige",
        )
        // D13 short-correction inputs: 4-7 letters, where the index translator runs.
        val SHORT_INPUTS = listOf("xisn", "zaijian", "shengri", "zhonggu", "xueshen", "shijian", "wodema")
        // 8-11 letter typo rows that the old seven-letter cap left to the engine.
        val EXTENDED_INPUTS = listOf(
            "mingtiian" to "明天",
            "guangzzhou" to "广州",
            "shuijaio" to "睡觉",
            "weishenmr" to "为什么",
            "zhonggup" to "中国",
            "xunxianshi" to "虚拟现实",
        )
        // M2 rows: every syllable of the typo is legal, so only a swap explains it.
        val PARSE_REPAIR_INPUTS = listOf(
            "mingtianwoyaoqubiejing" to "明天我要去北京",
            "womietianzaoshang" to "我每天早上",
        )
        // Legal spellings the engine already reads correctly: no repair allowed.
        val PARSE_REPAIR_CONTROLS = listOf(
            "wozhidaole",
            "jintiantianqihenhao",
            "nihaoma",
            "wodeshijiekaishixaixue",
            "xianzai",
        )
        // Branch map for the repair path: which Lua branch produced the menu.
        val BRANCH_INPUTS = listOf(
            "wozhidaole",
            "wodeshijiekaishixaixue",
            "wodeshijieksixiaxue",
            "nihaoma",
            "daonizhelimaiyige",
        )
    }
}


