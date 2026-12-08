// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_FILTERS_CORRECTION_CONTEXT_FILTER_H_
#define RIME_LIYU_FILTERS_CORRECTION_CONTEXT_FILTER_H_

#include <deque>
#include <optional>
#include <string>
#include <unordered_map>
#include <vector>

#include <rime/common.h>
#include <rime/filter.h>
#include <rime/gear/filter_commons.h>

namespace rime {
class Context;
}  // namespace rime

namespace rime::liyu {

class LiyuCorrectionContextFilter : public Filter, TagMatching {
 public:
  explicit LiyuCorrectionContextFilter(const Ticket& ticket);
  ~LiyuCorrectionContextFilter() override;

  an<Translation> Apply(an<Translation> translation,
                        CandidateList* candidates) override;

  bool AppliesToSegment(Segment* segment) override {
    return TagsMatch(segment);
  }

  void Reset();

 private:
  struct State {
    std::deque<std::string> tokens;
    std::unordered_map<std::string, int> transitions;
    std::deque<std::string> transition_order;
    std::optional<std::string> last_token;
  };

  void ClearContext(Context* context);
  void Remember(const std::string& value);
  void OnCommit(Context* context);
  bool ResetIfRequested(Context* context);

  State state_;
  std::unordered_map<std::string, bool> option_values_;
  std::vector<connection> connections_;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_FILTERS_CORRECTION_CONTEXT_FILTER_H_
