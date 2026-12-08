// SPDX-License-Identifier: GPL-3.0-or-later
#include "filters/emoji_gate_filter.h"

#include <algorithm>
#include <string_view>

#include <rime/candidate.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/translation.h>

#include "filters/emoji_gate_data.h"

namespace rime::liyu {

namespace {

bool IsEmojiCandidateText(std::string_view text) {
  return std::binary_search(kEmojiSet, kEmojiSet + kEmojiSetSize, text);
}

class EmojiGateTranslation : public Translation {
 public:
  explicit EmojiGateTranslation(an<Translation> translation)
      : translation_(std::move(translation)) {
    Advance();
  }

  bool Next() override {
    if (exhausted()) {
      return false;
    }
    current_.reset();
    if (!translation_ || translation_->exhausted()) {
      set_exhausted(true);
      return true;
    }
    translation_->Next();
    Advance();
    return true;
  }

  an<Candidate> Peek() override {
    if (exhausted()) {
      return nullptr;
    }
    return current_;
  }

 private:
  void Advance() {
    while (translation_ && !translation_->exhausted()) {
      auto cand = translation_->Peek();
      if (!cand) {
        translation_->Next();
        continue;
      }
      if (!IsEmojiCandidateText(cand->text())) {
        current_ = std::move(cand);
        set_exhausted(false);
        return;
      }
      translation_->Next();
    }
    current_.reset();
    set_exhausted(true);
  }

  an<Translation> translation_;
  an<Candidate> current_;
};

}  // namespace

LiyuEmojiGateFilter::LiyuEmojiGateFilter(const Ticket& ticket)
    : Filter(ticket), TagMatching(ticket) {}

an<Translation> LiyuEmojiGateFilter::Apply(an<Translation> translation,
                                           CandidateList* /*candidates*/) {
  if (!translation || translation->exhausted()) {
    return translation;
  }
  if (engine_ && engine_->context() && engine_->context()->get_option("emoji")) {
    return translation;
  }
  return New<EmojiGateTranslation>(std::move(translation));
}

}  // namespace rime::liyu
