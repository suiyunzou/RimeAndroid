// SPDX-License-Identifier: GPL-3.0-or-later
#include "filters/correction_marker_filter.h"

#include <string>
#include <string_view>
#include <utility>

#include <rime/candidate.h>
#include <rime/common.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/gear/translator_commons.h>
#include <rime/translation.h>

#include "core/pinyin_normalizer.h"

namespace rime::liyu {

namespace {

constexpr const char* kLogPrefix = "CORRECTION_MARKER\t";
// The app's parser (`CorrectionPresentation.parse`) refuses a typed field longer
// than 80 characters and a reading longer than 160 bytes, and drops the whole
// marker when it does.  Marking a row the parser would reject is worse than
// leaving it unmarked: the row would still look like an ordinary reading in the
// menu and would carry a dead prefix into the black-box record.
constexpr size_t kMaxTypedLength = 80;
constexpr size_t kMaxReadingLength = 160;
// `uniquifier` and the two simplifier passes can stack on one row; four levels
// cover that with room to spare, and the loop stops at the first object that
// owns its own comment anyway.
constexpr int kMaxWrapperDepth = 4;

// True when the composition input is plain lowercase keys.  The protocol's typed
// field is `[a-z']` only, so an input with an uppercase letter, a digit (number
// memory), a tone mark or a symbol cannot go into a marker the app will accept.
bool IsPlainTypedInput(std::string_view input) {
  if (input.empty() || input.size() > kMaxTypedLength) {
    return false;
  }
  for (unsigned char ch : input) {
    if (!((ch >= 'a' && ch <= 'z') || ch == '\'')) {
      return false;
    }
  }
  return true;
}

// True when `value` is a pinyin spelling and nothing else: lowercase letters,
// tone marks, spaces and apostrophes.
//
// `FoldToneAndCompact` maps every tone-marked vowel to its base letter, drops the
// separators and passes anything it does not recognise through unchanged, so the
// folded form is all `[a-z]` exactly when the original was a spelling.  The ASCII
// scan in front of it keeps the separators to the two the app accepts: a tab, a
// newline or a U+2019 apostrophe would make `CorrectionPresentation.parse`
// reject the entire comment.
bool IsSpelling(std::string_view value) {
  if (value.empty() || value.size() > kMaxReadingLength) {
    return false;
  }
  for (unsigned char ch : value) {
    if (ch < 0x80u && !((ch >= 'a' && ch <= 'z') || ch == ' ' || ch == '\'')) {
      return false;
    }
  }
  const std::string folded = FoldToneAndCompact(value);
  if (folded.empty()) {
    return false;
  }
  for (unsigned char ch : folded) {
    if (ch < 'a' || ch > 'z') {
      return false;
    }
  }
  return true;
}

// The candidate object whose `comment()` the menu shows, unwrapped through the
// wrappers that only forward the comment.
//
// `uniquifier` and the simplifier passes hand the menu `UniquifiedCandidate` /
// `ShadowCandidate` objects.  A wrapper that carries a comment of its own owns
// the text and there is nothing here to rewrite, so that row is left alone
// (nullptr).  A wrapper that forwards its item's comment is transparent: the
// item is the object to edit.  Editing the wrapper instead would either fail
// (neither wrapper has a setter) or replace the candidate the translators cast
// back to `Phrase` when they learn the pick.
an<Candidate> CommentOwner(const an<Candidate>& candidate) {
  an<Candidate> current = candidate;
  for (int depth = 0; depth < kMaxWrapperDepth; ++depth) {
    if (auto uniquified = As<UniquifiedCandidate>(current)) {
      if (uniquified->items().empty()) {
        return nullptr;
      }
      an<Candidate> inner = uniquified->items().front();
      if (!inner || inner->comment() != current->comment()) {
        return nullptr;
      }
      current = inner;
      continue;
    }
    if (auto shadow = As<ShadowCandidate>(current)) {
      an<Candidate> inner = shadow->item();
      if (!inner || inner->comment() != current->comment()) {
        return nullptr;
      }
      current = inner;
      continue;
    }
    return current;
  }
  return nullptr;
}

// Replace the comment of `owner`.  Only the two classes the engine builds from a
// dictionary entry have a setter; a row from anywhere else is left untouched.
bool SetComment(const an<Candidate>& owner, const std::string& comment) {
  if (auto phrase = As<Phrase>(owner)) {
    phrase->set_comment(comment);
    return true;
  }
  if (auto simple = As<SimpleCandidate>(owner)) {
    simple->set_comment(comment);
    return true;
  }
  return false;
}

// Streams the wrapped translation unchanged and writes the correction header
// into the rows that need one, on the way out.
//
// Nothing here may add, drop or reorder a row: `Next()` forwards verbatim and
// only the comment of an already-emitted candidate is edited, so the menu the
// engine prepares is the same list in the same order with the same weights.
class CorrectionMarkerTranslation : public Translation {
 public:
  CorrectionMarkerTranslation(an<Translation> translation, Engine* engine)
      : translation_(std::move(translation)), engine_(engine) {
    Advance();
  }

