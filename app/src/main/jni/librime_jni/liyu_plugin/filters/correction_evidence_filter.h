// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_FILTERS_CORRECTION_EVIDENCE_FILTER_H_
#define RIME_LIYU_FILTERS_CORRECTION_EVIDENCE_FILTER_H_

#include <cstdint>
#include <string>

#include <rime/filter.h>
#include <rime/gear/filter_commons.h>

namespace rime::liyu {

class LiyuCorrectionEvidenceFilter : public Filter, TagMatching {
 public:
  explicit LiyuCorrectionEvidenceFilter(const Ticket& ticket);
  ~LiyuCorrectionEvidenceFilter() override;

  an<Translation> Apply(an<Translation> translation,
                        CandidateList* candidates) override;

  bool AppliesToSegment(Segment* segment) override {
    return TagsMatch(segment);
  }

 private:
  uint64_t evidence_sequence_ = 0;
  std::string evidence_session_;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_FILTERS_CORRECTION_EVIDENCE_FILTER_H_
