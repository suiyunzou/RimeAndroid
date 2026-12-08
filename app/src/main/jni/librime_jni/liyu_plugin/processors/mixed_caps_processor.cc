// SPDX-License-Identifier: GPL-3.0-or-later
#include "processors/mixed_caps_processor.h"

#include <string>

#include <rime/context.h>
#include <rime/engine.h>
#include <rime/key_event.h>

namespace rime::liyu {

namespace {

constexpr const char kTag[] = "liyu_mixed_caps";
constexpr int kFirstVirtualCap = 0x0100e000;

bool HasUpperAscii(std::string_view text) {
  for (char ch : text) {
    if (ch >= 'A' && ch <= 'Z') {
      return true;
    }
  }
  return false;
}

bool AllLettersOrApostrophes(std::string_view text) {
  for (char ch : text) {
    const bool upper = ch >= 'A' && ch <= 'Z';
    const bool lower = ch >= 'a' && ch <= 'z';
    if (!upper && !lower && ch != '\'') {
      return false;
    }
  }
  return true;
}

}  // namespace

LiyuMixedCapsProcessor::LiyuMixedCapsProcessor(const Ticket& ticket)
    : Processor(ticket) {
  if (!engine_ || !engine_->context()) {
    return;
  }
  Context* context = engine_->context();
  reset_connection_ = context->update_notifier().connect(
      [this](Context* ctx) {
        if (!ctx) {
          return;
        }
        if (Active() && !HasUpperAscii(ctx->input())) {
          ctx->set_property(kTag, "");
        }
      });
  connected_ = true;
}

LiyuMixedCapsProcessor::~LiyuMixedCapsProcessor() {
  if (connected_) {
    reset_connection_.disconnect();
    connected_ = false;
  }
}

bool LiyuMixedCapsProcessor::Active() const {
  return engine_ && engine_->context() &&
         engine_->context()->get_property(kTag) == "1";
}

ProcessResult LiyuMixedCapsProcessor::ProcessKeyEvent(
    const KeyEvent& key_event) {
  if (!engine_ || !engine_->context()) {
    return kNoop;
  }
  Context* ctx = engine_->context();
  if (key_event.release() || ctx->get_option("ascii_mode")) {
    return kNoop;
  }
  const int code = key_event.keycode();
  const int offset = code - kFirstVirtualCap;
  if (offset >= 0 && offset < 26 && AllLettersOrApostrophes(ctx->input()) &&
      (Active() || !HasUpperAscii(ctx->input()))) {
    ctx->set_property(kTag, "1");
    ctx->PushInput(std::string(1, static_cast<char>('A' + offset)));
    return kAccepted;
  }
  if (Active() && key_event.modifier() == 0 &&
      ((code >= 'a' && code <= 'z') || code == '\'')) {
    ctx->PushInput(std::string(1, static_cast<char>(code)));
    return kAccepted;
  }
  return kNoop;
}

}  // namespace rime::liyu
