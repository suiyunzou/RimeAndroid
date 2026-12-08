// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_CORE_RANKER_MODEL_H_
#define RIME_LIYU_CORE_RANKER_MODEL_H_

#include <cstdint>
#include <string_view>

namespace rime::liyu {

// O(log N) read-only lookups over the compiled .rodata tables.  The tables are
// generated from clean_correction_ranker_model.lua by
// scripts/compile_ranker_model.py, so the scores here are bit-identical to the
// Lua provenance and no parsing happens at engine start-up.
class RankerModel {
 public:
  static double UnknownScore();
  static bool HasUnigrams();
  static bool LookupUnigram(uint32_t cp, double* out_score);
  static bool LookupBigram(uint32_t cp1, uint32_t cp2, double* out_score);
  // Matches clean_correction_ranker_model usage in strict_local_repair.lua:
  // a direct single-character hit wins, otherwise the mean of the character
  // scores with UnknownScore() standing in for absent characters.  Returns
  // false only for an empty text.
  static bool PrefixWeight(std::string_view text, double* out_weight);
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_CORE_RANKER_MODEL_H_
