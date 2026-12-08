// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_CORE_CHAR_GRAMMAR_MODEL_H_
#define RIME_LIYU_CORE_CHAR_GRAMMAR_MODEL_H_

#include <cstdint>
#include <memory>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace rime::liyu {

// Character trigram language model over the RRCM01 container written by
// scripts/train-char-grammar/train.py.
//
// The container stores raw counts plus a sorted codepoint table; the scoring
// policy lives here.  Records are (id, id, count) over ids that index the
// sorted codepoint table, so every lookup is a binary search over a strictly
// increasing array: no hash table is stored, therefore a verified file cannot
// return a colliding score.  The file is mapped read-only; resident memory is
// bounded by the mapped pages actually touched.
class CharGrammarModel {
 public:
  struct Score {
    double log_prob = 0.0;  // natural log, summed over Han characters
    size_t count = 0;       // number of Han characters that were scored
  };

  // Interpolation constants: fixed by the trainer, recorded in its report.
  static constexpr double kAlpha2 = 16.0;
  static constexpr double kAlpha3 = 8.0;
  static constexpr double kUnigramAlpha = 0.1;

  // Returns nullptr and fills `error` when the file is missing, truncated or
  // breaks an invariant.  Callers must treat every failure as "no model".
  static std::shared_ptr<const CharGrammarModel> Load(const std::string& path,
                                                      std::string* error);

  // Same as Load, but one mapping is shared by every caller that asks for the
  // same path: the re-rank filter and the sentence beam both need the model, and
  // a second map of a 36 MB file costs address space for no benefit.  A failed
  // load is not cached, so a model deployed later is picked up on the next call.
  static std::shared_ptr<const CharGrammarModel> LoadShared(
      const std::string& path,
      std::string* error);

  ~CharGrammarModel();
  CharGrammarModel(const CharGrammarModel&) = delete;
  CharGrammarModel& operator=(const CharGrammarModel&) = delete;

  Score ScoreText(std::string_view text) const;

  // Sum of lnP for the Han characters of `word`, conditioned on the trailing up
  // to two Han characters of `context`.  This is the increment the sentence
  // search needs: it scores a word the same way ScoreText scores it inside the
  // full sentence, without re-reading the part of the sentence that is already
  // committed to the line.  Non-Han characters end the conditioning run exactly
  // as ScoreText does, so a word with no Han character contributes 0.
  double DeltaLogProb(std::string_view context, std::string_view word) const;

  // Interpolated probability of `ch` given the last up to two characters of
  // `history` (which may be shorter).  Exposed for golden tests.
  double Probability(std::string_view history, std::string_view ch) const;

  size_t char_count() const { return codepoints_.size(); }
  size_t bigram_count() const { return n_bigram_; }
  size_t trigram_count() const { return n_trigram_; }
  uint64_t total_unigrams() const { return total_unigrams_; }
  size_t size_bytes() const { return size_bytes_; }

 private:
  CharGrammarModel() = default;

  uint32_t Count(uint32_t c1, uint32_t c2) const;
  uint32_t Count(uint32_t c1, uint32_t c2, uint32_t c3) const;
  uint64_t BigramTotal(uint32_t c1) const;
  uint64_t ContextTotal(uint32_t c1, uint32_t c2) const;
  double UnigramProbability(uint32_t codepoint) const;
  double ProbabilityForIds(const uint32_t* history,
                           size_t history_size,
                           uint32_t target) const;
  bool IdOf(uint32_t codepoint, uint32_t* id) const;

  std::vector<uint32_t> codepoints_;  // sorted by codepoint; id == index
  std::vector<uint64_t> uni_;         // per-id unigram count
  std::vector<uint32_t> bi_totals_;   // per-id sum of retained bigram counts
  std::unordered_map<uint32_t, uint32_t> id_by_codepoint_;
  const uint8_t* bigrams_ = nullptr;
  const uint8_t* trigrams_ = nullptr;
  size_t n_bigram_ = 0;
  size_t n_trigram_ = 0;
  uint64_t total_unigrams_ = 0;
  size_t size_bytes_ = 0;
  int fd_ = -1;
  uint8_t* map_ = nullptr;
  size_t map_size_ = 0;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_CORE_CHAR_GRAMMAR_MODEL_H_
