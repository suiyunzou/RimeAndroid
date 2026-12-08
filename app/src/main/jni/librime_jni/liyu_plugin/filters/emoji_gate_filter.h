// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_FILTERS_EMOJI_GATE_FILTER_H_
#define RIME_LIYU_FILTERS_EMOJI_GATE_FILTER_H_

#include <rime/filter.h>
#include <rime/gear/filter_commons.h>

namespace rime::liyu {

class LiyuEmojiGateFilter : public Filter, TagMatching {
 public:
  explicit LiyuEmojiGateFilter(const Ticket& ticket);
  ~LiyuEmojiGateFilter() override = default;

  an<Translation> Apply(an<Translation> translation,
                        CandidateList* candidates) override;

  bool AppliesToSegment(Segment* segment) override {
    return TagsMatch(segment);
  }
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_FILTERS_EMOJI_GATE_FILTER_H_
