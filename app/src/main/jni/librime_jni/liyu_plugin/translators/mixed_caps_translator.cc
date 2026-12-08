// SPDX-License-Identifier: GPL-3.0-or-later
#include "translators/mixed_caps_translator.h"

#include <string>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

#include <rime/candidate.h>
#include <rime/engine.h>
#include <rime/gear/translator_commons.h>
#include <rime/segmentation.h>
#include <rime/translation.h>

#include "core/compatibility_matcher.h"

namespace rime::liyu {

namespace {

constexpr const char kTag[] = "liyu_mixed_caps";

bool AllUpperAscii(std::string_view text) {
  if (text.empty()) {
    return false;
  }
  for (char ch : text) {
    if (ch < 'A' || ch > 'Z') {
      return false;
    }
  }
  return true;
}

bool IsUpperAscii(char ch) {
  return ch >= 'A' && ch <= 'Z';
}

// The Lua source builds `spelling` by replacing every upper-case run with "~"
// and remembering the run under the 0-based offset it occupied in `spelling`.
struct ReservedSpelling {
  std::string spelling;
  std::unordered_map<size_t, std::string> spans;
  size_t span_count = 0;
};

ReservedSpelling ReserveUpperCaseRuns(std::string_view raw) {
  ReservedSpelling reserved;
  reserved.spelling.reserve(raw.size());
  size_t removed = 0;
  size_t index = 0;
  while (index < raw.size()) {
    if (!IsUpperAscii(raw[index])) {
      reserved.spelling.push_back(raw[index]);
      ++index;
      continue;
    }
    const size_t run_start = index;
    while (index < raw.size() && IsUpperAscii(raw[index])) {
      ++index;
    }
    const std::string span(raw.substr(run_start, index - run_start));
    reserved.spans.emplace(run_start - removed, span);
    removed += span.size() - 1;
    reserved.spelling.push_back('~');
    ++reserved.span_count;
  }
  return reserved;
}

an<Candidate> MakeCandidate(size_t start,
                            size_t end,
                            const std::string& raw,
                            const std::string& text) {
  auto candidate = New<SimpleCandidate>(kTag, start, end, text, std::string());
  candidate->set_preedit(raw);
  return candidate;
}

class MixedCapsTranslation : public Translation {
 public:
  MixedCapsTranslation(an<Translation> translation,
                       size_t start,
                       size_t end,
                       std::string raw,
                       ReservedSpelling reserved)
      : translation_(std::move(translation)),
        start_(start),
        end_(end),
        raw_(std::move(raw)),
        reserved_(std::move(reserved)) {
    Advance();
  }

  bool Next() override {
    if (exhausted()) {
      return false;
    }
    current_.reset();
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
    if (fallback_done_) {
      current_.reset();
      set_exhausted(true);
      return;
    }
    while (!source_done_ && translation_ && !translation_->exhausted()) {
      an<Candidate> item = translation_->Peek();
      translation_->Next();
      if (!item) {
        continue;
      }
      // Sentences are consumed from the front; the first short candidate ends
      // the scan, exactly like the Lua `break` on `item._end < #spelling`.
      if (item->end() < reserved_.spelling.size()) {
        source_done_ = true;
        break;
      }
      auto sentence = As<Sentence>(item);
      if (!sentence) {
        continue;
      }
      const auto& lengths = sentence->word_lengths();
      const auto& words = sentence->components();
      if (lengths.size() != words.size()) {
        continue;
      }
      std::string text;
      size_t offset = 0;
      size_t restored = 0;
      for (size_t i = 0; i < words.size(); ++i) {
        auto span = reserved_.spans.find(offset);
        if (span != reserved_.spans.end()) {
          ++restored;
          text += span->second;
        } else {
          text += words[i].text;
        }
        offset += lengths[i];
      }
      if (restored == reserved_.span_count &&
          offset == reserved_.spelling.size() && !seen_.count(text)) {
        seen_.insert(text);
        current_ = MakeCandidate(start_, end_, raw_, text);
        set_exhausted(false);
        return;
      }
    }
    if (!source_done_ && translation_ && translation_->exhausted()) {
      source_done_ = true;
    }
    // The typed string itself is always offered last when nothing else matched.
    fallback_done_ = true;
    if (!seen_.count(raw_)) {
      seen_.insert(raw_);
      current_ = MakeCandidate(start_, end_, raw_, raw_);
      set_exhausted(false);
      return;
    }
    current_.reset();
    set_exhausted(true);
  }

  an<Translation> translation_;
  size_t start_;
  size_t end_;
  std::string raw_;
  ReservedSpelling reserved_;
  std::unordered_set<std::string> seen_;
  an<Candidate> current_;
  bool source_done_ = false;
  bool fallback_done_ = false;
};

}  // namespace

LiyuMixedCapsTranslator::LiyuMixedCapsTranslator(const Ticket& ticket)
    : Translator(ticket) {
  script_ =
      CompatibilityMatcher::CreateSubTranslator(engine_, "mixed_caps",
                                                "script_translator");
}

LiyuMixedCapsTranslator::~LiyuMixedCapsTranslator() {
  script_.reset();
}

an<Translation> LiyuMixedCapsTranslator::Query(const string& input,
                                               const Segment& segment) {
  if (!segment.HasTag(kTag)) {
    return nullptr;
  }
  if (AllUpperAscii(input)) {
    return New<UniqueTranslation>(MakeCandidate(segment.start, segment.end,
                                                input, input));
  }

  const ReservedSpelling reserved = ReserveUpperCaseRuns(input);
  an<Translation> translation;
  if (script_) {
    Segment model_segment(0, static_cast<int>(reserved.spelling.size()));
    model_segment.tags.insert("abc");
    translation = script_->Query(reserved.spelling, model_segment);
  }
  return New<MixedCapsTranslation>(std::move(translation), segment.start,
                                   segment.end, input, reserved);
}

}  // namespace rime::liyu
