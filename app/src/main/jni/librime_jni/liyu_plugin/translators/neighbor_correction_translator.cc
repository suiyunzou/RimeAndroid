// SPDX-License-Identifier: GPL-3.0-or-later
#include "translators/neighbor_correction_translator.h"

#include <algorithm>
#include <cstdlib>
#include <string>
#include <string_view>
#include <vector>

#include <rime/candidate.h>
#include <rime/common.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/segmentation.h>
#include <rime/translation.h>

#include "core/compatibility_matcher.h"
#include "core/pinyin_normalizer.h"
#include "core/pinyin_syllables.h"

namespace rime::liyu {

namespace {

constexpr size_t kMinInput = 3;
constexpr size_t kMaxInput = 80;
constexpr size_t kMaxCandidates = 32;
constexpr size_t kMaxLengthDelta = 3;

bool IsValidInput(std::string_view input) {
  if (input.empty() || input.size() > kMaxInput) {
    return false;
  }
  for (char ch : input) {
    const bool lower = ch >= 'a' && ch <= 'z';
    if (!lower && ch != '\'') {
      return false;
    }
  }
  return true;
}

bool AllLowerAscii(std::string_view text) {
  if (text.empty()) {
    return false;
  }
  for (char ch : text) {
    if (ch < 'a' || ch > 'z') {
      return false;
    }
  }
  return true;
}

// Longest common subsequence length on two short ASCII strings.
//
// Fixed-size rows: this runs once per candidate the channel offers, and the input
// is bounded by kMaxInput, so there is no reason to allocate.
size_t CommonLetters(std::string_view a, std::string_view b) {
  if (a.empty() || b.empty()) {
    return 0;
  }
  const size_t n = b.size();
  if (a.size() > kMaxInput || n > kMaxInput) {
    return 0;
  }
  size_t previous[kMaxInput + 1] = {};
  size_t current[kMaxInput + 1] = {};
  for (size_t i = 1; i <= a.size(); ++i) {
    for (size_t j = 1; j <= n; ++j) {
      current[j] = (a[i - 1] == b[j - 1])
                       ? previous[j - 1] + 1
                       : std::max(previous[j], current[j - 1]);
    }
    for (size_t j = 0; j <= n; ++j) {
      previous[j] = current[j];
      current[j] = 0;
    }
  }
  return previous[n];
}

// Per-letter counts of one string, used as a cheap upper bound on its LCS with
// another string.  `sum over letters of min(count_a, count_b)` is a strict upper
// bound on the longest common subsequence, and it costs O(len) instead of the
// O(len^2) of the DP in CommonLetters.
struct LetterCounts {
  size_t count[26] = {};

  static LetterCounts Of(std::string_view text) {
    LetterCounts counts;
    for (char ch : text) {
      if (ch >= 'a' && ch <= 'z') {
        ++counts.count[ch - 'a'];
      }
    }
    return counts;
  }

  size_t UpperBoundFor(std::string_view other) const {
    size_t other_count[26] = {};
    for (char ch : other) {
      if (ch >= 'a' && ch <= 'z') {
        ++other_count[ch - 'a'];
      }
    }
    size_t total = 0;
    for (size_t i = 0; i < 26; ++i) {
      total += std::min(count[i], other_count[i]);
    }
    return total;
  }
};

// Does the reading spell the keys the user typed?
//
// `compact != original_` alone is not that test.  The fuzzy channel behind this
// translator also matches a dictionary spelling whose syllables were only
// *initialled* in the input, and the fat client hands back the full reading of
// that spelling: `bihaoma` -> `bú shì nà` folds to `bushina`, which differs from
// the typed keys in 5 of 7 letters because `shì` and `nà` were never typed at
// all.  Tagging that as a correction is what put a 简拼 row in the row-2 slot and
// buried `你好吗`.
//
// Letter counts do not separate the two (`bushina` and the genuine `nihaoma` are
// both 7 letters), and neither does a plain edit distance (a long sentence with
// three independent slips is genuinely 4-6 edits away).  What does separate them
// is how much of the typed string survives *in order*: a typo keeps most of it
// (`nihaoma` 6/7, the 32-key sentence 26/30), while a 简拼 reading keeps only the
// initials that happened to line up (`bushina` 3/7, `lishile` 2/7).  Two thirds is
// the threshold; every genuine rewrite measured here is at 0.71 or above and every
// abbreviated one at 0.57 or below.
bool SpellsTypedKeys(std::string_view compact,
                     std::string_view original,
                     const LetterCounts& original_counts) {
  if (original.empty()) {
    return false;
  }
  // If even the frequency bound cannot reach two thirds, the DP cannot either:
  // LCS <= bound, so 3 * LCS <= 3 * bound < 2 * len(original).  Skipping the DP
  // here is an exact shortcut, not a different rule.
  if (3 * original_counts.UpperBoundFor(compact) < 2 * original.size()) {
    return false;
  }
  return 3 * CommonLetters(compact, original) >= 2 * original.size();
}

// clean_neighbor_correction.lua func(): at most 32 candidates reach the menu.
class NeighborCorrectionTranslation : public Translation {
 public:
  NeighborCorrectionTranslation(an<Translation> translation,
                                std::string input,
                                std::string original,
                                bool probe)
      : translation_(std::move(translation)),
        input_(std::move(input)),
        original_(std::move(original)),
        original_counts_(LetterCounts::Of(original_)),
        probe_(probe) {
    Advance();
  }

