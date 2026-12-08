// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_GRAMMAR_BEAM_CHAR_GRAMMAR_H_
#define RIME_LIYU_GRAMMAR_BEAM_CHAR_GRAMMAR_H_

#include <memory>
#include <string>

#include <rime/gear/grammar.h>

#include "core/char_grammar_model.h"

namespace rime {

class Config;

namespace liyu {

// Grammar used by `Poet` when a schema preset asks for it by name.
//
// The word graph is scored by librime-octagram, which only knows word
// collocations; a near-miss syllable path therefore loses to a fluent-looking
// but wrong reading before the sentence ever reaches the menu.  This composite
// keeps octagram's verdict and adds a weighted character-trigram increment for
// the word being appended, so the search itself prefers the reading that reads
// better character by character.  Both terms are additive over the same word
// sequence, so the result is still a plain score the beam can compare.
//
// Two configuration keys live in the schema root (`grammar:`), not in the
// preset, because `Grammar::Component::Create` only receives the root config:
//   grammar/model         character model id, default "char-grammar"
//   grammar/delta_weight  lambda; 0 (the default) keeps octagram's verdict
//                         byte for byte and never loads the model
class LiyuBeamCharGrammar : public Grammar {
 public:
  explicit LiyuBeamCharGrammar(Config* config);
  ~LiyuBeamCharGrammar() override = default;

  double Query(const std::string& context,
               const std::string& word,
               bool is_rear) override;

 private:
  std::shared_ptr<const CharGrammarModel> Model();

  the<Grammar> base_;  // librime-octagram, may be null when not registered
  std::shared_ptr<const CharGrammarModel> model_;
  std::string model_id_ = "char-grammar";
  std::string model_path_;
  std::string load_error_;
  bool load_attempted_ = false;
  double delta_weight_ = 0.0;
};

}  // namespace liyu
}  // namespace rime

#endif  // RIME_LIYU_GRAMMAR_BEAM_CHAR_GRAMMAR_H_
