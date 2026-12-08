// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_PROCESSORS_MIXED_CAPS_PROCESSOR_H_
#define RIME_LIYU_PROCESSORS_MIXED_CAPS_PROCESSOR_H_

#include <rime/common.h>
#include <rime/processor.h>

namespace rime::liyu {

// Intercepts the virtual upper-case key codes (0x0100e000..0x0100e019) that the
// Android layer sends for shifted letters inside an active mixed-case
// composition, per docs/specs/chinese-caps-composition.md.
class LiyuMixedCapsProcessor : public Processor {
 public:
  explicit LiyuMixedCapsProcessor(const Ticket& ticket);
  ~LiyuMixedCapsProcessor() override;

  ProcessResult ProcessKeyEvent(const KeyEvent& key_event) override;

 private:
  bool Active() const;
  connection reset_connection_;
  bool connected_ = false;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_PROCESSORS_MIXED_CAPS_PROCESSOR_H_