  bool Next() override {
    if (exhausted()) {
      return false;
    }
    current_.reset();
    Advance();
    return true;
  }

  an<Candidate> Peek() override {
    if (exhausted()) {
      return nullptr;
    }
    return current_;
  }

 private:
  void Advance() {
    for (;;) {
      if (count_ >= kMaxCandidates || !translation_ ||
          translation_->exhausted()) {
        current_.reset();
        set_exhausted(true);
        return;
      }
      an<Candidate> candidate = translation_->Peek();
      translation_->Next();
      while (!candidate && translation_ && !translation_->exhausted()) {
        candidate = translation_->Peek();
        translation_->Next();
      }
      if (!candidate) {
        current_.reset();
        set_exhausted(true);
        return;
      }

      // Preserve genuine Phrase objects and their learning/spelling metadata.
      // The final uniquifier removes overlap with normal exact candidates.
      const std::string spelling = candidate->comment();
      const std::string compact = FoldToneAndCompact(spelling);
      if (compact != original_ && AllLowerAscii(compact) &&
          std::abs(static_cast<long>(compact.size()) -
                   static_cast<long>(original_.size())) <=
              static_cast<long>(kMaxLengthDelta)) {
        // Locality gate.  The corrector prices a substitution at 4 when the two
        // letters are not neighbours on the keyboard, but its budget counts how
        // many places were changed, not what they cost - so one far substitution
        // rides along and the menu offers a row the user never typed (`bihaoma`
        // -> `里号码` via `b`->`l`).  A correction may rewrite a key only to a
        // key the same finger reaches; leaving letters out is still allowed, so
        // a truncated reading survives.  A refused row is dropped here, before
        // it can take a menu slot, and the loop moves on to the next one.
        if (!PinyinSyllables::IsLocalReading(original_, compact)) {
          if (probe_) {
            LOG(INFO) << "NEIGHBOR_LOCALITY_REJECT\t" << input_ << "->"
                      << compact << "\t" << candidate->text();
          }
          continue;
        }
        ++count_;
        // `⁣local:correction|<typed>|<reading>`, exactly as the app's
        // `CorrectionPresentation.parse` reads it: the reading (this row's own
        // spelling) is the third field, so `ExtractSpelling` still returns the
        // same letters and `char_grammar_filter::ReadingLetters` still counts
        // them.  `MarkCorrectionComment` keeps the guard against a second prefix
        // on a row that already carries one.
        const std::string comment = MarkCorrectionComment(input_, spelling);
        // Same comment either way, so the row keeps its place in the menu and its
        // "not an exact reading" classification; only the type says whether the row
        // is allowed to represent the corrected sentence in row 2.
        const bool spells = SpellsTypedKeys(compact, original_, original_counts_);
        current_ = New<ShadowCandidate>(candidate,
                                        spells ? "neighbor_correction"
                                               : "abbrev_reading",
                                        candidate->text(), comment, false);
        // Provenance trail: a run needs a way to tell which channel offered a row
        // and which rule classified it.
        if (probe_) {
          LOG(INFO) << "NEIGHBOR_CORRECTION\t" << input_ << "->" << compact
                    << "\t" << candidate->text() << "\t"
                    << (spells ? "typo" : "abbrev");
        }
      } else {
        ++count_;
        current_ = std::move(candidate);
      }
      set_exhausted(false);
      return;
    }
  }

  an<Translation> translation_;
  std::string input_;
  std::string original_;
  LetterCounts original_counts_;
  an<Candidate> current_;
  bool probe_ = false;
  size_t count_ = 0;
};

}  // namespace

LiyuNeighborCorrectionTranslator::LiyuNeighborCorrectionTranslator(
    const Ticket& ticket)
    : Translator(ticket) {
  translator_ =
      CompatibilityMatcher::CreateSubTranslator(engine_, "smart_corrector",
                                                "script_translator");
}

LiyuNeighborCorrectionTranslator::~LiyuNeighborCorrectionTranslator() {
  translator_.reset();
}

an<Translation> LiyuNeighborCorrectionTranslator::Query(
    const string& input,
    const Segment& segment) {
  if (!engine_ || !engine_->context()) {
    return nullptr;
  }
  Context* ctx = engine_->context();
  if (!ctx->get_option("smart_correction") || ctx->get_option("ascii_mode") ||
      ctx->get_option("smart_sensitive_input") || !translator_ ||
      input.size() < kMinInput || input.size() > kMaxInput ||
      !IsValidInput(input)) {
    return nullptr;
  }
  // This used to be an opt-in channel behind `candidate_key_repair`: a near-miss
  // key on a long sentence still parses as a sequence of valid syllables, so
  // there is no cheap "does it need repair" test, and the corrector widens the
  // syllable graph on every keystroke.  That switch no longer exists - the
  // shipped app pushed it on and `smart_correction` is the switch a user can
  // actually reach - and gating here as well made the whole correction channel
  // disappear the moment the option stopped being pushed.
  an<Translation> translation = translator_->Query(input, segment);
  if (!translation) {
    return nullptr;
  }
  std::string original;
  original.reserve(input.size());
  for (char ch : input) {
    if (ch != '\'') {
      original.push_back(ch);
    }
  }
  return New<NeighborCorrectionTranslation>(std::move(translation), input,
                                            std::move(original),
                                            ctx->get_option("strict_local_repair_probe"));
}

}  // namespace rime::liyu
