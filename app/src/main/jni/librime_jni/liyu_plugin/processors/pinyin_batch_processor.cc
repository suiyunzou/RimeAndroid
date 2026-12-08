// SPDX-License-Identifier: GPL-3.0-or-later
#include "processors/pinyin_batch_processor.h"

#include <algorithm>
#include <cstdio>
#include <string>
#include <string_view>

#include <rime/config.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/key_event.h>
#include <rime/schema.h>

namespace rime::liyu {

namespace {

constexpr const char kHintsProperty[] = "strict_repair_hints";
// The touch channel travels on its own property instead of a fourth field in
// `strict_repair_hints`: that string is a published format with a strict
// validator on the consuming side, covered by a device test, and a hint the
// repair pass does not need is no reason to change it.
constexpr const char kTouchProperty[] = "strict_repair_touch";
constexpr int kRepairBase = 0x01010000;
constexpr int kRepairLetters = 26;
// The key code carries the cost in hundredths of one repair point, so an old
// client that sends no cost produces exactly the code it always did (bucket 0)
// and a new client's code stays inside 0x01010000..0x01020AB3.
constexpr int kRepairCostBuckets = 101;
constexpr int kRepairCombos = kRepairLetters * kRepairLetters;
constexpr int kBatchStart = 0x0100e020;
constexpr int kBatchCancel = 0x0100e022;
constexpr int kBatchRestore = 0x0100e023;
constexpr int kBatchEndBase = 0x0100e040;
constexpr int kBatchLimit = 64;
constexpr int kParkBase = 0x0100e100;
constexpr int kParkLimit = 4095;
constexpr size_t kMaxInput = 80;
constexpr const char kAlphabetProbe[] = "abcdefghijklmnopqrstuwxyz";

bool AppendKey(int code) {
  return code == 39 || (code >= 'a' && code <= 'z') || code == kBatchStart ||
         code == kBatchCancel ||
         (code > kBatchEndBase && code <= kBatchEndBase + kBatchLimit);
}

bool IsBatchInput(std::string_view raw) {
  for (char ch : raw) {
    const bool lower = ch >= 'a' && ch <= 'z';
    if (!lower && ch != '\'') {
      return false;
    }
  }
  return true;
}

bool SingleLowercase(std::string_view value) {
  return value.size() == 1 && value[0] >= 'a' && value[0] <= 'z';
}

}  // namespace

LiyuPinyinBatchProcessor::LiyuPinyinBatchProcessor(const Ticket& ticket)
    : Processor(ticket) {
  ConfigureFromSchema();
  // liyu_pinyin_batch.lua returns before repair_input.init() when any batch
  // prerequisite fails, so the hint channel does not exist in that case.
  if (batch_available_) {
    InitializeRepairEdge(engine_ ? engine_->context() : nullptr);
  }
}

LiyuPinyinBatchProcessor::~LiyuPinyinBatchProcessor() {
  if (connected_) {
    update_connection_.disconnect();
    connected_ = false;
  }
  if (!repair_.hints.empty()) {
    if (Context* context = engine_ ? engine_->context() : nullptr) {
      context->set_property(kHintsProperty, "");
      context->set_property(kTouchProperty, "");
    }
  }
  repair_active_ = false;
  repair_.hints.clear();
  batch_letters_.clear();
  has_batch_letters_ = false;
  has_parked_suffix_ = false;
  parked_suffix_.clear();
}

void LiyuPinyinBatchProcessor::ConfigureFromSchema() {
  batch_available_ = false;
  if (!engine_ || !engine_->schema() || !engine_->schema()->config()) {
    return;
  }
  Config* config = engine_->schema()->config();
  std::string alphabet;
  std::string initials;
  config->GetString("speller/alphabet", &alphabet);
  if (!config->GetString("speller/initials", &initials)) {
    initials = alphabet;
  }
  for (const char* probe = kAlphabetProbe; *probe; ++probe) {
    if (alphabet.find(*probe) == std::string::npos ||
        initials.find(*probe) == std::string::npos) {
      return;
    }
  }
  bool auto_select = false;
  config->GetBool("speller/auto_select", &auto_select);
  int max_code_length = 0;
  config->GetInt("speller/max_code_length", &max_code_length);
  std::string auto_clear;
  const bool auto_clear_declared =
      config->GetString("speller/auto_clear", &auto_clear);
  if (auto_select || max_code_length > 0 || auto_clear_declared) {
    return;
  }
  if (an<ConfigList> bindings = config->GetList("key_binder/bindings")) {
    for (size_t i = 0; i < bindings->size(); ++i) {
      std::string accept;
      std::string path = "key_binder/bindings/@";
      path += std::to_string(i);
      path += "/accept";
      if (config->GetString(path, &accept) && SingleLowercase(accept)) {
        return;
      }
    }
  }
  batch_available_ = true;
}

void LiyuPinyinBatchProcessor::InitializeRepairEdge(Context* context) {
  if (!context || !engine_ || !engine_->schema() || !engine_->schema()->config()) {
    return;
  }
  Config* config = engine_->schema()->config();
  bool edge_enabled = false;
  if (an<ConfigList> translators = config->GetList("engine/translators")) {
    for (size_t i = 0; i < translators->size(); ++i) {
      if (an<ConfigValue> value = translators->GetValueAt(i)) {
        const std::string& name = value->str();
        if (name == "liyu_strict_local_repair" ||
            name == "lua_translator@*strict_local_repair") {
          edge_enabled = true;
          break;
        }
      }
    }
  }
  if (!edge_enabled) {
    return;
  }
  repair_ = RepairEdge{};
  repair_.raw = context->input();
  repair_active_ = true;
  update_connection_ = context->update_notifier().connect(
      [this](Context* ctx) {
        if (!ctx) {
          return;
        }
        const std::string& next_raw = ctx->input();
        // Appends keep earlier offsets.  Selection, deletion and moved carets
        // invalidate the in-memory evidence for the active composition.
        const bool shrunk = next_raw.size() < repair_.raw.size();
        const bool diverged =
            next_raw.compare(0, std::min(next_raw.size(), repair_.raw.size()),
                             repair_.raw, 0,
                             std::min(next_raw.size(), repair_.raw.size())) != 0;
        if (shrunk || diverged || ctx->caret_pos() != next_raw.size() ||
            next_raw.empty()) {
          bool had_hints = !repair_.hints.empty();
          ClearRepair(ctx, &had_hints);
        }
        repair_.raw = next_raw;
      });
  connected_ = true;
}

// liyu_pinyin_batch.lua eligible(): no length cap and no smart_correction
// requirement.  The batch fast path must keep working when neighbour
// correction is switched off.
bool LiyuPinyinBatchProcessor::BatchEligible(Context* context) const {
  if (!context) {
    return false;
  }
  const std::string& raw = context->input();
  return context->caret_pos() == raw.size() &&
         (raw.empty() || raw.front() != 'v') && IsBatchInput(raw) &&
         !context->get_option("smart_sensitive_input") &&
         !context->get_option("ascii_mode");
}

// strict_repair_input.lua eligible(): the neighbouring-key hint channel is
// bounded and only active with smart correction on.
bool LiyuPinyinBatchProcessor::RepairEligible(Context* context) const {
  return BatchEligible(context) && context->input().size() < kMaxInput &&
         context->get_option("smart_correction");
}

void LiyuPinyinBatchProcessor::ClearRepair(Context* context, bool* had_hints) {
  const bool had = had_hints ? *had_hints : !repair_.hints.empty();
  repair_.has_pending = false;
  repair_.pending_raw.clear();
  repair_.pending_cost = 0;
  if (had || !repair_.hints.empty()) {
    repair_.hints.clear();
    if (context) {
      // Both properties, always: a hint published with a cost also published
      // the touch line, and a stale touch line would credit the next input.
      context->set_property(kHintsProperty, "");
      context->set_property(kTouchProperty, "");
    }
  }
}

void LiyuPinyinBatchProcessor::PublishHints(Context* context) {
  if (!context) {
    return;
  }
  std::string joined;
  std::string touch;
  for (size_t i = 0; i < repair_.hints.size(); ++i) {
    const RepairHint& hint = repair_.hints[i];
    if (i > 0) {
      joined.push_back(';');
    }
    char token[24];
    std::snprintf(token, sizeof(token), "%d:%c:%c", hint.pos, hint.typed,
                  hint.alternate);
    joined.append(token);
    if (hint.cost > 0) {
      if (!touch.empty()) {
        touch.push_back(';');
      }
      char priced[32];
      std::snprintf(priced, sizeof(priced), "%d:%c:%c:%d", hint.pos, hint.typed,
                    hint.alternate, hint.cost);
      touch.append(priced);
    }
  }
  context->set_property(kHintsProperty, joined);
  context->set_property(kTouchProperty, touch);
}

bool LiyuPinyinBatchProcessor::RepairProcess(const KeyEvent& key_event) {
  if (!repair_active_ || !engine_ || !engine_->context()) {
    return false;
  }
  if (key_event.modifier() != 0) {
    return false;
  }
  Context* ctx = engine_->context();

  if (!repair_.hints.empty() &&
      repair_.hints.back().pos > static_cast<int>(ctx->input().size())) {
    repair_.hints.pop_back();
    PublishHints(ctx);
  }

  const int code = key_event.keycode();
  const int message = code - kRepairBase;
  if (message >= 0 && message < kRepairCombos * kRepairCostBuckets) {
    // bucket 0 is the original two-letter code, so an old client's key decodes to
    // exactly the same hint it always did.
    const int cost = message / kRepairCombos;
    const int letters = message % kRepairCombos;
    const char typed = static_cast<char>(letters / kRepairLetters + 'a');
    const char alternate = static_cast<char>(letters % kRepairLetters + 'a');
    repair_.has_pending = false;
    repair_.pending_raw.clear();
    repair_.pending_cost = 0;
    if (typed != alternate && RepairEligible(ctx)) {
      repair_.has_pending = true;
      repair_.pending_raw = ctx->input();
      repair_.pending_typed = typed;
      repair_.pending_alternate = alternate;
      repair_.pending_cost = cost;
    }
    return true;
  }

  // The native composition listener runs before this update listener, so any
  // editor key must clear the evidence before it rebuilds a menu.
  if (!AppendKey(code)) {
    ClearRepair(ctx, nullptr);
    return false;
  }

  if (!repair_.has_pending) {
    return false;
  }
  const bool matches = code == repair_.pending_typed &&
                       repair_.pending_raw == ctx->input() && RepairEligible(ctx);
  repair_.has_pending = false;
  repair_.pending_raw.clear();
  if (!matches) {
    return false;
  }
  const int pos = static_cast<int>(ctx->input().size()) + 1;
  std::vector<RepairHint> kept;
  kept.reserve(repair_.hints.size() + 1);
  for (const RepairHint& hint : repair_.hints) {
    if (hint.pos < pos) {
      kept.push_back(hint);
    }
  }
  // Two recent confirmed offsets are enough for the bounded repair policy.
  if (kept.size() >= 2) {
    kept.erase(kept.begin());
  }
  kept.push_back(RepairHint{pos, repair_.pending_typed,
                            repair_.pending_alternate, repair_.pending_cost});
  repair_.hints = std::move(kept);
  PublishHints(ctx);
  return false;
}

ProcessResult LiyuPinyinBatchProcessor::Append(Context* context,
                                               const std::string& letters) {
  if (!context->PushInput(letters)) {
    return kNoop;
  }
  context->ConfirmPreviousSelection();
  return kAccepted;
}

ProcessResult LiyuPinyinBatchProcessor::ProcessKeyEvent(
    const KeyEvent& key_event) {
  if (RepairProcess(key_event)) {
    return kAccepted;
  }
  if (key_event.modifier() != 0 || !batch_available_ || !engine_ ||
      !engine_->context()) {
    return kNoop;
  }
  Context* ctx = engine_->context();
  const int code = key_event.keycode();

  const int count = code - kParkBase;
  if (count > 0 && count <= kParkLimit) {
    has_batch_letters_ = false;
    batch_letters_.clear();
    if (!BatchEligible(ctx) || ctx->input().size() <= static_cast<size_t>(count)) {
      return kNoop;
    }
    const std::string prefix = ctx->input().substr(
        0, ctx->input().size() - static_cast<size_t>(count));
    parked_suffix_ = ctx->input().substr(prefix.size());
    has_parked_suffix_ = true;
    // Recreate the source input; filters can read the entire raw input.
    ctx->Clear();
    return ctx->PushInput(prefix) ? kAccepted : kNoop;
  }

  if (code == kBatchRestore) {
    const bool had = has_parked_suffix_;
    const std::string suffix = parked_suffix_;
    has_parked_suffix_ = false;
    parked_suffix_.clear();
    // No native commit occurred, so AsciiComposer already holds these keys.
    return had ? Append(ctx, suffix) : kNoop;
  }

  if (code == kBatchStart) {
    has_parked_suffix_ = false;
    parked_suffix_.clear();
    if (BatchEligible(ctx)) {
      has_batch_letters_ = true;
      batch_letters_.clear();
      return kAccepted;
    }
    has_batch_letters_ = false;
    return kNoop;
  }

  if (!has_batch_letters_) {
    return kNoop;
  }
  const int expected = code - kBatchEndBase;
  if (expected > 0 && expected <= kBatchLimit) {
    has_batch_letters_ = false;
    std::vector<char> letters = std::move(batch_letters_);
    batch_letters_.clear();
    if (static_cast<int>(letters.size()) != expected) {
      return kNoop;
    }
    // A string append sends one native context update for the entire run.
    return Append(ctx, std::string(letters.begin(), letters.end()));
  }
  if (code == kBatchCancel) {
    has_batch_letters_ = false;
    batch_letters_.clear();
    return kAccepted;
  }
  // These are real letter events.  AsciiComposer records them before this
  // processor runs.
  if (code >= 'a' && code <= 'z' && code != 'v' &&
      batch_letters_.size() < static_cast<size_t>(kBatchLimit)) {
    batch_letters_.push_back(static_cast<char>(code));
    return kAccepted;
  }
  has_batch_letters_ = false;
  batch_letters_.clear();
  return kNoop;
}

}  // namespace rime::liyu
