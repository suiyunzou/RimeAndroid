// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_FILTERS_CHAR_GRAMMAR_FILTER_H_
#define RIME_LIYU_FILTERS_CHAR_GRAMMAR_FILTER_H_

#include <memory>
#include <string>

#include <rime/filter.h>
#include <rime/gear/filter_commons.h>

#include "core/char_grammar_model.h"

namespace rime::liyu {

// Re-ranks whole-sentence candidates with a character trigram model.
//
// The word-level grammar (librime-octagram) already picks the sentence that
// maximises word collocations; this filter answers the layer above it: among
// the sentences the engine produced, which one reads better character by
// character.
//
// Row 1 belongs to the exact channel, unconditionally: the character model never
// re-picks it.  A sentence produced by the near-miss repair channel takes row 2
// whenever one that consumes the whole input could be scored.
class LiyuCharGrammarFilter : public Filter, TagMatching {
 public:
  explicit LiyuCharGrammarFilter(const Ticket& ticket);
  ~LiyuCharGrammarFilter() override = default;

  an<Translation> Apply(an<Translation> translation,
                        CandidateList* candidates) override;

  bool AppliesToSegment(Segment* segment) override {
    return TagsMatch(segment);
  }

 private:
  std::shared_ptr<const CharGrammarModel> Model();

  std::string model_id_ = "char-grammar";
  std::string model_path_;
  std::string load_error_;
  bool load_attempted_ = false;
  std::shared_ptr<const CharGrammarModel> model_;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_FILTERS_CHAR_GRAMMAR_FILTER_H_
