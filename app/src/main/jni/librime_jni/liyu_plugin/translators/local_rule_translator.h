// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_TRANSLATORS_LOCAL_RULE_TRANSLATOR_H_
#define RIME_LIYU_TRANSLATORS_LOCAL_RULE_TRANSLATOR_H_

#include <rime/translator.h>

namespace rime::liyu {

// Surfaces the user's own 「本地规则」 as candidates:
//
//   * `shortcut` rows of `clean_local_rules.tsv`: typing the trigger yields the
//     values the user set for it, in file order;
//   * `clean_email_domains.txt`: typing `@` (optionally followed by a prefix)
//     yields `@domain` candidates.
//
// `next` rows are a post-commit recommendation, so they are deliberately not
// served here: a translator runs before the commit exists.
class LiyuLocalRulesTranslator : public Translator {
 public:
  explicit LiyuLocalRulesTranslator(const Ticket& ticket);
  ~LiyuLocalRulesTranslator() override;

  an<Translation> Query(const string& input, const Segment& segment) override;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_TRANSLATORS_LOCAL_RULE_TRANSLATOR_H_
