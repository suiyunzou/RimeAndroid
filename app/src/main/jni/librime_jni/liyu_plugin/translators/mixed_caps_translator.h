// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_TRANSLATORS_MIXED_CAPS_TRANSLATOR_H_
#define RIME_LIYU_TRANSLATORS_MIXED_CAPS_TRANSLATOR_H_

#include <rime/common.h>
#include <rime/translator.h>

namespace rime::liyu {

// Restores the upper-case segments of a mixed-case composition on top of the
// `mixed_caps` script translator.  A reserved "~" spelling contributes one word
// to the graph so the bundled grammar keeps its collocation label.
class LiyuMixedCapsTranslator : public Translator {
 public:
  explicit LiyuMixedCapsTranslator(const Ticket& ticket);
  ~LiyuMixedCapsTranslator() override;

  an<Translation> Query(const string& input, const Segment& segment) override;

 private:
  an<Translator> script_;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_TRANSLATORS_MIXED_CAPS_TRANSLATOR_H_