  bool Next() override {
    if (exhausted()) {
      return false;
    }
    current_.reset();
    if (translation_ && !translation_->exhausted()) {
      translation_->Next();
    }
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
      an<Candidate> candidate = translation_->Peek();
      if (!candidate) {
        translation_->Next();
        continue;
      }
      Mark(candidate);
      current_ = std::move(candidate);
      set_exhausted(false);
      return;
    }
    current_.reset();
    set_exhausted(true);
  }

  void Mark(const an<Candidate>& candidate) {
    const std::string comment = candidate->comment();
    // The menu may ask for the same row more than once (paging, highlight
    // moves).  After the first pass the row carries the prefix, so this is also
    // the memo: nothing below runs twice for a marked row.
    if (comment.empty() || HasCorrectionMarker(comment)) {
      return;
    }
    std::string marked = Decide(*candidate, comment);
    if (marked.empty() || marked == comment) {
      return;
    }
    an<Candidate> owner = CommentOwner(candidate);
    if (!owner || !SetComment(owner, marked)) {
      return;
    }
    LOG(INFO) << kLogPrefix << "text=" << candidate->text()
              << " input=" << (engine_ && engine_->context()
                                   ? engine_->context()->input()
                                   : std::string())
              << " comment=" << owner->comment();
  }

  // The comment to write, or an empty string when the row keeps the one it has.
  std::string Decide(const Candidate& candidate, const std::string& comment) {
    if (!engine_) {
      return {};
    }
    Context* context = engine_->context();
    // A protected composition (password field) is never rewritten: nothing the
    // app shows in that state comes back through the menu.
    if (!context || context->get_option("smart_sensitive_input")) {
      return {};
    }
    const std::string& input = context->input();
    if (!IsPlainTypedInput(input)) {
      return {};
    }
    // "The reading covers the whole input": a row that starts at the first key
    // and reaches the last one.  A prefix row (the `shu` of `shurfa`) or a row
    // that stops short is a word from part of the input, not a reading of it.
    if (candidate.start() != 0 || candidate.end() < input.size()) {
      return {};
    }
    const std::string_view value = StripDiagnosticSuffix(comment);
    if (!IsSpelling(value)) {
      return {};
    }
    const std::string reading(value);
    // Same test the two repair channels use: the letters must differ from the
    // typed keys, must not merely continue them, and must keep at least two
    // thirds of them in order.  A dictionary word that happens to be reachable
    // from the typed keys by a fuzzy or abbreviated match therefore stays
    // unmarked, and so does every row whose reading is exactly what was typed.
    if (!IsCorrectionReading(input, reading)) {
      return {};
    }
    std::string marked = MarkCorrectionComment(input, reading);
    if (marked == reading) {
      return {};
    }
    return marked;
  }

  an<Translation> translation_;
  Engine* engine_ = nullptr;
  an<Candidate> current_;
};

}  // namespace

LiyuCorrectionMarkerFilter::LiyuCorrectionMarkerFilter(const Ticket& ticket)
    : Filter(ticket), TagMatching(ticket) {}

an<Translation> LiyuCorrectionMarkerFilter::Apply(an<Translation> translation,
                                                  CandidateList* /*candidates*/) {
  if (!engine_ || !translation) {
    return translation;
  }
  return New<CorrectionMarkerTranslation>(std::move(translation), engine_);
}

}  // namespace rime::liyu
