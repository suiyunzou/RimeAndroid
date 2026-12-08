// SPDX-License-Identifier: GPL-3.0-or-later
#include "processors/number_memory_processor.h"

#include <string>
#include <string_view>

#include <rime/context.h>
#include <rime/engine.h>
#include <rime/key_event.h>
#include <rime/schema.h>
#include <rime/service.h>

#include "core/number_memory.h"

namespace rime::liyu {

namespace {

constexpr const char kOption[] = "number_memory";
constexpr size_t kMaxCompositionDigits = 32;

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

bool IsDigitKey(int code) { return code >= '0' && code <= '9'; }

// The T9 schema types its codes with the same digit keys, so the memory must
// stay out of the way there.  The schema id is the only signal available at
// component level.
bool SchemaUsesDigitAlphabet(Engine* engine) {
  if (engine == nullptr || engine->schema() == nullptr) {
    return false;
  }
  const std::string& id = engine->schema()->schema_id();
  return id.find("t9") != std::string::npos;
}

}  // namespace

LiyuNumberMemoryProcessor::LiyuNumberMemoryProcessor(const Ticket& ticket)
    : Processor(ticket) {}

bool LiyuNumberMemoryProcessor::Enabled(Context* ctx) const {
  if (ctx == nullptr) {
    return false;
  }
  if (!ctx->get_option(kOption)) {
    return false;
  }
  if (ctx->get_option("ascii_mode")) {
    return false;
  }
  if (ctx->get_option("smart_sensitive_input")) {
    return false;
  }
  return !SchemaUsesDigitAlphabet(engine_);
}

ProcessResult LiyuNumberMemoryProcessor::ProcessKeyEvent(
    const KeyEvent& key_event) {
  if (!engine_ || !engine_->context()) {
    return kNoop;
  }
  if (key_event.release() || key_event.modifier() != 0) {
    return kNoop;
  }
  const int code = key_event.keycode();
  if (!IsDigitKey(code)) {
    return kNoop;
  }
  Context* ctx = engine_->context();
  if (!Enabled(ctx)) {
    return kNoop;
  }

  const std::string input = ctx->input();
  if (!input.empty() && !AllDigits(input)) {
    // A pinyin (or otherwise textual) composition is in progress: digits are
    // candidate selectors and must not be hijacked.
    return kNoop;
  }
  if (input.size() >= kMaxCompositionDigits) {
    return kNoop;
  }

  const char digit = static_cast<char>(code);
  const std::string extended = input + digit;

  NumberMemoryStore& store = NumberMemoryStore::Instance();
  if (store.HasPrefix(extended)) {
    ctx->PushInput(std::string(1, digit));
    return kAccepted;
  }

  if (input.empty()) {
    // Nothing remembered under this digit: keep librime's default behavior.
    return kNoop;
  }

  // The run stopped matching.  Commit what was typed so the client receives it
  // in order, then let this key fall through to the normal path.
  ctx->Commit();
  return kNoop;
}

}  // namespace rime::liyu
