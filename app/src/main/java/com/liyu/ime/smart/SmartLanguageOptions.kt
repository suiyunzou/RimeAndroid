// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

import com.liyu.core.RimeApi

/** Runtime options in the shipped Wanxiang schema; no destructive schema replacement. */
object SmartLanguageOptions {
    suspend fun apply(api: RimeApi, prefs: SmartInputPrefs) {
        api.setRuntimeOption("emoji", prefs.candidateEmoji)
        api.setRuntimeOption("smart_correction", prefs.correction)
        // Diagnostics only. The ranker and context filters are compiled but mounted in no
        // engine/filters list, so these two never reorder the menu; they only switch the
        // evidence record that `liyu_correction_evidence` emits. Keep pushing them so the
        // device tests keep covering both polarities.
        api.setRuntimeOption("experimental_candidate_ranker", prefs.experimentalRanker)
        api.setRuntimeOption("experimental_correction_context", prefs.contextCorrection)
        // Menu-shaping options the schema declares with reset 0, so the app, not the
        // deployment reset, owns their default.
        //
        // `candidate_prefix_diversity`, `candidate_parse_repair`,
        // `candidate_key_repair`, `candidate_typo_prefix` and `short_correction`
        // used to be pushed here. The S4 ablation measured all five at zero
        // (scratch/20261130-s4/findings.md), their paths are gone, and the one
        // repair switch that survives is `strict_local_repair_disabled`, which the
        // engine reads directly.
        // Whole-sentence re-rank by the character trigram model. Same class of bug as
        // `short_correction` was: the switch existed in the schema with reset 0 and nothing
        // ever set it, so the correction channel's sentence sat outside the first page on
        // every real device. Pushing it is what keeps an explicit user choice working; the
        // default is off again since 2026-12-10 (see SmartInputPrefs.charGrammarRerank),
        // so a fresh install no longer gets a repaired sentence pinned at row 2.
        api.setRuntimeOption("char_grammar_rerank", prefs.charGrammarRerank)
        // Touch evidence (S5): the producer computes the per-letter cost, but the
        // engine owns the decision, so both sides read this one switch. Off by
        // default; see SmartInputPrefs.strictRepairTouch for why.
        api.setRuntimeOption("strict_repair_touch", prefs.strictRepairTouch)
        api.setRuntimeOption("correction_diagnostics", prefs.correctionDiagnostics)
    }

    /**
     * Which runtime switch each shipped schema uses to spell Chinese characters one way or the
     * other. There are two families and the polarity differs, so a single name cannot serve all:
     *
     * * `traditionalization` — 万象全拼, `simplifier@traditionalize` with `opencc_config: s2t`.
     *   Turned on it writes traditional characters.
     * * `simplification` — 朙月拼音, the stock `simplifier` (t2s). Turned on it writes simplified
     *   characters, so the meaning of the switch is inverted.
     * * `zh_simp` — 朙月拼音·简化字, whose `simplifier` block renames the option. Using
     *   `simplification` here found no switch at all and silently did nothing, which is why the
     *   简繁 key appeared dead on that schema.
     */
    private data class Switch(val option: String, val simplifiedWhenOn: Boolean)

    private fun switchOf(schemaId: String): Switch? = when {
        schemaId.startsWith("wanxiang") -> Switch("traditionalization", simplifiedWhenOn = false)
        schemaId.startsWith("luna_pinyin_simp") || schemaId.startsWith("rime_ice") -> Switch("zh_simp", simplifiedWhenOn = true)
        schemaId.startsWith("luna_pinyin") -> Switch("simplification", simplifiedWhenOn = true)
        else -> null
    }

    fun optionName(schemaId: String): String? = switchOf(schemaId)?.option

    fun isTraditional(schemaId: String, optionEnabled: Boolean): Boolean? =
        switchOf(schemaId)?.let { optionEnabled xor it.simplifiedWhenOn }

    suspend fun setTraditional(api: RimeApi, change: SpaceKeyLabel.ScriptChange) {
        check(api.schemaCached.schemaId == change.schemaId) { "输入方案已切换，请重试" }
        val switch = checkNotNull(switchOf(change.schemaId))
        val enabled = change.traditional xor switch.simplifiedWhenOn
        api.setRuntimeOption(switch.option, enabled)
        check(api.getRuntimeOption(switch.option) == enabled) { "无法切换简繁" }
    }
}
