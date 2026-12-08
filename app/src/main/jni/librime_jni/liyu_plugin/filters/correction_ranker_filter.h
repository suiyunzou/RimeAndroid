// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_FILTERS_CORRECTION_RANKER_FILTER_H_
#define RIME_LIYU_FILTERS_CORRECTION_RANKER_FILTER_H_

#include <rime/filter.h>
#include <rime/gear/filter_commons.h>

namespace rime::liyu {

class LiyuCorrectionRankerFilter : public Filter, TagMatching {
 public:
  explicit LiyuCorrectionRankerFilter(const Ticket& ticket);
  ~LiyuCorrectionRankerFilter() override = default;

  an<Translation> Apply(an<Translation> translation,
                        CandidateList* candidates) override;

  bool AppliesToSegment(Segment* segment) override {
    return TagsMatch(segment);
  }
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_FILTERS_CORRECTION_RANKER_FILTER_H_
