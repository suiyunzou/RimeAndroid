// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_PROCESSORS_LOCAL_RULE_PROCESSOR_H_
#define RIME_LIYU_PROCESSORS_LOCAL_RULE_PROCESSOR_H_

#include <rime/processor.h>

namespace rime {
class Context;
}  // namespace rime

namespace rime::liyu {

// Lets `@` (and a symbol-only shortcut trigger such as `#`) enter the
// composition so `liyu_local_rules` can offer candidates for it.
//
// It only takes a key when it is about to start something the rules can serve:
//   * `@` with an empty composition and at least one email domain;
//   * a symbol trigger with an empty composition and at least one rule;
//   * an email address character while the composition already starts with `@`.
// Everything else falls through untouched, so a schema without local rules and
// a user with no rules keeps librime's default behaviour.
class LiyuLocalRulesProcessor : public Processor {
 public:
  explicit LiyuLocalRulesProcessor(const Ticket& ticket);
  ~LiyuLocalRulesProcessor() override = default;

  ProcessResult ProcessKeyEvent(const KeyEvent& key_event) override;

 private:
  bool Enabled(Context* ctx) const;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_PROCESSORS_LOCAL_RULE_PROCESSOR_H_
