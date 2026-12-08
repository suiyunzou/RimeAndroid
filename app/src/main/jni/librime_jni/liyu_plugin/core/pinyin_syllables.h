// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

namespace rime::liyu {

struct SyllableAnalysis {
  bool valid = false;
  bool has_invalid_span = false;
  bool complete = false;
  bool incomplete_tail = false;
  // prefix[i] == -1 means unreachable; 0 <= i <= input.size(), input.size() <= 80.
  int8_t prefix[81];
  size_t input_len = 0;
  std::vector<size_t> vertices;  // 0-based byte offsets: {0, ..., input_len}
};

struct SyllableProbe {
  std::string spelling;
  double score;
};

// One candidate re-spelling of a whole input, with the accumulated cost of the
// repairs it needs. Cost is on the same scale as the rest of the repair path:
// a substitution is 0 / 1 / 4 depending on the key distance, an inserted,
// dropped or transposed letter is 2.
struct RepairVariant {
  std::string spelling;
  int cost = 0;
};

// One letter the touch layer proposes changing, with the reason priced on the
// same scale as `RepairVariant::cost`: hundredths of one repair point, so
// `kTouchCostCap` (100) is exactly one near substitution (`kRepairSubstNear`).
//
// The evidence is sparse positive evidence: an absent entry means "fall back to
// the geometry", never "this letter is confirmed correct".  It can only reorder
// variants that cost the same, so it can never make the geometric budget accept
// something the keyboard did not already reach.
struct TouchLetterCost {
  size_t index = 0;    // 0-based letter position, < kMaxInput
  char typed = 0;      // what `input` has there, so stale evidence cannot credit
  char alternate = 0;  // the neighbour the touch layer proposes
  int cost = 1;        // 1..kTouchCostCap
};
// Same bound as `LiyuPinyinBatchProcessor`'s RepairEdge: the two most recent
// confirmed edge taps.  Not a tunable window - the processor already truncates
// to two, so a third entry could never arrive.
constexpr size_t kTouchEvidenceMax = 2;
constexpr int kTouchCostCap = 100;

class PinyinSyllables {
 public:
  static bool IsSyllable(std::string_view value);
  static bool IsStandalone(std::string_view value);
  static bool IsRegularSyllable(std::string_view value);
  static bool IsKeyboardNeighbor(char from, char to);
  static double KeyDistance(char a, char b);
  // Does `reading` explain `typed` without a far key substitution?
  //
  // Same scale as the repair path (`kRepairSubstNear` / `kRepairSubstFar` /
  // `kRepairIndel` / `kRepairTranspose`), but a far substitution is forbidden
  // rather than merely expensive: a typo is a key the finger actually reached,
  // and no finger reaches `l` when the user aimed at `b`.  Insertions, deletions
  // and transpositions keep their cost of two, so a reading that only leaves
  // letters out (`bihao` for `bihaoma`) still passes.
  static bool IsLocalReading(std::string_view typed, std::string_view reading);
  static std::string_view NeighborsOf(char ch);
  static SyllableAnalysis Analyze(std::string_view input);
  static bool HasInvalidSpan(std::string_view input);
  static std::vector<std::string> Probes(std::string_view input,
                                         const SyllableAnalysis& analysis,
                                         size_t max_count,
                                         bool allow_legal_variant);
  // Cheapest complete re-spelling of `input`, followed by one variant per single
  // repair it contains. An input that already splits into legal syllables yields
  // nothing at cost 0, so a clean string never produces a variant.
  //
  // `evidence` is the touch layer's per-letter suspicion.  It is a tie-break
  // inside one geometric cost band and never enters `cost`, so the budget and the
  // query ladder keep their meaning.  An empty vector must be indistinguishable
  // from the previous two-argument call: that is the backward-compatibility
  // contract for old clients that send no cost.
  static std::vector<RepairVariant> RepairVariants(
      std::string_view input,
      size_t max_count,
      const std::vector<TouchLetterCost>& evidence = {});
  static bool WordEdge(std::string_view input, size_t first_zero_based, size_t last_exclusive);
};

}  // namespace rime::liyu
