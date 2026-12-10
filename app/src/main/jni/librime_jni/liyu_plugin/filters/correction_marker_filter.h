// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_FILTERS_CORRECTION_MARKER_FILTER_H_
#define RIME_LIYU_FILTERS_CORRECTION_MARKER_FILTER_H_

#include <rime/filter.h>
#include <rime/gear/filter_commons.h>

namespace rime::liyu {

// Writes the correction protocol header into `Candidate::comment()` for every
// full-span row that was produced without one.
//
// The repair channels (`liyu_strict_local_repair`, `liyu_neighbor_correction`)
// build their own header at creation time; the rows that reach the menu from
// `script_translator@extra_main`, the sentence/short-correction channels and the
// emoji/table channels carry no header at all.  The app reads that header to
// decide which layer a row belongs to (`CandidateLayering`), and "no header"
// means "exact", so a fuzzy-matched whole-input row used to sit above the
// repaired rows it should follow.
//
// This filter is the one place that fills the gap, and it can only ever change
// a comment:
//
//  * it runs last in `engine/filters`, after every filter that reads the
//    spelling (`liyu_char_grammar`), the evidence record
//    (`liyu_correction_evidence`) and `uniquifier`, so nothing that compares,
//    orders or dedups rows sees the new prefix;
//  * it wraps the translation instead of draining it, so no row is added,
//    dropped, reordered or re-weighted and the menu is prepared exactly as
//    before;
//  * it writes the header only when the row's own reading covers the whole
//    input, differs from the typed letters and passes
//    `IsCorrectionReading` - the same test the repair channels use.  A row
//    without a reading, a reading that is not a spelling, or a spelling that
//    merely continues the typed keys is left byte-for-byte alone;
//  * a row that already carries the header is never touched twice.
class LiyuCorrectionMarkerFilter : public Filter, TagMatching {
 public:
  explicit LiyuCorrectionMarkerFilter(const Ticket& ticket);
  ~LiyuCorrectionMarkerFilter() override = default;

  an<Translation> Apply(an<Translation> translation,
                        CandidateList* candidates) override;

  bool AppliesToSegment(Segment* segment) override {
    return TagsMatch(segment);
  }
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_FILTERS_CORRECTION_MARKER_FILTER_H_
