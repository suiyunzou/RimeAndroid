// SPDX-License-Identifier: GPL-3.0-or-later
#include "core/compatibility_matcher.h"

#include <cstdint>
#include <string_view>
#include <unordered_set>

#include <rime/engine.h>
#include <rime/schema.h>
#include <rime/segmentation.h>
#include <rime/ticket.h>
#include <rime/translation.h>

#include "core/pinyin_normalizer.h"
#include "core/pinyin_syllables.h"

namespace rime::liyu {

namespace {

constexpr size_t kMaxInput = 80;
constexpr size_t kCollectCheckLimit = 32;
constexpr size_t kCanonicalLimit = 8;
constexpr size_t kFuzzyLimit = 4;
constexpr size_t kLongInputGate = 12;

// strict_compatibility.lua: rule lists used only to identify the profile.
constexpr std::string_view kZZhRules[] = {
    "fuzz/^zh(a|ai|an|ang|ao|e|ei|en|eng|i|ong|ou|u|ua|uai|uan|uang|ui|un|uo)$/"
    "z$1/",
    "fuzz/^z(a|ai|an|ang|ao|e|ei|en|eng|i|ong|ou|u|ua|uai|uan|uang|ui|un|uo)$/"
    "zh$1/",
};
constexpr std::string_view kLegacyRules[] = {
    "derive/^zh/z/",
    "derive/^z([a-z]+)$/zh$1/",
    "derive/^ch/c/",
    "derive/^c([a-z]+)$/ch$1/",
    "derive/^sh/s/",
    "derive/^s([a-z]+)$/sh$1/",
    "derive/^r([a-z]+)$/l$1/",
    "derive/^n([a-z]+)$/l$1/",
    "derive/^l([a-z]+)$/n$1/",
    "derive/an$/ang/",
    "derive/ang$/an/",
    "derive/en$/eng/",
    "derive/eng$/en/",
    "derive/in$/ing/",
    "derive/ing$/in/",
    "derive/([zcs])h([ae]ng)$/$1$2/",
    "derive/^f([a-z]+)$/h$1/",
    "derive/^h([a-z]+)$/f$1/",
};
constexpr std::string_view kZZhFinals[] = {
    "a",   "ai",  "an",  "ang", "ao",  "e",   "ei",  "en",   "eng",
    "i",   "ong", "ou",  "u",   "ua",  "uai", "uan", "uang", "ui",
    "un",  "uo",
};

constexpr std::string_view kLegacyInitials[][2] = {
    {"zh", "z"}, {"z", "zh"}, {"ch", "c"},  {"c", "ch"}, {"sh", "s"},
    {"s", "sh"}, {"r", "l"},  {"n", "l"},   {"l", "n"},  {"f", "h"},
    {"h", "f"},
};
constexpr std::string_view kLegacyFinals[][2] = {
    {"an", "ang"}, {"ang", "an"}, {"en", "eng"},
    {"eng", "en"}, {"in", "ing"}, {"ing", "in"},
};

bool IsZZhFinal(std::string_view value) {
  for (std::string_view final : kZZhFinals) {
    if (final == value) {
      return true;
    }
  }
  return false;
}

std::string_view LegacyInitial(std::string_view initial) {
  for (const auto& entry : kLegacyInitials) {
    if (entry[0] == initial) {
      return entry[1];
    }
  }
  return std::string_view();
}

std::string_view LegacyFinal(std::string_view final) {
  for (const auto& entry : kLegacyFinals) {
    if (entry[0] == final) {
      return entry[1];
    }
  }
  return std::string_view();
}

// strict_compatibility.lua valid_input()
bool ValidInput(std::string_view input) {
  if (input.size() > kMaxInput || input.empty() || input.front() == 'v') {
    return false;
  }
  if (input.front() < 'a' || input.front() > 'z') {
    return false;
  }
  for (size_t i = 0; i < input.size(); ++i) {
    const char ch = input[i];
    if (ch == '\'') {
      if (i > 0 && input[i - 1] == '\'') {
        return false;
      }
    } else if (ch < 'a' || ch > 'z') {
      return false;
    }
  }
  return true;
}

// strict_compatibility.lua readings(): every comment token must normalize to a
// legal syllable, and at least one token must exist.
bool Readings(const an<Candidate>& candidate, std::vector<std::string>* tokens) {
  if (!candidate) {
    return false;
  }
  return ExtractSyllableTokens(candidate->comment(), tokens);
}

// strict_compatibility.lua matches() with a byte-addressable visited table
// instead of the Lua "index..':'..start..':'..abbreviated" string table.
class ReadingMatcher {
 public:
  ReadingMatcher(std::string_view input, const std::vector<std::string>& tokens)
      : input_(input), tokens_(tokens) {
    const size_t states =
        (tokens_.size() + 1) * (input_.size() + 2) * 2 + 2;
    visited_.assign(states, 0);
  }

