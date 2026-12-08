// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_TRANSLATORS_NUMBER_MEMORY_TRANSLATOR_H_
#define RIME_LIYU_TRANSLATORS_NUMBER_MEMORY_TRANSLATOR_H_

#include <rime/translator.h>

namespace rime::liyu {

// Offers remembered digit strings that start with the current digit run.
class LiyuNumberMemoryTranslator : public Translator {
 public:
  explicit LiyuNumberMemoryTranslator(const Ticket& ticket);
  ~LiyuNumberMemoryTranslator() override = default;

  an<Translation> Query(const string& input, const Segment& segment) override;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_TRANSLATORS_NUMBER_MEMORY_TRANSLATOR_H_
