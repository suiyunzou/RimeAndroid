// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_PROCESSORS_NUMBER_MEMORY_PROCESSOR_H_
#define RIME_LIYU_PROCESSORS_NUMBER_MEMORY_PROCESSOR_H_

#include <rime/processor.h>

namespace rime {
class Context;
}  // namespace rime

namespace rime::liyu {

// Turns a run of digit keys into a composition so the translator can offer
// completions.  It only takes over a digit when the memory has at least one
// entry with that prefix; everything else keeps librime's normal behavior
// (digits go straight to the client).
class LiyuNumberMemoryProcessor : public Processor {
 public:
  explicit LiyuNumberMemoryProcessor(const Ticket& ticket);
  ~LiyuNumberMemoryProcessor() override = default;

  ProcessResult ProcessKeyEvent(const KeyEvent& key_event) override;

 private:
  bool Enabled(Context* ctx) const;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_PROCESSORS_NUMBER_MEMORY_PROCESSOR_H_