  bool Match(bool allow_abbreviation) {
    return Step(0, 0, false, allow_abbreviation);
  }

 private:
  bool Step(size_t index, size_t start, bool abbreviated,
            bool allow_abbreviation) {
    const size_t state = StateIndex(index, start, abbreviated);
    if (state < visited_.size()) {
      if (visited_[state] != 0) {
        return false;
      }
      visited_[state] = 1;
    }
    if (start >= input_.size()) {
      return index >= tokens_.size() || abbreviated;
    }
    if (index >= tokens_.size()) {
      return false;
    }
    const std::string& token = tokens_[index];

    // A token that only contains the rest of the typing is a partial syllable
    // and already explains the input.
    const std::string_view rest = input_.substr(start);
    if (rest.size() < token.size() &&
        std::string_view(token).compare(0, rest.size(), rest) == 0) {
      return true;
    }

    auto consume = [&](std::string_view part, bool short_form) -> bool {
      if (input_.compare(start, part.size(), part) != 0) {
        return false;
      }
      size_t next = start + part.size();
      if (next < input_.size() && input_[next] == '\'') {
        if (next + 1 == input_.size()) {
          return index + 1 == tokens_.size();
        }
        ++next;
      }
      return Step(index + 1, next, abbreviated || short_form,
                  allow_abbreviation);
    };

    if (consume(token, false)) {
      return true;
    }
    if (!allow_abbreviation) {
      return false;
    }
    if (token.size() >= 2 && (token[0] == 'z' || token[0] == 'c' ||
                              token[0] == 's') &&
        token[1] == 'h') {
      if (consume(std::string_view(token).substr(0, 2), true)) {
        return true;
      }
    }
    const char first = token.front();
    constexpr std::string_view kInitials = "bpmfdtnlgkhjqxzcsryw";
    if (kInitials.find(first) != std::string_view::npos &&
        consume(std::string_view(token).substr(0, 1), true)) {
      return true;
    }
    return false;
  }

  size_t StateIndex(size_t index, size_t start, bool abbreviated) const {
    return ((index * (input_.size() + 2)) + start) * 2 +
           (abbreviated ? 1u : 0u);
  }

