// SPDX-License-Identifier: GPL-3.0-or-later
#include "filters/correction_context_filter.h"

#include <algorithm>
#include <cctype>
#include <deque>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include <rime/candidate.h>
#include <rime/commit_history.h>
#include <rime/common.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/key_event.h>
#include <rime/translation.h>

#include "core/pinyin_normalizer.h"

namespace rime::liyu {

namespace {

constexpr size_t kMaxCandidates = 8;
constexpr size_t kMaxInputLength = 80;
constexpr size_t kMaxTokens = 6;
constexpr size_t kMaxTransitions = 64;
constexpr size_t kMaxTokenBytes = 96;
constexpr const char* kResetOption = "experimental_correction_context_reset";

constexpr const char* kContextOptions[] = {
    "experimental_correction_context",
    "smart_correction",
    "smart_sensitive_input",
    "ascii_mode",
};

bool IsContextOption(std::string_view name) {
  for (const char* opt : kContextOptions) {
    if (name == opt) {
      return true;
    }
  }
  return false;
}

bool StartsWith(std::string_view text, std::string_view prefix) {
  return text.size() >= prefix.size() && text.substr(0, prefix.size()) == prefix;
}

bool IsAllLowerAlphaOrApostrophe(std::string_view input) {
  if (input.empty()) {
    return false;
  }
  for (unsigned char ch : input) {
    if (!((ch >= 'a' && ch <= 'z') || ch == '\'')) {
      return false;
    }
  }
  return true;
}

bool IsActive(const Context* context) {
  return context &&
         context->get_option("experimental_correction_context") &&
         context->get_option("smart_correction");
}

bool IsObservationBlocked(const Context* context) {
  return context &&
         (context->get_option("smart_sensitive_input") ||
          context->get_option("ascii_mode"));
}

bool IsUserPhrase(const an<Candidate>& cand) {
  if (cand->type() == "user_phrase") {
    return true;
  }
  auto genuine = Candidate::GetGenuineCandidate(cand);
  return genuine && genuine->type() == "user_phrase";
}

std::string NormalizeCommit(std::string_view value) {
  std::string out;
  out.reserve(value.size());
  bool in_space = false;
  for (unsigned char ch : value) {
    if (ch == '\r' || ch == '\n' || std::isspace(ch)) {
      if (!out.empty()) {
        in_space = true;
      }
    } else {
      if (in_space) {
        out.push_back(' ');
        in_space = false;
      }
      out.push_back(static_cast<char>(ch));
    }
  }
  if (out.size() > kMaxTokenBytes) {
    out = out.substr(out.size() - kMaxTokenBytes);
  }
  return out;
}

// clean_correction_context.lua:152 uses text:find('[。！？!?]').  Lua patterns
// work on bytes, so the character class matches any single byte equal to one
// of the bytes of those five characters: 21 3F E3 80 82 EF BC 81 9F.  That is
// why ordinary Chinese text also resets the context in the Lua baseline.
bool HasSentenceEndPunct(std::string_view text) {
  for (char ch : text) {
    const unsigned char byte = static_cast<unsigned char>(ch);
    switch (byte) {
      case 0x21:  // '!'
      case 0x3F:  // '?'
      case 0x80:  // 2nd byte of 。 ！
      case 0x81:  // final byte of ！ or 2nd byte of ？ ...
      case 0x82:  // final byte of 。
      case 0x9F:  // final byte of ？
      case 0xBC:  // 2nd byte of ！ and ？
      case 0xE3:  // lead byte of 。
      case 0xEF:  // lead byte of ！ and ？
        return true;
      default:
        break;
    }
  }
  return false;
}

bool IsExactSpelling(const an<Candidate>& cand,
                     std::string_view input,
                     std::string_view normalized_input) {
  if (cand->start() != 0 || cand->end() != input.size()) {
    return false;
  }
  std::string value = ExtractSpelling(cand->comment());
  if (value.empty()) {
    auto genuine = Candidate::GetGenuineCandidate(cand);
    if (genuine) {
      value = ExtractSpelling(genuine->comment());
    }
  }
  return !value.empty() && value == normalized_input;
}

struct ContextRecord {
  an<Candidate> candidate;
  size_t index = 0;  // 1-based original index
  bool ineligible = false;
  int score = 0;
};

class BufferedPassthroughTranslation : public Translation {
 public:
  BufferedPassthroughTranslation(std::deque<an<Candidate>> buffered,
                                 an<Translation> tail)
      : buffered_(std::move(buffered)), tail_(std::move(tail)) {
    if (buffered_.empty()) {
      AdvanceTail();
    } else {
      set_exhausted(false);
    }
  }

