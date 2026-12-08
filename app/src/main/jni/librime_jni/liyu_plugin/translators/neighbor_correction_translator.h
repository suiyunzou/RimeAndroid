// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_TRANSLATORS_NEIGHBOR_CORRECTION_TRANSLATOR_H_
#define RIME_LIYU_TRANSLATORS_NEIGHBOR_CORRECTION_TRANSLATOR_H_

#include <rime/common.h>
#include <rime/translator.h>

namespace rime::liyu {

// Wraps the `smart_corrector` neighbours into `neighbor_correction` shadow
// candidates so the menu can distinguish them from exact matches.
class LiyuNeighborCorrectionTranslator : public Translator {
 public:
  explicit LiyuNeighborCorrectionTranslator(const Ticket& ticket);
  ~LiyuNeighborCorrectionTranslator() override;

  an<Translation> Query(const string& input, const Segment& segment) override;

 private:
  an<Translator> translator_;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_TRANSLATORS_NEIGHBOR_CORRECTION_TRANSLATOR_H_