  std::string_view input_;
  const std::vector<std::string>& tokens_;
  std::vector<uint8_t> visited_;
};

bool CollectCandidates(const std::string& input,
                       const Segment& segment,
                       const an<Translator>& translator,
                       bool allow_abbreviation,
                       size_t limit,
                       std::vector<an<Candidate>>* out) {
  if (!translator) {
    return false;
  }
  an<Translation> translation = translator->Query(input, segment);
  if (!translation) {
    return false;
  }
  size_t checked = 0;
  while (!translation->exhausted()) {
    an<Candidate> candidate = translation->Peek();
    translation->Next();
    ++checked;
    if (!candidate) {
      continue;
    }
    if (candidate->start() == segment.start &&
        candidate->end() == segment.end) {
      std::vector<std::string> tokens;
      if (Readings(candidate, &tokens) &&
          ReadingMatcher(input, tokens).Match(allow_abbreviation)) {
        out->push_back(std::move(candidate));
      }
    }
    if (checked >= kCollectCheckLimit || out->size() >= limit) {
      break;
    }
  }
  return !out->empty();
}

std::vector<std::string> Spellings(const std::string& token,
                                   FuzzyProfile profile) {
  std::string_view view(token);
  std::string_view initial;
  if (view.size() >= 2 && view[1] == 'h' &&
      (view[0] == 'z' || view[0] == 'c' || view[0] == 's')) {
    initial = view.substr(0, 2);
  } else if (!view.empty()) {
    initial = view.substr(0, 1);
  }
  const std::string_view rest = view.substr(initial.size());

  std::vector<std::string> variants;
  variants.push_back(token);

  std::string_view alternative;
  if (profile == FuzzyProfile::kLegacy) {
    if (!rest.empty()) {
      alternative = LegacyInitial(initial);
    }
  } else if (IsZZhFinal(rest) &&
             (initial == "z" || initial == "zh")) {
    alternative = LegacyInitial(initial);
  }
  if (!alternative.empty()) {
    variants.push_back(std::string(alternative) + std::string(rest));
  }
  if (profile != FuzzyProfile::kLegacy) {
    return variants;
  }

  const size_t original_count = variants.size();
  std::string_view suffix =
      token.size() >= 3 ? std::string_view(token).substr(token.size() - 3)
                        : std::string_view(token);
  std::string_view switched = LegacyFinal(suffix);
  if (switched.empty()) {
    suffix = token.size() >= 2 ? std::string_view(token).substr(token.size() - 2)
                               : std::string_view(token);
    switched = LegacyFinal(suffix);
  }
  if (!switched.empty()) {
    for (size_t i = 0; i < original_count; ++i) {
      const std::string& spelling = variants[i];
      if (spelling.size() < suffix.size()) {
        continue;
      }
      variants.push_back(spelling.substr(0, spelling.size() - suffix.size()) +
                         std::string(switched));
    }
  }
  return variants;
}

bool FuzzyMatches(const std::string& input,
                  const std::vector<std::string>& tokens,
                  FuzzyProfile profile) {
  std::vector<std::vector<std::string>> choices;
  choices.reserve(tokens.size());
  for (const std::string& token : tokens) {
    choices.push_back(Spellings(token, profile));
  }
  const size_t states =
      (tokens.size() + 1) * (input.size() + 2) * 2 + 2;
  std::vector<uint8_t> visited(states, 0);

  struct Step {
    static bool Run(const std::string& input,
                    const std::vector<std::string>& tokens,
                    const std::vector<std::vector<std::string>>& choices,
                    std::vector<uint8_t>* visited,
                    size_t index,
                    size_t start,
                    bool changed) {
      const size_t state =
          ((index * (input.size() + 2)) + start) * 2 + (changed ? 1u : 0u);
      if (state < visited->size()) {
        if ((*visited)[state] != 0) {
          return false;
        }
        (*visited)[state] = 1;
      }
      if (start >= input.size()) {
        return index >= tokens.size() && changed;
      }
      if (index >= tokens.size()) {
        return false;
      }
      for (const std::string& spelling : choices[index]) {
        if (input.compare(start, spelling.size(), spelling) != 0) {
          continue;
        }
        size_t next = start + spelling.size();
        if (next < input.size() && input[next] == '\'') {
          ++next;
        }
        if (Run(input, tokens, choices, visited, index + 1, next,
                changed || spelling != tokens[index])) {
          return true;
        }
      }
      return false;
    }
  };

  return Step::Run(input, tokens, choices, &visited, 0, 0, false);
}

}  // namespace

an<Translator> CompatibilityMatcher::CreateSubTranslator(
    Engine* engine,
    const std::string& name_space,
    const std::string& klass) {
  if (!engine) {
    return nullptr;
  }
  auto* component = Translator::Require(klass);
  if (!component) {
    LOG(ERROR) << "liyu: unable to create translator '" << klass
               << "' for name space '" << name_space << "'";
    return nullptr;
  }
  // Ticket(engine, name_space, klass): the prescription keeps the requested
  // schema section, exactly like Component.Translator(engine, ns, klass).
  an<Translator> translator(
      component->Create(Ticket(engine, name_space, klass)));
  return translator;
}

an<Translator> CompatibilityMatcher::Fallback(CompatibilityEnv* env,
                                              const std::string& source) {
  if (!env) {
    return nullptr;
  }
  if (source == "completion_main") {
    if (!env->completion_main) {
      env->completion_main =
          CreateSubTranslator(env->engine, source, "script_translator");
    }
    return env->completion_main;
  }
  if (!env->compatibility_main) {
    env->compatibility_main =
        CreateSubTranslator(env->engine, "compatibility_main",
                            "script_translator");
  }
  return env->compatibility_main;
}

FuzzyProfile CompatibilityMatcher::ResolveFuzzyProfile(CompatibilityEnv* env) {
  if (!env) {
    return FuzzyProfile::kNone;
  }
  if (env->fuzzy_profile_resolved) {
    return env->fuzzy_profile;
  }
  env->fuzzy_profile_resolved = true;
  env->fuzzy_profile = FuzzyProfile::kNone;
  if (!env->engine || !env->engine->schema()) {
    return env->fuzzy_profile;
  }
  Config* config = env->engine->schema()->config();
  if (!config) {
    return env->fuzzy_profile;
  }
  an<ConfigList> algebra = config->GetList("speller/algebra");
  if (!algebra) {
    return env->fuzzy_profile;
  }
  std::unordered_set<std::string> present;
  for (size_t i = 0; i < algebra->size(); ++i) {
    if (an<ConfigValue> value = algebra->GetValueAt(i)) {
      present.insert(value->str());
    }
  }
  auto includes_all = [&present](const std::string_view* rules,
                                 size_t count) {
    for (size_t i = 0; i < count; ++i) {
      if (present.find(std::string(rules[i])) == present.end()) {
        return false;
      }
    }
    return true;
  };
  if (includes_all(kLegacyRules,
                   sizeof(kLegacyRules) / sizeof(kLegacyRules[0]))) {
    env->fuzzy_profile = FuzzyProfile::kLegacy;
  } else if (includes_all(kZZhRules,
                          sizeof(kZZhRules) / sizeof(kZZhRules[0]))) {
    env->fuzzy_profile = FuzzyProfile::kZZh;
  } else {
    // The shipped schema expresses tolerance with generic `fuzz/` rules
    // (z/zh, n/l, ng/n, uang/ung) instead of the enumerated rule strings above.
    // Comparing rule strings by equality therefore never matched, the profile
    // stayed kNone, and every fuzzy candidate was dropped — the tolerance the
    // schema declares was silently inactive. A `fuzz/` rule is the declaration
    // itself, so its presence selects the broad spellings.
    for (const std::string& rule : present) {
      if (rule.compare(0, 5, "fuzz/") == 0) {
        env->fuzzy_profile = FuzzyProfile::kLegacy;
        break;
      }
    }
  }
  return env->fuzzy_profile;
}

std::vector<an<Candidate>> CompatibilityMatcher::Collect(
    const std::string& input,
    const Segment& segment,
    CompatibilityEnv* env) {
  std::vector<an<Candidate>> result;
  if (!env || !ValidInput(input)) {
    return result;
  }
  const SyllableAnalysis analysis = PinyinSyllables::Analyze(input);
  if (analysis.valid && analysis.complete) {
    return result;
  }
  const bool tail = analysis.valid && analysis.incomplete_tail;
  // Long inputs reach this route only for a viable incomplete tail.  Cap
  // ambiguous initial-only input before entering the wider native graph.
  if (input.size() > kLongInputGate && !tail) {
    return result;
  }
  if (!env->pinyin_main) {
    env->pinyin_main =
        CreateSubTranslator(env->engine, "pinyin_main", "script_translator");
  }
  if (CollectCandidates(input, segment, env->pinyin_main, !tail,
                        kCanonicalLimit, &result)) {
    return result;
  }
  result.clear();
  an<Translator> fallback =
      Fallback(env, tail ? "completion_main" : "compatibility_main");
  CollectCandidates(input, segment, fallback, !tail, kCanonicalLimit, &result);
  return result;
}

std::vector<an<Candidate>> CompatibilityMatcher::Fuzzy(
    const std::string& input,
    const Segment& segment,
    CompatibilityEnv* env) {
  std::vector<an<Candidate>> result;
  if (!env || input.size() < 2 || !ValidInput(input) ||
      input.back() == '\'') {
    return result;
  }
  const FuzzyProfile profile = ResolveFuzzyProfile(env);
  if (profile == FuzzyProfile::kNone) {
    return result;
  }
  an<Translator> translator = Fallback(env, "compatibility_main");
  if (!translator) {
    return result;
  }
  an<Translation> translation = translator->Query(input, segment);
  if (!translation) {
    return result;
  }
  size_t checked = 0;
  while (!translation->exhausted()) {
    an<Candidate> candidate = translation->Peek();
    translation->Next();
    ++checked;
    if (!candidate) {
      continue;
    }
    if (candidate->start() == segment.start &&
        candidate->end() == segment.end) {
      std::vector<std::string> tokens;
      if (Readings(candidate, &tokens) &&
          FuzzyMatches(input, tokens, profile)) {
        result.push_back(std::move(candidate));
      }
    }
    if (checked >= kCollectCheckLimit || result.size() >= kFuzzyLimit) {
      break;
    }
  }
  return result;
}

}  // namespace rime::liyu
