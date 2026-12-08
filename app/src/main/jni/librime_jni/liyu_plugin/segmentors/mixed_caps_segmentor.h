// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_SEGMENTORS_MIXED_CAPS_SEGMENTOR_H_
#define RIME_LIYU_SEGMENTORS_MIXED_CAPS_SEGMENTOR_H_

#include <rime/segmentor.h>

namespace rime::liyu {

// Marks the whole composition as a mixed-case segment when the active
// composition still holds an upper-case letter.
class LiyuMixedCapsSegmentor : public Segmentor {
 public:
  explicit LiyuMixedCapsSegmentor(const Ticket& ticket) : Segmentor(ticket) {}

  bool Proceed(Segmentation* segmentation) override;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_SEGMENTORS_MIXED_CAPS_SEGMENTOR_H_
