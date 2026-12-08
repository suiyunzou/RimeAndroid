// SPDX-License-Identifier: GPL-3.0-or-later
#include "processors/local_rule_processor.h"

#include <string>
#include <string_view>

#include <rime/context.h>
#include <rime/engine.h>
#include <rime/key_event.h>

#include "core/local_rules.h"

namespace rime::liyu {

namespace {

constexpr char kEmailLead = '@';
constexpr size_t kMaxEmailLength = 64;
constexpr const char kSymbolTriggers[] = "#$%&*+=";

// Characters that may follow `@` in a domain the rules can complete.
bool IsEmailChar(char ch) {
  return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') ||
         (ch >= '0' && ch <= '9') || ch == '-' || ch == '.' || ch == '_';
}

bool IsSymbolTrigger(char ch) {
  return std::string_view(kSymbolTriggers).find(ch) != std::string_view::npos;
}

}  // namespace

LiyuLocalRulesProcessor::LiyuLocalRulesProcessor(const Ticket& ticket)
    : Processor(ticket) {}

bool LiyuLocalRulesProcessor::Enabled(Context* ctx) const {
  if (ctx == nullptr) {
    return false;
  }
  return !ctx->get_option("ascii_mode") &&
         !ctx->get_option("smart_sensitive_input");
}

ProcessResult LiyuLocalRulesProcessor::ProcessKeyEvent(
    const KeyEvent& key_event) {
  if (!engine_ || !engine_->context()) {
    return kNoop;
  }
  if (key_event.release() || key_event.modifier() != 0) {
    return kNoop;
  }
  Context* ctx = engine_->context();
  if (!Enabled(ctx)) {
    return kNoop;
  }
  const int code = key_event.keycode();
  if (code < 0x20 || code > 0x7e) {
    return kNoop;
  }
  const char ch = static_cast<char>(code);
  const std::string input = ctx->input();

  if (input.empty()) {
    LocalRules& rules = LocalRules::Instance();
    if (ch == kEmailLead) {
      if (!rules.HasEmailDomains()) {
        return kNoop;
      }
      ctx->PushInput(std::string(1, kEmailLead));
      return kAccepted;
    }
    if (IsSymbolTrigger(ch) && rules.HasShortcut(std::string(1, ch))) {
      ctx->PushInput(std::string(1, ch));
      return kAccepted;
    }
    return kNoop;
  }

  if (input.front() != kEmailLead) {
    return kNoop;
  }
  if (!IsEmailChar(ch) || input.size() >= kMaxEmailLength) {
    return kNoop;
  }
  ctx->PushInput(std::string(1, ch));
  return kAccepted;
}

}  // namespace rime::liyu
