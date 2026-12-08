// SPDX-License-Identifier: GPL-3.0-or-later
#include "filters/char_grammar_filter.h"

#include <algorithm>
#include <chrono>
#include <deque>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

#include <rime/candidate.h>
#include <rime/common.h>
#include <rime/config.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/gear/translator_commons.h>
#include <rime/resource.h>
#include <rime/schema.h>
#include <rime/service.h>
#include <rime/translation.h>

namespace rime::liyu {

namespace {

// One candidate page plus slack.  Pulling further forces the engine to
// materialise rows the user never sees, which costs latency on every keystroke.
constexpr size_t kBufferLimit = 32;
// How far the buffer may reach when the literal leader was not in the first
// page.  The correction channels are separate translators and the engine
// interleaves their rows ahead of the literal channel's, so the row that must
// stay first can sit past `kBufferLimit`; reaching it costs the poet steps for
// the extra rows, and only rows that actually miss it pay that.
constexpr size_t kLeaderPull = 64;
// A full-span candidate shorter than this is a word, not a sentence.
constexpr size_t kMinRepairChars = 2;
// How far a full-span row's reading may fall short of the typed letters: one
// dropped letter, the same allowance the repair lattice prices at two.
constexpr size_t kRepairCoverSlack = 2;
// Byte-exact marker the near-miss repair translator writes into
// `Candidate::comment()` (U+2063 INVISIBLE SEPARATOR + "local:correction|").
constexpr char kCorrectionPrefix[] = "\xe2\x81\xa3local:correction|";

const ResourceType kCharGrammarType = {"char_grammar", "", ".cpg"};

bool IsLowercasePinyinInput(std::string_view input) {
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

bool IsHan(uint32_t cp) {
  return (cp >= 0x3400 && cp <= 0x4DBF) || (cp >= 0x4E00 && cp <= 0x9FFF) ||
         (cp >= 0xF900 && cp <= 0xFAFF) || (cp >= 0x20000 && cp <= 0x323AF);
}

// Number of Han characters when the text decodes cleanly and is pure Han;
// zero otherwise, so a candidate mixing latin or punctuation is never scored.
size_t HanCharacterCount(std::string_view text) {
  if (text.empty()) {
    return 0;
  }
  size_t count = 0;
  size_t offset = 0;
  while (offset < text.size()) {
    const uint8_t first = static_cast<uint8_t>(text[offset]);
    size_t extra = 0;
    uint32_t value = 0;
    if (first < 0x80) {
      return 0;
    } else if ((first & 0xE0) == 0xC0) {
      extra = 1;
      value = first & 0x1F;
    } else if ((first & 0xF0) == 0xE0) {
      extra = 2;
      value = first & 0x0F;
    } else if ((first & 0xF8) == 0xF0) {
      extra = 3;
      value = first & 0x07;
    } else {
      return 0;
    }
    if (offset + extra >= text.size()) {
      return 0;
    }
    for (size_t i = 1; i <= extra; ++i) {
      const uint8_t next = static_cast<uint8_t>(text[offset + i]);
      if ((next & 0xC0) != 0x80) {
        return 0;
      }
      value = (value << 6) | (next & 0x3F);
    }
    if (!IsHan(value)) {
      return 0;
    }
    ++count;
    offset += extra + 1;
  }
  return count;
}

// True for the rows the near-miss repair channel contributed.  Row 1 belongs to
// the exact channel, so these are the rows that must not climb into it.
//
// Two markers, because the channel has two candidate shapes: the parse repair
// writes the correction prefix into `comment()`, while a key repair is shipped as
// an ordinary `missing_letter` reading so the menu can show the real spelling.
// Recognising only the prefix left every key repair classified as an exact row -
// which both let it compete for row 1 and kept it out of the row-2 slot, so the
// row that `bihaoma`/`changhonggongju` need was never offered.
// True for the one row the repair translator promises the menu: the literal
// leader.  The correction channels are separate translators and the engine
// interleaves their rows ahead of the literal ones, so row 1 has to be found by
// this tag rather than by position.  Without it the first row of the menu is
// whichever corrected sentence the corrector ranked first, and on the frozen
// 1100-row set that is not the literal first row on a quarter of the inputs.
constexpr char kLiteralLeaderType[] = "liyu_literal_leader";

bool IsLiteralLeader(const an<Candidate>& candidate) {
  return candidate && candidate->type() == kLiteralLeaderType;
}

bool IsRepairCandidate(const an<Candidate>& candidate) {
  if (!candidate) {
    return false;
  }
  const std::string type = candidate->type();
  if (type == "local_correction" || type == "missing_letter") {
    return true;
  }
  const std::string comment = candidate->comment();
  constexpr size_t prefix_size = sizeof(kCorrectionPrefix) - 1;
  return comment.size() >= prefix_size &&
         comment.compare(0, prefix_size, kCorrectionPrefix, prefix_size) == 0;
}

// True when the row may stand for the corrected sentence in row 2.
//
// The engine's own classification of a row whose reading only shares initials with
// the input is `abbrev_reading`: the 简拼 match `bihaoma` -> `不是那` (bú shì nà).
// That is not a correction of what was typed, so it may never take the row - the
// acceptance contract names this case explicitly.  Every other shape is allowed to
// compete: the syllable lattice's `missing_letter`/`local_correction`, the fuzzy
// channel's `neighbor_correction`, and the engine's own `phrase`/`sentence` rows -
// which is what a corrected *abbreviation* is (`caoweizhongygyuan` ->
// `曹魏中央官员` is a literal row, not a repair of ours).
bool IsAbbreviatedReading(const an<Candidate>& candidate) {
  return candidate && candidate->type() == "abbrev_reading";
}

// Letters in the row's pinyin reading.  The comment is the reading for every row
// the engine produces; our own correction rows prefix it with `input|reading`.
//
// Tone marks are precomposed in this tree (`cáo`), so a spelling letter is either
// ASCII or one of the Latin-1/Latin-Extended-A vowels (ü at U+00FC, the
// caron/macron set at U+01CD..U+01DC).  Nothing else in a comment is a letter.
size_t ReadingLetters(std::string_view comment) {
  const size_t bar = comment.rfind('|');
  if (bar != std::string_view::npos) {
    comment = comment.substr(bar + 1);
  }
  size_t letters = 0;
  for (size_t i = 0; i < comment.size();) {
    const uint8_t byte = static_cast<uint8_t>(comment[i]);
    if (byte < 0x80) {
      const char ch = static_cast<char>(byte);
      if (ch >= 'a' && ch <= 'z') ++letters;
      ++i;
      continue;
    }
    uint32_t codepoint = 0;
    size_t extra = 0;
    if ((byte & 0xE0) == 0xC0) {
      codepoint = byte & 0x1Fu;
      extra = 1;
    } else if ((byte & 0xF0) == 0xE0) {
      codepoint = byte & 0x0Fu;
      extra = 2;
    } else if ((byte & 0xF8) == 0xF0) {
      codepoint = byte & 0x07u;
      extra = 3;
    } else {
      ++i;
      continue;
    }
    if (i + extra >= comment.size()) break;
    for (size_t k = 1; k <= extra; ++k) {
      codepoint = (codepoint << 6) |
                  (static_cast<uint8_t>(comment[i + k]) & 0x3Fu);
    }
    i += extra + 1;
    if (codepoint >= 0x00C0 && codepoint <= 0x01DC) ++letters;
  }
  return letters;
}

struct Entry {
  an<Candidate> candidate;
  bool repair = false;   // produced by the near-miss repair channel
  bool leader = false;   // tagged by the repair translator as the literal leader
  bool spans_input = false;  // consumes the whole input as Han characters
  bool has_lm = false;   // the character model scored every Han character
  size_t chars = 0;      // Han characters in the text
  size_t letters = 0;    // letters in the row's pinyin reading
  double lm = 0.0;       // mean log-probability per Han character
  double weight = 0.0;   // the engine's own weight, used only as a tie-break
  size_t ordinal = 0;
};

class CharGrammarTranslation : public Translation {
 public:
  CharGrammarTranslation(an<Translation> upstream,
                         std::string input,
                         std::shared_ptr<const CharGrammarModel> model,
                         bool probe)
      : upstream_(std::move(upstream)),
        input_(std::move(input)),
        model_(std::move(model)),
        probe_(probe) {}

  bool Next() override {
    if (exhausted()) {
      return false;
    }
    EnsureInitialized();
    if (!queue_.empty()) {
      queue_.pop_front();
    }
    if (queue_.empty()) {
      PumpUpstream();
    }
    return !exhausted();
  }

  an<Candidate> Peek() override {
    if (exhausted()) {
      return nullptr;
    }
    EnsureInitialized();
    if (queue_.empty()) {
      PumpUpstream();
    }
    return exhausted() ? nullptr : queue_.front();
  }

 private:
 private:
  // ScoreText is pure in the text: the model is immutable and a trigram lookup
  // depends on nothing but the characters.  A menu is rebuilt on every keystroke
  // and consecutive menus share most of their rows, so one score per distinct text
  // per session replaces one score per row per keystroke.  That matters now that
  // every full-span row is scored rather than only the repair rows.
  CharGrammarModel::Score CachedScore(const std::string& text) {
    struct Cache {
      const void* model = nullptr;
      std::unordered_map<std::string, CharGrammarModel::Score> scores;
    };
    static thread_local Cache cache;
    if (cache.model != model_.get()) {
      cache.scores.clear();
      cache.model = model_.get();
    }
    if (cache.scores.size() > 8192) {
      cache.scores.clear();
    }
    auto found = cache.scores.find(text);
    if (found != cache.scores.end()) {
      return found->second;
    }
    // A char outside the model's table still gets the interpolated mass, so the
    // score is well defined for every text; only a text with no Han character at
    // all scores nothing.
    const CharGrammarModel::Score score = model_->ScoreText(text);
    cache.scores.emplace(text, score);
    return score;
  }

  void EnsureInitialized() {
    if (initialized_) {
      return;
    }
    initialized_ = true;
    // Probe-only: the cost this filter adds to one keystroke, split into the
    // upstream pull (poet steps to materialise the buffer) and the model scoring.
    const auto init_start = std::chrono::steady_clock::now();
    size_t scored = 0;
    std::vector<Entry> entries;
    size_t limit = kBufferLimit;
    bool leader_seen = false;
    while (upstream_ && !upstream_->exhausted() && entries.size() < limit) {
      an<Candidate> candidate = upstream_->Peek();
      upstream_->Next();
      if (!candidate) {
        continue;
      }
      Entry entry;
      entry.ordinal = entries.size();
      entry.candidate = candidate;
      const an<Candidate> genuine = Candidate::GetGenuineCandidate(candidate);
      auto phrase = As<Phrase>(genuine);
      entry.weight = phrase ? phrase->weight() : candidate->quality();
      const size_t chars = HanCharacterCount(candidate->text());
      const bool full_span =
          candidate->start() == 0 &&
          candidate->end() == static_cast<int>(input_.size());
      entry.repair = IsRepairCandidate(candidate);
      entry.leader = IsLiteralLeader(candidate);
      entry.chars = chars;
      entry.spans_input = full_span && chars > 0;
      entry.letters = ReadingLetters(candidate->comment());
      // Row 2 can only ever hold a full-span sentence that spells what was typed,
      // so a row that fails that test is not scored at all: judging it would cost
      // a model lookup for an answer the slot cannot use.
      if (model_ && full_span && chars >= kMinRepairChars &&
          Row2Eligible(candidate, chars, entry.letters)) {
        const CharGrammarModel::Score score = CachedScore(candidate->text());
        ++scored;
        if (score.count > 0 &&
            score.count == chars) {  // every Han char was scored
          entry.lm = score.log_prob / static_cast<double>(score.count);
          entry.has_lm = true;
        }
      }
      leader_seen = leader_seen || entry.leader;
      entries.push_back(std::move(entry));
      if (entries.size() >= kBufferLimit && !leader_seen) {
        limit = kLeaderPull;
      }
    }
    if (upstream_ && upstream_->exhausted() && entries.empty()) {
      set_exhausted(true);
      return;
    }
    // Reordering can bring two identical texts next to each other; the engine
    // only removes adjacent duplicates before this filter runs.  Keep the first
    // occurrence, which is the one the engine weighted highest.
    std::vector<Entry> unique;
    unique.reserve(entries.size());
    for (auto& entry : entries) {
      const std::string& text = entry.candidate->text();
      Entry* kept = nullptr;
      for (auto& candidate : unique) {
        if (candidate.candidate->text() == text) {
          kept = &candidate;
          break;
        }
      }
      if (!kept) {
        unique.push_back(std::move(entry));
        continue;
      }
      // The same text can arrive from both channels.  The exact channel owns
      // row 1, so it keeps the classification even when the repair copy came
      // first; the engine's own weight is already preserved on the kept row.
      if (kept->repair && !entry.repair) {
        kept->repair = false;
      }
      // The tag survives the merge: row 1 must hold the literal leader, whichever
      // copy of that text happened to be buffered first.
      if (entry.leader) {
        kept->leader = true;
      }
    }
    entries = std::move(unique);
    DumpRows("pre", entries);
    ArrangeRows(entries);
    DumpRows("post", entries);
    for (auto& entry : entries) {
      queue_.push_back(std::move(entry.candidate));
    }
    if (queue_.empty()) {
      set_exhausted(true);
      return;
    }
    set_exhausted(false);
    if (probe_) {
      const double total_ms = std::chrono::duration<double, std::milli>(
                                  std::chrono::steady_clock::now() - init_start)
                                  .count();
      LOG(INFO) << "CG_TIME\t" << input_ << "\trows=" << entries.size()
                << "\tscored=" << scored << "\tleader_pull=" << (limit == kLeaderPull ? 1 : 0)
                << "\tinit_ms=" << total_ms;
    }
  }

  // Row 1 belongs to the exact channel, row 2 to the sentence the model believes.
  //
  //  * Row 1 is the row the exact channel tagged as its leader, and nothing else.
  //    The model used to be allowed to re-pick it among the exact rows; that is a
  //    second opinion on the row the engine already decided, and on the 800-row
  //    clean set it moved 166 of them.  One row that changes per sentence is not a
  //    re-rank, it is a different keyboard, so the model no longer touches row 1.
  //    When no row carries the tag (the translator produced no literal reading at
  //    all) the first non-repair row keeps the slot, which is the old rule.
  //  * Row 2 is the highest-scoring sentence that consumes the whole input,
  //    whichever channel produced it.  It used to be the best *repair* row, which
  //    cost 13 abbreviation rows: a corrected abbreviation (`caoweizhongygyuan` ->
  //    `曹魏中央官员`) is an ordinary row of the engine, so the slot went to a
  //    lattice guess (`曹魏中观`) instead and pushed the right sentence to third.
  size_t LiteralLeader(const std::vector<Entry>& entries) const {
    for (size_t i = 0; i < entries.size(); ++i) {
      if (entries[i].leader) {
        return i;
      }
    }
    for (size_t i = 0; i < entries.size(); ++i) {
      if (!entries[i].repair) {
        return i;
      }
    }
    return entries.size();
  }

  // A row may hold row 2 when it is a full sentence that spells what was typed.
  //
  // Two guards.  `abbrev_reading` is refused because 简拼 is not a correction (see
  // IsAbbreviatedReading).  And the row must spell at least as many letters as the
  // user typed, minus the one dropped letter the repair budget allows: a row whose
  // reading is much shorter is a truncation (the lattice's `caoweizhongguan` for
  // `caoweizhongygyuan`) or a candidate that only covers a prefix of the input, and
  // both won the mean-per-character comparison against the real sentence and pushed
  // it off the menu.
  bool Row2Eligible(const an<Candidate>& candidate,
                    size_t chars,
                    size_t letters) const {
    if (chars < kMinRepairChars || letters == 0) {
      return false;
    }
    if (IsAbbreviatedReading(candidate)) {
      return false;
    }
    return letters + kRepairCoverSlack >= input_.size();
  }

  bool EligibleForRow2(const Entry& entry) const {
    return Row2Eligible(entry.candidate, entry.chars, entry.letters);
  }

  void ArrangeRows(std::vector<Entry>& entries) {
    if (entries.empty()) {
      return;
    }
    const size_t top1 = LiteralLeader(entries);

    size_t slot = entries.size();
    {
      size_t best = entries.size();
      for (size_t i = 0; i < entries.size(); ++i) {
        if (i == top1 || !entries[i].spans_input || !entries[i].has_lm ||
            !EligibleForRow2(entries[i])) {
          continue;
        }
        if (best == entries.size() || entries[i].lm > entries[best].lm) {
          best = i;
        }
      }
      if (best != entries.size()) {
        const bool same_row1 =
            top1 != entries.size() &&
            entries[best].candidate->text() == entries[top1].candidate->text();
        if (!same_row1) {
          slot = best;
        }
      }
    }

    std::vector<Entry> ordered;
    ordered.reserve(entries.size());
    if (probe_) {
      // Probe-only: the two rows the contract promises, with the score that won
      // the row-2 slot, so a lost row can be traced to selection or generation.
      LOG(INFO) << "CG_SLOT\t" << input_ << "\ttop1="
                << (top1 != entries.size() ? entries[top1].candidate->text() : "")
                << "\tslot="
                << (slot != entries.size() ? entries[slot].candidate->text() : "")
                << "\tslot_lm="
                << (slot != entries.size() ? entries[slot].lm : 0.0)
                << "\tslot_chars="
                << (slot != entries.size() ? entries[slot].chars : 0)
                << "\tslot_type="
                << (slot != entries.size() ? entries[slot].candidate->type() : "");
    }
    if (top1 != entries.size()) {
      ordered.push_back(std::move(entries[top1]));
    }
    if (slot != entries.size()) {
      ordered.push_back(std::move(entries[slot]));
    }
    for (size_t i = 0; i < entries.size(); ++i) {
      if (i == top1 || i == slot) {
        continue;
      }
      ordered.push_back(std::move(entries[i]));
    }
    entries = std::move(ordered);
  }

  // Probe-only. Dumps the buffered rows in upstream order together with the
  // classification this filter is about to use, so a row that ends up at index 0
  // can be traced to the channel and type that produced it.
  void DumpRows(const char* tag, const std::vector<Entry>& entries) {
    if (!probe_) {
      return;
    }
    for (size_t i = 0; i < entries.size(); ++i) {
      const Entry& entry = entries[i];
      LOG(INFO) << "CG_ROW\t" << input_ << "\t" << tag << "\t" << i << "\t"
                << entry.candidate->text() << "\ttype="
                << entry.candidate->type()
                << "\tleader=" << (entry.leader ? 1 : 0)
                << "\trepair=" << (entry.repair ? 1 : 0)
                << "\tspans=" << (entry.spans_input ? 1 : 0)
                << "\tlm=" << (entry.has_lm ? 1 : 0)
                << "\tchars=" << entry.chars
                << "\tlmv=" << entry.lm
                << "\tweight=" << entry.weight
                << "\ttype2=" << entry.candidate->type()
                << "\tstart=" << entry.candidate->start()
                << "\tend=" << entry.candidate->end();
    }
  }

  void PumpUpstream() {
    while (upstream_ && !upstream_->exhausted()) {
      an<Candidate> candidate = upstream_->Peek();
      upstream_->Next();
      if (!candidate) {
        continue;
      }
      queue_.push_back(std::move(candidate));
      set_exhausted(false);
      return;
    }
    set_exhausted(true);
  }

  an<Translation> upstream_;
  const std::string input_;
  const std::shared_ptr<const CharGrammarModel> model_;
  const bool probe_ = false;
  std::deque<an<Candidate>> queue_;
  bool initialized_ = false;
};

}  // namespace

LiyuCharGrammarFilter::LiyuCharGrammarFilter(const Ticket& ticket)
    : Filter(ticket), TagMatching(ticket) {
  if (engine_ && engine_->schema()) {
    if (Config* config = engine_->schema()->config()) {
      config->GetString("char_grammar/model", &model_id_);
    }
  }
}

std::shared_ptr<const CharGrammarModel> LiyuCharGrammarFilter::Model() {
  if (load_attempted_) {
    return model_;
  }
  load_attempted_ = true;
  auto* resolver = Service::instance().CreateResourceResolver(kCharGrammarType);
  if (!resolver) {
    load_error_ = "no resource resolver for char_grammar";
    LOG(WARNING) << "liyu_char_grammar: " << load_error_;
    return nullptr;
  }
  model_path_ = resolver->ResolvePath(model_id_).string();
  model_ = CharGrammarModel::Load(model_path_, &load_error_);
  if (!model_) {
    LOG(WARNING) << "liyu_char_grammar: cannot load '" << model_path_
                 << "': " << load_error_;
  } else {
    LOG(INFO) << "liyu_char_grammar: loaded " << model_path_ << " ("
              << model_->char_count() << " chars, " << model_->bigram_count()
              << " bigrams, " << model_->trigram_count() << " trigrams, "
              << model_->size_bytes() << " bytes)";
  }
  return model_;
}

an<Translation> LiyuCharGrammarFilter::Apply(an<Translation> translation,
                                             CandidateList* /*candidates*/) {
  if (!translation || translation->exhausted() || !engine_ ||
      !engine_->context()) {
    return translation;
  }
  Context* context = engine_->context();
  const std::string& input = context->input();
  // No length floor: the row-2 contract has to hold for `bihaoma` (7 keys) too,
  // and the row-1 rule no longer depends on the input being long enough to be a
  // sentence, so there is nothing left for a floor to protect.
  if (!context->get_option("char_grammar_rerank") ||
      context->get_option("ascii_mode") ||
      context->caret_pos() != input.size() ||
      input.empty() || !IsLowercasePinyinInput(input)) {
    return translation;
  }
  auto model = Model();
  if (!model) {
    return translation;
  }
  return New<CharGrammarTranslation>(std::move(translation), input,
                                     std::move(model),
                                     context->get_option(
                                         "strict_local_repair_probe"));
}

}  // namespace rime::liyu
