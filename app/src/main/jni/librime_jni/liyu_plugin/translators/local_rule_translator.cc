// SPDX-License-Identifier: GPL-3.0-or-later
#include "translators/local_rule_translator.h"

#include <string>
#include <string_view>
#include <vector>

#include <rime/candidate.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/segmentation.h>
#include <rime/translation.h>

#include "core/local_rules.h"

namespace rime::liyu {

namespace {

constexpr size_t kMaxShortcutInput = 32;
constexpr size_t kMaxEmailInput = 64;
constexpr size_t kMaxCandidates = 12;
// Above `local_dictionary_translator` (99..100) and above ordinary dictionary
// weights: an exact trigger hit is what the user asked for by name.
constexpr double kShortcutQuality = 100.0;
constexpr double kEmailQuality = 101.0;
constexpr double kOrderStep = 0.001;
constexpr const char kSymbolTriggers[] = "#$%&*+=";
constexpr const char kShortcutComment[] = "规则";
constexpr const char kEmailComment[] = "邮箱";

bool IsShortcutInput(std::string_view input) {
  if (input.empty() || input.size() > kMaxShortcutInput) {
    return false;
  }
  if (input.size() == 1 &&
      std::string_view(kSymbolTriggers).find(input[0]) !=
          std::string_view::npos) {
    return true;
  }
  for (char ch : input) {
    if (ch < 'a' || ch > 'z') {
      return false;
    }
  }
  return true;
}

bool IsEmailInput(std::string_view input) {
  return !input.empty() && input.front() == '@' &&
         input.size() <= kMaxEmailInput;
}

}  // namespace

LiyuLocalRulesTranslator::LiyuLocalRulesTranslator(const Ticket& ticket)
    : Translator(ticket) {}

LiyuLocalRulesTranslator::~LiyuLocalRulesTranslator() = default;

an<Translation> LiyuLocalRulesTranslator::Query(const string& input,
                                                const Segment& segment) {
  if (!engine_ || !engine_->context()) {
    return nullptr;
  }
  Context* ctx = engine_->context();
  if (ctx->get_option("ascii_mode") ||
      ctx->get_option("smart_sensitive_input")) {
    return nullptr;
  }

  LocalRules& rules = LocalRules::Instance();
  std::vector<std::string> values;
  std::string_view comment;
  double base_quality = 0.0;

  if (IsEmailInput(input)) {
    // The email segmentor hands us the whole composition, but keep the guard:
    // a candidate may only replace the text it was computed from.
    const std::string& composition = ctx->input();
    if ((size_t)segment.start != 0 || (size_t)segment.end != composition.size() ||
        composition != input) {
      return nullptr;
    }
    if (!rules.EmailCandidates(input, &values)) {
      return nullptr;
    }
    comment = kEmailComment;
    base_quality = kEmailQuality;
  } else if (IsShortcutInput(input)) {
    if (!rules.ShortcutCandidates(input, &values)) {
      return nullptr;
    }
    comment = kShortcutComment;
    base_quality = kShortcutQuality;
  } else {
    return nullptr;
  }

  auto translation = New<FifoTranslation>();
  size_t index = 0;
  for (const std::string& value : values) {
    auto candidate = New<SimpleCandidate>("clean_local_rule", segment.start,
                                          segment.end, value,
                                          std::string(comment));
    candidate->set_quality(base_quality -
                           static_cast<double>(index) * kOrderStep);
    translation->Append(std::move(candidate));
    if (++index >= kMaxCandidates) {
      break;
    }
  }
  return translation->exhausted() ? nullptr : translation;
}

}  // namespace rime::liyu
