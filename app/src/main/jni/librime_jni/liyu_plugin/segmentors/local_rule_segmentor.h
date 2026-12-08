// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_SEGMENTORS_LOCAL_RULE_SEGMENTOR_H_
#define RIME_LIYU_SEGMENTORS_LOCAL_RULE_SEGMENTOR_H_

#include <rime/segmentor.h>

namespace rime::liyu {

// Keeps an `@domain` composition in one piece.
//
// Without this, `fallback_segmentor` turns the leading `@` into a raw segment
// and `abc_segmentor` turns the typed domain into a second one, so the
// `liyu_local_rules` translator would see `@` and `qq` separately and could not
// filter domains by the typed prefix.
class LiyuLocalRulesSegmentor : public Segmentor {
 public:
  explicit LiyuLocalRulesSegmentor(const Ticket& ticket) : Segmentor(ticket) {}

  bool Proceed(Segmentation* segmentation) override;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_SEGMENTORS_LOCAL_RULE_SEGMENTOR_H_
