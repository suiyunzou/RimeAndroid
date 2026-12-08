// SPDX-License-Identifier: GPL-3.0-or-later
#include "translators/number_memory_translator.h"

#include <string>
#include <string_view>
#include <vector>

#include <rime/candidate.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/schema.h>
#include <rime/segmentation.h>
#include <rime/translation.h>

#include "core/number_memory.h"

namespace rime::liyu {

namespace {

constexpr const char kOption[] = "number_memory";
constexpr const char kNameSpace[] = "number_memory";
constexpr size_t kMaxCandidates = 3;
constexpr double kQualityBase = 100.0;

bool AllDigits(std::string_view text) {
  if (text.empty()) {
    return false;
  }
  for (char ch : text) {
    if (ch < '0' || ch > '9') {
      return false;
    }
  }
  return true;
}

bool SchemaUsesDigitAlphabet(Engine* engine) {
  if (engine == nullptr || engine->schema() == nullptr) {
    return false;
  }
  const std::string& id = engine->schema()->schema_id();
  return id.find("t9") != std::string::npos;
}

}  // namespace

LiyuNumberMemoryTranslator::LiyuNumberMemoryTranslator(const Ticket& ticket)
    : Translator(ticket) {}

an<Translation> LiyuNumberMemoryTranslator::Query(const string& input,
                                                  const Segment& segment) {
  if (!engine_ || !engine_->context()) {
    return nullptr;
  }
  Context* ctx = engine_->context();
  if (!ctx->get_option(kOption) || ctx->get_option("ascii_mode") ||
      ctx->get_option("smart_sensitive_input")) {
    return nullptr;
  }
  if (SchemaUsesDigitAlphabet(engine_)) {
    return nullptr;
  }
  if (!AllDigits(input)) {
    return nullptr;
  }

  std::vector<NumberMemoryEntry> entries =
      NumberMemoryStore::Instance().Match(input, kMaxCandidates);
  if (entries.empty()) {
    return nullptr;
  }

  auto translation = New<FifoTranslation>();
  size_t index = 0;
  for (const NumberMemoryEntry& entry : entries) {
    const bool sensitive = IsSensitiveNumberMemoryKey(entry.key);
    const std::string text =
        sensitive ? MaskNumberMemoryForDisplay(entry.raw) : entry.raw;
    const std::string comment =
        entry.source == 1 ? std::string("剪贴板") : std::string("记忆");
    auto candidate =
        New<SimpleCandidate>(kNameSpace, segment.start, segment.end, text,
                             comment);
    candidate->set_quality(kQualityBase - static_cast<double>(index));
    translation->Append(std::move(candidate));
    ++index;
  }
  return translation->exhausted() ? nullptr : translation;
}

}  // namespace rime::liyu
