// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_TRANSLATORS_STRICT_LOCAL_REPAIR_TRANSLATOR_H_
#define RIME_LIYU_TRANSLATORS_STRICT_LOCAL_REPAIR_TRANSLATOR_H_

#include <rime/translator.h>

#include "core/compatibility_matcher.h"

namespace rime::liyu {

class LiyuStrictLocalRepairTranslator : public Translator {
 public:
  explicit LiyuStrictLocalRepairTranslator(const Ticket& ticket);
  ~LiyuStrictLocalRepairTranslator() override;

  an<Translation> Query(const string& input, const Segment& segment) override;

 private:
  CompatibilityEnv compat_env_;
  an<Translator> exact_main_;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_TRANSLATORS_STRICT_LOCAL_REPAIR_TRANSLATOR_H_
