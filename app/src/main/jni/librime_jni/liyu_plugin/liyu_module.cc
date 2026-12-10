// SPDX-License-Identifier: GPL-3.0-or-later
// Native replacement for the fifteen shipped Lua scripts.  The module is
// compiled straight into librime_jni.so and registered from
// rime_jni.cc:declare_librime_module_dependencies().
#include <rime/component.h>
#include <rime/registry.h>
#include <rime_api.h>

#include "filters/char_grammar_filter.h"
#include "filters/correction_context_filter.h"
#include "filters/correction_evidence_filter.h"
#include "filters/correction_marker_filter.h"
#include "filters/correction_ranker_filter.h"
#include "filters/emoji_gate_filter.h"
#include "grammar/beam_char_grammar.h"
#include "processors/mixed_caps_processor.h"
#include "processors/local_rule_processor.h"
#include "processors/number_memory_processor.h"
#include "processors/pinyin_batch_processor.h"
#include "segmentors/local_rule_segmentor.h"
#include "segmentors/mixed_caps_segmentor.h"
#include "translators/local_dictionary_translator.h"
#include "translators/local_rule_translator.h"
#include "translators/mixed_caps_translator.h"
#include "translators/neighbor_correction_translator.h"
#include "translators/number_memory_translator.h"
#include "translators/strict_local_repair_translator.h"

namespace {

void rime_liyu_initialize() {
  using namespace rime;
  using namespace rime::liyu;

  LOG(INFO) << "registering components from module 'liyu'.";
  Registry& registry = Registry::instance();

  // filters
  registry.Register("liyu_emoji_gate", new Component<LiyuEmojiGateFilter>);
  registry.Register("liyu_correction_evidence",
                    new Component<LiyuCorrectionEvidenceFilter>);
  registry.Register("liyu_correction_ranker",
                    new Component<LiyuCorrectionRankerFilter>);
  registry.Register("liyu_correction_context",
                    new Component<LiyuCorrectionContextFilter>);
  // Must stay last in `engine/filters`: it is the only component that writes the
  // correction header into rows another channel produced, and every filter that
  // reads the spelling has to see the comment before that happens.
  registry.Register("liyu_correction_marker",
                    new Component<LiyuCorrectionMarkerFilter>);
  registry.Register("liyu_char_grammar",
                    new Component<LiyuCharGrammarFilter>);

  // grammars
  // Selected per translator by `<name_space>/grammar/component`; the lookup
  // itself is applied to librime by cmake/LiyuPoetGrammar.cmake.
  registry.Register("liyu_beam_char_grammar",
                    new Component<LiyuBeamCharGrammar>);

  // translators
  registry.Register("liyu_strict_local_repair",
                    new Component<LiyuStrictLocalRepairTranslator>);
  registry.Register("liyu_mixed_caps_translator",
                    new Component<LiyuMixedCapsTranslator>);
  registry.Register("liyu_local_dictionary",
                    new Component<LiyuLocalDictionaryTranslator>);
  registry.Register("liyu_local_rules",
                    new Component<LiyuLocalRulesTranslator>);
  registry.Register("liyu_neighbor_correction",
                    new Component<LiyuNeighborCorrectionTranslator>);
  registry.Register("liyu_number_memory",
                    new Component<LiyuNumberMemoryTranslator>);

  // processors
  registry.Register("liyu_pinyin_batch",
                    new Component<LiyuPinyinBatchProcessor>);
  registry.Register("liyu_mixed_caps_processor",
                    new Component<LiyuMixedCapsProcessor>);
  registry.Register("liyu_number_memory_processor",
                    new Component<LiyuNumberMemoryProcessor>);
  registry.Register("liyu_local_rules_processor",
                    new Component<LiyuLocalRulesProcessor>);

  // segmentors
  registry.Register("liyu_local_rules_segmentor",
                    new Component<LiyuLocalRulesSegmentor>);
  registry.Register("liyu_mixed_caps_segmentor",
                    new Component<LiyuMixedCapsSegmentor>);
}

void rime_liyu_finalize() {}

}  // namespace

RIME_REGISTER_MODULE(liyu)