  bool Next() override {
    if (exhausted()) {
      return false;
    }
    if (!buffered_.empty()) {
      buffered_.pop_front();
      if (!buffered_.empty()) {
        return true;
      }
      AdvanceTail();
      return true;
    }
    if (tail_ && !tail_->exhausted()) {
      tail_->Next();
      AdvanceTail();
    } else {
      current_tail_.reset();
      set_exhausted(true);
    }
    return true;
  }

  an<Candidate> Peek() override {
    if (exhausted()) {
      return nullptr;
    }
    if (!buffered_.empty()) {
      return buffered_.front();
    }
    return current_tail_;
  }

 private:
  void AdvanceTail() {
    while (tail_ && !tail_->exhausted()) {
      auto cand = tail_->Peek();
      if (cand) {
        current_tail_ = std::move(cand);
        set_exhausted(false);
        return;
      }
      tail_->Next();
    }
    current_tail_.reset();
    set_exhausted(true);
  }

  std::deque<an<Candidate>> buffered_;
  an<Translation> tail_;
  an<Candidate> current_tail_;
};

}  // namespace

LiyuCorrectionContextFilter::LiyuCorrectionContextFilter(const Ticket& ticket)
    : Filter(ticket), TagMatching(ticket) {
  if (!engine_ || !engine_->context()) {
    return;
  }
  Context* context = engine_->context();
  ClearContext(context);
  for (const char* name : kContextOptions) {
    option_values_[name] = context->get_option(name);
  }

  // Connect at_front so reset runs before librime's ConcreteEngine::OnOptionUpdate.
  connections_.push_back(context->option_update_notifier().connect(
      [this, context](Context* callback_context, const string& name) {
        Context* current = callback_context ? callback_context : context;
        if (name == kResetOption && current->get_option(name)) {
          ClearContext(current);
          current->set_option(name, false);
        } else if (IsContextOption(name)) {
          bool value = current->get_option(name);
          auto it = option_values_.find(name);
          if (it == option_values_.end() || it->second != value) {
            option_values_[name] = value;
            ClearContext(current);
          }
        }
      },
      boost::signals2::at_front));

  connections_.push_back(context->unhandled_key_notifier().connect(
      [context](Context* callback_context, const KeyEvent& /*key_event*/) {
        Context* current = callback_context ? callback_context : context;
        if (!IsActive(current) || IsObservationBlocked(current)) {
          current->commit_history().clear();
        }
      }));

  connections_.push_back(context->commit_notifier().connect(
      [this, context](Context* callback_context) {
        OnCommit(callback_context ? callback_context : context);
      }));
}

LiyuCorrectionContextFilter::~LiyuCorrectionContextFilter() {
  for (auto& conn : connections_) {
    conn.disconnect();
  }
  connections_.clear();
  Reset();
}

void LiyuCorrectionContextFilter::Reset() {
  state_ = State{};
}

void LiyuCorrectionContextFilter::ClearContext(Context* context) {
  Reset();
  if (context) {
    context->commit_history().clear();
  }
}

void LiyuCorrectionContextFilter::Remember(const std::string& value) {
  std::string text = NormalizeCommit(value);
  if (text.empty()) {
    return;
  }
  if (state_.last_token.has_value() && *state_.last_token != text) {
    std::string key;
    key.reserve(state_.last_token->size() + 1 + text.size());
    key.append(*state_.last_token);
    key.push_back('\x1f');
    key.append(text);
    auto it = state_.transitions.find(key);
    if (it == state_.transitions.end()) {
      state_.transition_order.push_back(key);
      state_.transitions.emplace(std::move(key), 1);
    } else {
      it->second += 1;
    }
    while (state_.transition_order.size() > kMaxTransitions) {
      std::string oldest = std::move(state_.transition_order.front());
      state_.transition_order.pop_front();
      state_.transitions.erase(oldest);
    }
  }
  state_.tokens.push_back(text);
  while (state_.tokens.size() > kMaxTokens) {
    state_.tokens.pop_front();
  }
  state_.last_token = text;
  if (HasSentenceEndPunct(text)) {
    Reset();
  }
}

void LiyuCorrectionContextFilter::OnCommit(Context* context) {
  if (!IsActive(context) || IsObservationBlocked(context)) {
    ClearContext(context);
    return;
  }
  std::string text = context->GetCommitText();
  if (!text.empty()) {
    Remember(text);
  }
}

bool LiyuCorrectionContextFilter::ResetIfRequested(Context* context) {
  if (context->get_option(kResetOption)) {
    ClearContext(context);
    context->set_option(kResetOption, false);
  }
  return IsActive(context);
}

an<Translation> LiyuCorrectionContextFilter::Apply(
    an<Translation> translation,
    CandidateList* /*candidates*/) {
  if (!translation || translation->exhausted() || !engine_ ||
      !engine_->context()) {
    return translation;
  }
  Context* context = engine_->context();
  if (!ResetIfRequested(context)) {
    return translation;
  }

  const std::string& input = context->input();
  if (input.size() < 3 || input.size() > kMaxInputLength ||
      !IsAllLowerAlphaOrApostrophe(input) ||
      context->get_option("ascii_mode") ||
      context->get_option("smart_sensitive_input")) {
    return translation;
  }

  if (state_.transition_order.empty() || !state_.last_token.has_value()) {
    return translation;
  }

  std::vector<ContextRecord> records;
  records.reserve(kMaxCandidates);
  while (!translation->exhausted() && records.size() < kMaxCandidates) {
    auto cand = translation->Peek();
    translation->Next();
    if (!cand) {
      continue;
    }
    ContextRecord rec;
    rec.candidate = std::move(cand);
    rec.index = records.size() + 1;
    records.push_back(std::move(rec));
  }
  if (records.empty()) {
    return New<FifoTranslation>();
  }

  auto build_output = [&]() -> an<Translation> {
    std::deque<an<Candidate>> out;
    for (auto& rec : records) {
      out.push_back(std::move(rec.candidate));
    }
    return New<BufferedPassthroughTranslation>(std::move(out),
                                               std::move(translation));
  };

  // can_reorder check
  bool can_reorder = true;
  if (records.size() < 2) {
    can_reorder = false;
  } else {
    const auto& first = records[0].candidate;
    const std::string& first_type = first->type();
    if (first->start() != 0 || first_type == "punct" ||
        StartsWith(first_type, "clean_") || IsUserPhrase(first)) {
      can_reorder = false;
    } else {
      const std::string normalized_input = NormalizeSpelling(input);
      bool blocked = false;
      for (auto& rec : records) {
        const auto& cand = rec.candidate;
        const std::string& cand_type = cand->type();
        if (IsUserPhrase(cand) ||
            IsExactSpelling(cand, input, normalized_input)) {
          blocked = true;
        }
        if (cand->start() != 0 || cand->end() != input.size() ||
            cand_type == "completion" || cand_type == "punct" ||
            StartsWith(cand_type, "clean_")) {
          rec.ineligible = true;
        }
      }
      if (blocked) {
        can_reorder = false;
      }
    }
  }

  if (!can_reorder) {
    return build_output();
  }

  const std::string& last_token = *state_.last_token;
  ContextRecord* best = nullptr;
  for (auto& rec : records) {
    if (rec.index > 1 && !rec.ineligible) {
      std::string key;
      key.reserve(last_token.size() + 1 + rec.candidate->text().size());
      key.append(last_token);
      key.push_back('\x1f');
      key.append(rec.candidate->text());
      auto it = state_.transitions.find(key);
      rec.score = (it != state_.transitions.end()) ? it->second : 0;
      if (rec.score > 0 &&
          (!best || rec.score > best->score ||
           (rec.score == best->score && rec.index < best->index))) {
        best = &rec;
      }
    }
  }

  if (!best || best->index <= 2) {
    return build_output();
  }

  size_t best_pos = best->index - 1;
  ContextRecord chosen = std::move(records[best_pos]);
  records.erase(records.begin() + static_cast<ptrdiff_t>(best_pos));
  records.insert(records.begin() + 1, std::move(chosen));
  return build_output();
}

}  // namespace rime::liyu
