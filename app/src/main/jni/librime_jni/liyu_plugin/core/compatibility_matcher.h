// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_CORE_COMPATIBILITY_MATCHER_H_
#define RIME_LIYU_CORE_COMPATIBILITY_MATCHER_H_

#include <string>
#include <vector>

#include <rime/candidate.h>
#include <rime/common.h>
#include <rime/translator.h>

namespace rime {
class Engine;
struct Segment;
}  // namespace rime

namespace rime::liyu {

// The fuzzy profile mirrors strict_compatibility.lua fuzzy_profile(): it is
// derived from the schema's own speller/algebra rules, not from this project's
// settings, and is cached for the lifetime of the owning component.
enum class FuzzyProfile {
  kNone,
  kZZh,
  kLegacy,
};

// Cached sub-translator handles shared by the repair paths.  Sub-translators
// are created with Component.Translator-equivalent semantics (a Ticket whose
// name space names the schema section and whose klass is the component name).
struct CompatibilityEnv {
  Engine* engine = nullptr;
  an<Translator> pinyin_main;
  an<Translator> completion_main;
  an<Translator> compatibility_main;
  bool fuzzy_profile_resolved = false;
  FuzzyProfile fuzzy_profile = FuzzyProfile::kNone;
};

class CompatibilityMatcher {
 public:
  static an<Translator> CreateSubTranslator(
      Engine* engine,
      const std::string& name_space,
      const std::string& klass = "script_translator");
  static an<Translator> Fallback(CompatibilityEnv* env,
                                 const std::string& source);

  static FuzzyProfile ResolveFuzzyProfile(CompatibilityEnv* env);

  // strict_compatibility.collect(input, segment, env)
  static std::vector<an<Candidate>> Collect(const std::string& input,
                                            const Segment& segment,
                                            CompatibilityEnv* env);
  // strict_compatibility.fuzzy(input, segment, env)
  static std::vector<an<Candidate>> Fuzzy(const std::string& input,
                                          const Segment& segment,
                                          CompatibilityEnv* env);
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_CORE_COMPATIBILITY_MATCHER_H_
