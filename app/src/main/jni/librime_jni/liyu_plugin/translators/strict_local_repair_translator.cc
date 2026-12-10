// SPDX-License-Identifier: GPL-3.0-or-later
#include "translators/strict_local_repair_translator.h"

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <string_view>
#include <unordered_set>
#include <utility>
#include <vector>

#include <rime/candidate.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/gear/translator_commons.h>
#include <rime/segmentation.h>
#include <rime/translation.h>

#include "core/compatibility_matcher.h"
#include "core/pinyin_normalizer.h"
#include "core/pinyin_syllables.h"

namespace rime::liyu {

namespace {

constexpr size_t kMinInput = 12;
constexpr size_t kMaxInput = 80;
constexpr int kMaxCandidates = 8;
// Type tag for the one row this translator promises the menu: the literal
// leader.  The correction channels are mounted as separate translators, and the
// engine interleaves their rows ahead of these, so the row that must stay first
// is identified by its type instead of by its position.  The type is never shown
// in the menu, and the text, comment and quality are inherited unchanged.
constexpr const char* kLiteralLeaderType = "liyu_literal_leader";

an<Candidate> MarkLiteralLeader(const an<Candidate>& candidate) {
  if (!candidate || candidate->type() == kLiteralLeaderType) {
    return candidate;
  }
  return New<ShadowCandidate>(candidate, kLiteralLeaderType);
}

// The comment a compatibility row ships.  `CompatibilityMatcher::Collect` matches
// a reading against the typed keys *by initials*, so the row it returns can be a
// different word than the one typed (`shurfa` -> `输入法`, reading `shū rù fǎ`):
// the engine asked for it, the menu shows it, and without the protocol header the
// app cannot tell it apart from a dictionary word - no `[纠错]` badge, no layer,
// no feedback pair.  `IsCorrectionReading` is what keeps the marker honest: a row
// whose reading merely continues the typed letters (`niha` -> `ni hao`) is the
// user still typing and stays unmarked.
std::string CompatComment(const an<Candidate>& candidate,
                          const std::string& input) {
  const std::string& comment = candidate->comment();
  if (!IsCorrectionReading(input, comment)) {
    return comment;
  }
  return MarkCorrectionComment(input, comment);
}

// One wrap, never two: `MarkCompatRow` keeps the row's own type and only replaces
// the comment, while `MarkCompatLeader` is the leader wrapper and has to carry the
// marked comment itself - nesting both would hide the `Phrase` underneath from
// `Candidate::GetGenuineCandidate`, which stops at the first shadow.
an<Candidate> WithComment(const an<Candidate>& candidate,
                          std::string comment,
                          const std::string& type) {
  if (comment == candidate->comment()) {
    return candidate;
  }
  return New<ShadowCandidate>(candidate, type, std::string(), std::move(comment),
                              false);
}

an<Candidate> MarkCompatRow(const an<Candidate>& candidate,
                            const std::string& input) {
  std::string comment = CompatComment(candidate, input);
  return WithComment(candidate, std::move(comment), candidate->type());
}

an<Candidate> MarkCompatLeader(const an<Candidate>& candidate,
                               const std::string& input) {
  if (!candidate || candidate->type() == kLiteralLeaderType) {
    return candidate;
  }
  std::string comment = CompatComment(candidate, input);
  return WithComment(candidate, std::move(comment), kLiteralLeaderType);
}

// Home-screen budget shared with the device contract: a fuzzy-only reading may not
// occupy any of the first kTopSlots slots, but it must not be pushed further down
// than the exact readings need.  See docs/specs/candidate-caret-touch.md (C7/C7a).
constexpr size_t kTopSlots = 3;
// Work budget for one keystroke's repairs. The control point is the number of
// re-queries: every candidate spelling costs one literal query, and each query
// runs the engine's own sentence search.
//
// The budget used to be `120 / keys` alone, which collapses to two queries on a
// 60-key input - exactly the strings a user makes several mistakes in. It is now a
// ladder with three rungs:
//
//   * a floor, so a long input still buys more than the single multi-repair
//     spelling;
//   * a smaller cap on very short inputs, whose menu is the literal and correction
//     channels' job (a two-letter string has no repair to judge);
//   * a small budget while the last syllable is still a prefix of a legal syllable
//     ("zho", "nihaoq"): mid-syllable the string cannot be judged a mistake yet, so
//     only the whole-string repair is bought. On the frozen corpus 2.3% of the
//     final inputs are in that state, i.e. this rung is spent on the keystrokes
//     that are still being typed.
//
// LIYU_REPAIR_QUERY_K pins both counts so a curve of "K re-queries vs recall"
// can be measured with one build per point; 0 is the shipped ladder.  Nothing else
// reads it.
#ifndef LIYU_REPAIR_QUERY_K
#define LIYU_REPAIR_QUERY_K 0
#endif
#if LIYU_REPAIR_QUERY_K > 0
constexpr size_t kRepairVariants = LIYU_REPAIR_QUERY_K;
constexpr size_t kRepairQueries = LIYU_REPAIR_QUERY_K;
#else
constexpr size_t kRepairVariants = 24;
constexpr size_t kRepairQueries = 24;
#endif
constexpr size_t kRepairWorkBudget = 120;
// Long inputs: a floor, so a 60-key string still buys more than the single
// multi-repair spelling.  Short inputs keep the whole ladder - `woani` needs the
// 22nd variant of its own spelling, which is exactly the kind of repair a short
// string is most likely to be asking for.
constexpr size_t kRepairMinQueries = 4;
// Mid-syllable: the whole-string repair only.
constexpr size_t kRepairMidSyllableQueries = 4;

void Trace(Context* ctx, const char* reason, int extra_queries) {
  if (ctx && ctx->get_option("strict_local_repair_probe")) {
    LOG(INFO) << "STRICT_LOCAL_REPAIR\t" << reason << "\t" << extra_queries;
  }
}

void Detail(Context* ctx, const std::string& message) {
  if (ctx && ctx->get_option("strict_local_repair_probe")) {
    LOG(INFO) << "STRICT_LOCAL_REPAIR\t" << message;
  }
}

std::string FormatFloat4(double value) {
  char buf[64];
  std::snprintf(buf, sizeof(buf), "%.4f", value);
  return std::string(buf);
}

bool IsLowerAscii(std::string_view s) {
  if (s.empty()) return false;
  for (char ch : s) {
    if (ch < 'a' || ch > 'z') return false;
  }
  return true;
}

bool IsAlphaThenAlphaOrApos(std::string_view s) {
  if (s.empty()) return false;
  if (s[0] < 'a' || s[0] > 'z') return false;
  for (size_t i = 1; i < s.size(); ++i) {
    char ch = s[i];
    if (!((ch >= 'a' && ch <= 'z') || ch == '\'')) return false;
  }
  return true;
}

bool MatchPortionAndToken(std::string_view portion, std::string_view token) {
  // portion must match "^[a-z]+'?$" and portion without "'" == token.
  if (portion.empty()) return false;
  size_t len = portion.size();
  if (portion.back() == '\'') {
    --len;
    if (len == 0) return false;
  }
  if (len != token.size()) return false;
  for (size_t i = 0; i < len; ++i) {
    char ch = portion[i];
    if (ch < 'a' || ch > 'z' || ch != token[i]) return false;
  }
  return true;
}

bool ValidUtf8Len(std::string_view text, size_t* out_len) {
  size_t count = 0;
  size_t i = 0;
  const size_t n = text.size();
  while (i < n) {
    const unsigned char c = static_cast<unsigned char>(text[i]);
    size_t step = 0;
    if (c <= 0x7F) {
      step = 1;
    } else if ((c & 0xE0) == 0xC0) {
      if (i + 1 >= n) return false;
      const unsigned char c1 = static_cast<unsigned char>(text[i + 1]);
      if ((c1 & 0xC0) != 0x80) return false;
      uint32_t cp = ((c & 0x1F) << 6) | (c1 & 0x3F);
      if (cp < 0x80) return false;
      step = 2;
    } else if ((c & 0xF0) == 0xE0) {
      if (i + 2 >= n) return false;
      const unsigned char c1 = static_cast<unsigned char>(text[i + 1]);
      const unsigned char c2 = static_cast<unsigned char>(text[i + 2]);
      if ((c1 & 0xC0) != 0x80 || (c2 & 0xC0) != 0x80) return false;
      uint32_t cp = ((c & 0x0F) << 12) | ((c1 & 0x3F) << 6) | (c2 & 0x3F);
      if (cp < 0x800 || (cp >= 0xD800 && cp <= 0xDFFF)) return false;
      step = 3;
    } else if ((c & 0xF8) == 0xF0) {
      if (i + 3 >= n) return false;
      const unsigned char c1 = static_cast<unsigned char>(text[i + 1]);
      const unsigned char c2 = static_cast<unsigned char>(text[i + 2]);
      const unsigned char c3 = static_cast<unsigned char>(text[i + 3]);
      if ((c1 & 0xC0) != 0x80 || (c2 & 0xC0) != 0x80 || (c3 & 0xC0) != 0x80) {
        return false;
      }
      uint32_t cp = ((c & 0x07) << 18) | ((c1 & 0x3F) << 12) |
                    ((c2 & 0x3F) << 6) | (c3 & 0x3F);
      if (cp < 0x10000 || cp > 0x10FFFF) return false;
      step = 4;
    } else {
      return false;
    }
    i += step;
    ++count;
  }
  *out_len = count;
  return true;
}

bool Eligible(const std::string& input, const Segment& segment, Context* ctx) {
  return input.size() >= kMinInput && input.size() <= kMaxInput &&
         ctx->input() == input && ctx->caret_pos() == input.size() &&
         segment.start == 0 && segment.end == input.size() &&
         segment.status != Segment::kSelected &&
         segment.status != Segment::kConfirmed &&
         ctx->get_option("smart_correction") &&
         !ctx->get_option("smart_sensitive_input") &&
         !ctx->get_option("ascii_mode") &&
         !ctx->get_option("strict_local_repair_disabled");
}

bool VerifiedReading(const an<Candidate>& candidate,
                     std::string_view spelling,
                     size_t start,
                     std::string* out_reading,
                     std::vector<size_t>* out_vertices) {
  if (!candidate) return false;
  if (candidate->start() != start ||
      candidate->end() != start + spelling.size()) {
    return false;
  }
  const std::string& kind = candidate->type();
  if (kind != "phrase" && kind != "user_phrase" && kind != "sentence") {
    return false;
  }

  // Nothing below needs a copy of the reading: the tokens are views into it.
  const std::string& comment = candidate->comment();
  std::vector<std::string> tokens;
  if (!ExtractSyllableTokens(comment, &tokens)) return false;

  std::vector<size_t> vertices = GetCandidateVertices(candidate);
  if (vertices.size() != tokens.size() + 1 ||
      vertices.front() != start ||
      vertices.back() != start + spelling.size()) {
    return false;
  }

  for (size_t i = 0; i < tokens.size(); ++i) {
    const size_t left = vertices[i];
    const size_t right = vertices[i + 1];
    if (left >= right) return false;
    std::string_view portion = spelling.substr(left - start, right - left);
    if (!MatchPortionAndToken(portion, tokens[i])) return false;
  }

  if (out_reading) *out_reading = comment;
  if (out_vertices) *out_vertices = std::move(vertices);
  return true;
}

void CollectFuzzy(const std::string& input,
                  const Segment& segment,
                  CompatibilityEnv* env,
                  Context* ctx,
                  const an<Candidate>& leader,
                  std::vector<an<Candidate>>* out) {
  if (ctx->get_option("smart_sensitive_input") ||
      ctx->get_option("ascii_mode") || ctx->input() != input ||
      ctx->caret_pos() != input.size() || segment.start != 0 ||
      segment.end != input.size() || !IsAlphaThenAlphaOrApos(input)) {
    return;
  }
  auto candidates = CompatibilityMatcher::Fuzzy(input, segment, env);
  for (auto& cand : candidates) {
    if (cand && cand->start() == segment.start &&
        cand->end() == segment.end && cand->text() != leader->text()) {
      out->push_back(std::move(cand));
    }
  }
}

bool AbbreviatedReading(const an<Candidate>& candidate,
                        std::string_view input) {
  // Counts the letters of the reading in place.  The tokenising version this
  // replaced built a vector of strings for every candidate of every queried
  // spelling, which is the hottest allocation in the pass and made a check that
  // only needs a length pay for a parse.
  //
  // One letter of slack: a repair that spells exactly one more letter than was
  // typed is a dropped letter at a syllable edge (`nihaom -> nihaoma`), which is
  // the typo this repair exists for.  A 简拼 reading leaves out whole syllables,
  // so it overshoots by many letters and is still refused - but it is now judged
  // on the reading the repair would actually install, not on the shape of the
  // leader, which is a guess the engine itself does not stand behind.
  //
  // Tone marks are precomposed in this tree (`cáo`), so a letter is either ASCII
  // or one of the Latin-1/Latin-Extended-A vowels; nothing else in the comment is
  // a spelling letter.
  const std::string& comment = candidate->comment();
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
    // U+00C0..U+01DC covers every precomposed pinyin vowel (ü at U+00FC, the
    // caron/macron set at U+01CD..U+01DC) and nothing the marker uses.
    if (codepoint >= 0x00C0 && codepoint <= 0x01DC) ++letters;
  }
  return letters > input.size() + 1;
}

bool ParseInt(std::string_view text, int* out) {
  if (text.empty() || text.size() > 6) return false;
  int value = 0;
  for (char ch : text) {
    if (ch < '0' || ch > '9') return false;
    value = value * 10 + (ch - '0');
  }
  *out = value;
  return true;
}

// Reads the touch layer's per-letter suspicion from `strict_repair_touch`
// ("pos:typed:alternate:cost(;...)").  Unlike the hint channel, a malformed entry
// is dropped and the pass continues with whatever evidence is left: touch
// evidence is an optional bonus, so failing the whole repair because of one bad
// entry would turn a hint into a regression.  Stale entries are dropped by the
// same rule (the letter at `pos` must still be `typed`), which is the second line
// of defence behind the processor's own bounds check.
bool ParseTouchEvidence(const std::string& input,
                        Context* ctx,
                        std::vector<TouchLetterCost>* out) {
  if (!ctx || !out) return false;
  const std::string raw = ctx->get_property("strict_repair_touch");
  if (raw.empty()) return false;
  size_t start = 0;
  while (start <= raw.size()) {
    size_t stop = raw.find(';', start);
    if (stop == std::string::npos) stop = raw.size();
    const std::string_view item(raw.data() + start, stop - start);
    start = stop + 1;
    if (item.empty()) continue;
    if (out->size() >= kTouchEvidenceMax) break;
    // pos:typed:alternate:cost
    size_t field = 0;
    std::string_view parts[4];
    size_t first = 0;
    bool complete = true;
    while (true) {
      const size_t bar = item.find(':', first);
      if (field >= 4) {
        complete = false;
        break;
      }
      parts[field++] = item.substr(first, bar == std::string_view::npos
                                              ? std::string_view::npos
                                              : bar - first);
      if (bar == std::string_view::npos) break;
      first = bar + 1;
    }
    if (!complete || field != 4) continue;
    int pos = 0;
    int cost = 0;
    if (!ParseInt(parts[0], &pos) || !ParseInt(parts[3], &cost)) continue;
    if (pos < 1 || static_cast<size_t>(pos) > input.size()) continue;
    if (cost < 1 || cost > kTouchCostCap) continue;
    if (parts[1].size() != 1 || parts[2].size() != 1) continue;
    const char typed = parts[1][0];
    const char alternate = parts[2][0];
    if (typed < 'a' || typed > 'z' || alternate < 'a' || alternate > 'z') {
      continue;
    }
    if (typed == alternate) continue;
    if (input[static_cast<size_t>(pos) - 1] != typed) continue;
    if (!PinyinSyllables::IsKeyboardNeighbor(typed, alternate)) continue;
    out->push_back(TouchLetterCost{static_cast<size_t>(pos) - 1, typed, alternate,
                                   cost});
  }
  return !out->empty();
}

bool KeyRepairReady(const std::string& input,
                    const Segment& segment,
                    Context* ctx,
                    const an<Candidate>& leader) {
  // The leader is only consulted for its length: a reading that covers less than
  // the whole segment is exactly the case this repair exists for, so requiring it
  // to span everything would refuse the input that needs help most.
  if (leader) {
    size_t length = 0;
    if (ValidUtf8Len(leader->text(), &length) && length < 2) return false;
  }
  // Deliberately no length floor here: `Eligible` carries kMinInput because the
  // whole-segment repairs it guards need a sentence to work on, while a slipped
  // key is most visible in a short string.  A short input therefore reaches this
  // repair from every branch, and only the options below decide.
  //
  // There used to be a `candidate_key_repair` switch on top of `smart_correction`.
  // It never had a second job: the two gates only ever turned the same pass off,
  // and the shipped app pushed both on, so the pair was one switch with two names.
  return input.size() >= 2 && input.size() <= kMaxInput &&
         IsLowerAscii(input) && ctx->input() == input &&
         ctx->caret_pos() == input.size() && segment.start == 0 &&
         segment.end == input.size() &&
         segment.status != Segment::kSelected &&
         segment.status != Segment::kConfirmed &&
         ctx->get_option("smart_correction") &&
         !ctx->get_option("smart_sensitive_input") &&
         !ctx->get_option("ascii_mode") &&
         !ctx->get_option("strict_local_repair_disabled");
}

std::vector<an<Candidate>> KeyRepairCandidates(const std::string& input,
                                               const Segment& segment,
                                               CompatibilityEnv* env,
                                               Context* ctx,
                                               const an<Candidate>& leader) {
  std::vector<an<Candidate>> repairs;
  if (!KeyRepairReady(input, segment, ctx, leader) || !env->pinyin_main) {
    return repairs;
  }
  // An abbreviated reading ("简拼") is not a typo. Its syllables were never typed
  // in full, so every repair would rewrite letters the user did not write, and
  // the abbreviations that used to sit at the top of the menu would be replaced
  // by full-pinyin guesses.  This used to refuse the whole pass whenever the
  // *leader's* reading looked abbreviated, which also refused every short input
  // the engine had already guessed a longer spelling for (`nihaomw` -> 你好美我).
  // The per-candidate check in the loop below is the same rule applied to the
  // reading that would actually be installed.

#if LIYU_REPAIR_QUERY_K > 0
  const size_t query_limit = kRepairQueries;
#else
  // The ladder described at kRepairQueries: the whole-string repair only while the
  // last syllable is still being typed, otherwise the length-scaled budget with a
  // floor so a long input is never left with a single spelling to try.
  const size_t keys = std::max<size_t>(input.size(), 1);
  const SyllableAnalysis shape = PinyinSyllables::Analyze(input);
  const bool mid_syllable =
      shape.valid && shape.incomplete_tail && !shape.complete;
  size_t query_limit;
  if (mid_syllable) {
    query_limit = kRepairMidSyllableQueries;
  } else {
    query_limit = std::min(
        kRepairQueries,
        std::max(kRepairMinQueries, kRepairWorkBudget / keys));
  }
  query_limit = std::min(query_limit, kRepairQueries);
#endif
  // Only the spellings this pass will actually ask for.  The enumeration prices
  // every single-syllable deviation of every (position, span); building and
  // sorting the ones the query budget never reaches was measured cost with no
  // effect on the menu.
  // Touch evidence only reorders variants inside one geometric cost band, so it
  // never adds a query and never enters the budget.  The switch is read here, not
  // in the producer, so the engine stays authoritative about whether a hint may
  // move the menu at all.
  std::vector<TouchLetterCost> evidence;
  if (ctx->get_option("strict_repair_touch")) {
    ParseTouchEvidence(input, ctx, &evidence);
  }
  std::vector<RepairVariant> variants = PinyinSyllables::RepairVariants(
      input, std::min(kRepairVariants, query_limit), evidence);
  // Locality gate, the same rule the corrector channel applies.  The lattice
  // prices a substitution between two unrelated keys at four and the budget is
  // five, so a far re-spelling is reachable - `bihaoma` -> `lihaoma` - and it
  // would reach the menu as a plain row the corrector's gate never sees.  A
  // substitution may only go to a key the same finger reaches; insertions,
  // deletions and transpositions keep their cost of two and are untouched, so a
  // variant that only leaves letters out still passes.
  variants.erase(std::remove_if(variants.begin(), variants.end(),
                                [&input](const RepairVariant& variant) {
                                  return !PinyinSyllables::IsLocalReading(
                                      input, variant.spelling);
                                }),
                 variants.end());
  // Probe-only: how much of the keystroke this pass spends inside the engine's
  // own translation lookups.  Every earlier round could only infer it from the
  // gap between the ON and OFF arms.  The clocks are only read when the probe is
  // on, so the shipped path pays nothing for them.
  const bool probe_on = ctx->get_option("strict_local_repair_probe");
  const auto pass_start = std::chrono::steady_clock::now();
  double query_ms = 0.0;
  std::unordered_set<std::string> offered;
  size_t queries = 0;
  for (const RepairVariant& variant : variants) {
    if (queries >= query_limit) break;
    ++queries;
    Segment probe(0, static_cast<int>(variant.spelling.size()));
    probe.tags.insert("abc");
    const auto query_start = std::chrono::steady_clock::now();
    an<Translation> translation =
        env->pinyin_main->Query(variant.spelling, probe);
    if (probe_on) {
      query_ms += std::chrono::duration<double, std::milli>(
                      std::chrono::steady_clock::now() - query_start)
                      .count();
    }
    if (!translation) continue;
    int checked = 0;
    while (!translation->exhausted() && checked < kMaxCandidates) {
      an<Candidate> cand = translation->Peek();
      translation->Next();
      ++checked;
      if (!VerifiedReading(cand, variant.spelling, 0, nullptr, nullptr)) {
        continue;
      }
      const std::string& text = cand->text();
      // The refusal is checked before the dedupe on purpose: two candidates can
      // share a text but not a reading, and the reading is what decides here.
      if (text.empty() || AbbreviatedReading(cand, input)) continue;
      if (!offered.insert(text).second) continue;
      // Same shape the dropped-letter slot used to ship: a SimpleCandidate of
      // type `missing_letter` carrying the genuine reading's comment and quality.
      // A candidate typed as a correction is recognised by
      // `correction_ranker_filter` but never reaches the menu through this
      // translator's segment, which is why the repair has to be offered as an
      // ordinary reading of the typed segment.
      //
      // The comment now carries the correction protocol (`local:correction|
      // <typed>|<reading>`) instead of the bare spelling.  The spelling itself is
      // the third field, so `ExtractSpelling`, the char-grammar filter's
      // `ReadingLetters` and the ranker keep reading exactly the letters they read
      // before, while the app can finally see that this row is a repair and not a
      // dictionary word.  `MarkCorrectionComment` refuses to mark a reading that
      // spells the typed keys, so this pass cannot invent a correction.
      const std::string comment = MarkCorrectionComment(input, cand->comment());
      auto suggestion = New<SimpleCandidate>("missing_letter", segment.start,
                                             segment.end, text, comment,
                                             "");
      suggestion->set_quality(cand->quality());
      if (ctx->get_option("strict_local_repair_probe")) {
        Detail(ctx, "key_repair " + input + "->" + variant.spelling + " " +
                        std::to_string(variant.cost) + " " + text);
      }
      repairs.push_back(std::move(suggestion));
      break;  // the best reading of this variant is enough
    }
  }
  if (probe_on) {
    const double total_ms = std::chrono::duration<double, std::milli>(
                                std::chrono::steady_clock::now() - pass_start)
                                .count();
    Detail(ctx, "kr_time " + input + " variants=" + std::to_string(variants.size()) +
                    " evidence=" + std::to_string(evidence.size()) +
                    " queries=" + std::to_string(queries) + " limit=" +
                    std::to_string(query_limit) + " query_ms=" +
                    FormatFloat4(query_ms) + " total_ms=" + FormatFloat4(total_ms) +
                    " repairs=" + std::to_string(repairs.size()));
  }
  return repairs;
}

// Lightweight wrapper around exact_main that only advances it on demand.
class ChainedFallbackTranslation : public Translation {
 public:
  ChainedFallbackTranslation(an<FifoTranslation> head,
                             an<Translation> exact_rest)
      : head_(std::move(head)),
        exact_rest_(std::move(exact_rest)) {
    AdvanceToReady();
  }

  bool Next() override {
    if (exhausted()) return false;
    switch (stage_) {
      case Stage::kHead:
        head_->Next();
        break;
      case Stage::kExact:
        exact_rest_->Next();
        break;
      case Stage::kDone:
        return false;
    }
    AdvanceToReady();
    return true;
  }

  an<Candidate> Peek() override {
    if (exhausted()) return nullptr;
    switch (stage_) {
      case Stage::kHead:
        return head_->Peek();
      case Stage::kExact:
        return exact_rest_->Peek();
      case Stage::kDone:
        return nullptr;
    }
    return nullptr;
  }

 private:
  enum class Stage { kHead, kExact, kDone };

  void AdvanceToReady() {
    while (true) {
      if (stage_ == Stage::kHead) {
        if (head_ && !head_->exhausted()) {
          set_exhausted(false);
          return;
        }
        stage_ = Stage::kExact;
      }
      if (stage_ == Stage::kExact) {
        if (exact_rest_ && !exact_rest_->exhausted()) {
          set_exhausted(false);
          return;
        }
        stage_ = Stage::kDone;
      }
      set_exhausted(true);
      return;
    }
  }

  Stage stage_ = Stage::kHead;
  an<FifoTranslation> head_;
  an<Translation> exact_rest_;
};

}  // namespace

LiyuStrictLocalRepairTranslator::LiyuStrictLocalRepairTranslator(
    const Ticket& ticket)
    : Translator(ticket) {
  compat_env_.engine = engine_;
}

LiyuStrictLocalRepairTranslator::~LiyuStrictLocalRepairTranslator() {
  compat_env_.pinyin_main.reset();
  compat_env_.completion_main.reset();
  compat_env_.compatibility_main.reset();
  exact_main_.reset();
}

an<Translation> LiyuStrictLocalRepairTranslator::Query(const string& input,
                                                       const Segment& segment) {
  if (!engine_ || !engine_->context()) return nullptr;
  if (!segment.HasTag("abc")) return nullptr;

  if (!compat_env_.pinyin_main) {
    compat_env_.pinyin_main = CompatibilityMatcher::CreateSubTranslator(
        engine_, "pinyin_main", "script_translator");
  }

  Context* ctx = engine_->context();

  // One key-repair pass per query. Every branch below offers the same list at the
  // same slot - right after the literal leader - and a pass already spends the
  // whole per-keystroke budget, so the first branch that wants it computes the
  // list and the rest reuse it. Without this, a short input that falls through
  // from branch 2 into branch 3 would pay for the pass twice.
  std::vector<an<Candidate>> repairs;
  bool repairs_done = false;
  const auto take_repairs = [&](const an<Candidate>& leader)
      -> const std::vector<an<Candidate>>& {
    if (!repairs_done) {
      repairs_done = true;
      repairs = KeyRepairCandidates(input, segment, &compat_env_, ctx, leader);
    }
    return repairs;
  };

  // Does the typed string already split into legal syllables?  Fuzzy spellings are
  // recall only: behind a complete reading they must not take a slot ahead of the
  // exact candidates (P1-B), but for a string that does not parse they are the only
  // way to reach the intended word, so they keep the slot right after the leader.
  const SyllableAnalysis input_analysis = PinyinSyllables::Analyze(input);
  const bool input_parses = input_analysis.valid && input_analysis.complete;
  Detail(ctx, "query input=" + input + " parses=" + (input_parses ? "1" : "0") +
                  " short=" + (input.size() < kMinInput ? "1" : "0"));

  // Branch 1: yield_full_pinyin
  if (compat_env_.pinyin_main) {
    if (input_parses) {
      an<Translation> translation =
          compat_env_.pinyin_main->Query(input, segment);
      if (translation) {
        an<Candidate> leader;
        int checked = 0;
        std::vector<an<Candidate>> items;
        // Collected next to the leader and appended after every candidate whose
        // comment spells the typed input, so a same-syllable exact reading is never
        // pushed down the menu by a fuzzy-only match.  `repair_slots` is how many of
        // the rows right after the leader are key repairs, so the fuzzy block can be
        // placed behind them instead of ahead of them.
        std::vector<an<Candidate>> fuzzy_items;
        size_t repair_slots = 0;
        while (!translation->exhausted()) {
          an<Candidate> cand = translation->Peek();
          translation->Next();
          ++checked;
          if (VerifiedReading(cand, input, segment.start, nullptr, nullptr)) {
            if (!leader) {
              leader = cand;
              if (Eligible(input, segment, ctx)) {
                Trace(ctx, "strict_full", 0);
              }
              items.push_back(MarkLiteralLeader(cand));
              CollectFuzzy(input, segment, &compat_env_, ctx, cand,
                           &fuzzy_items);
            } else {
              items.push_back(cand);
            }
          }
          if (checked == 32) break;
        }
        if (leader) {
          // yield_key_repair. The near-miss repair that does not depend on the
          // corrector channel: rewrite the pinyin at the syllable level and ask
          // the literal translator again, so the reading is scored by the
          // ordinary language model instead of carrying a flat correction prior
          // and fighting `max_corrections` and the poet beam for a slot. It runs
          // for a string that parses as well as for one that does not, because a
          // wrong key usually still parses.
          //
          // No `Eligible` here: that gate carries kMinInput and a whole-sentence
          // shape, which is what kept a short input (wo|a|ni read as wo|ai|ni)
          // from ever asking for a repair. `KeyRepairReady` owns the real
          // conditions, so a short input reaches the same slot.
          {
            const std::vector<an<Candidate>>& lattice = take_repairs(leader);
            size_t at = 1;
            for (const auto& candidate : lattice) {
              items.insert(items.begin() + static_cast<long>(at++), candidate);
            }
            repair_slots = lattice.size();
          }

          // P1-B: at most kTopSlots exact readings keep the home screen; the fuzzy
          // recall then takes the next slots and the remaining exact readings (and
          // the truncations) follow.  Reserving only min(exact, kTopSlots) slots is
          // what keeps a cross-syllable fuzzy reading reachable when the exact block
          // is long, while a fuzzy-only match still never occupies a home slot.
          //
          // The repair block is not an exact reading: it was inserted at slots
          // 1..repair_slots and it has to stay in front of the fuzzy recall, or the
          // product's "correct sentence is offered second" contract is decided by
          // how long the fuzzy block happens to be.  Charging the repairs to the
          // head is what gets the whole block inside the page the re-ranker and the
          // user actually see.
          const size_t head =
              std::min(items.size(), kTopSlots + repair_slots);
          std::vector<an<Candidate>> assembled;
          assembled.reserve(items.size() + fuzzy_items.size());
          for (size_t i = 0; i < head; ++i) {
            assembled.push_back(std::move(items[i]));
          }
          for (auto& cand : fuzzy_items) {
            assembled.push_back(std::move(cand));
          }
          for (size_t i = head; i < items.size(); ++i) {
            assembled.push_back(std::move(items[i]));
          }

          auto fifo = New<FifoTranslation>();
          for (auto& item : assembled) {
            fifo->Append(std::move(item));
          }
          return fifo;
        }
      }
    }
  }

  // Branch 2: short (< 12) compatibility / key_repair
  const bool is_short = input.size() < kMinInput;

  if (is_short && !ctx->get_option("smart_sensitive_input") &&
      !ctx->get_option("ascii_mode")) {
    auto compatible =
        CompatibilityMatcher::Collect(input, segment, &compat_env_);
    an<Candidate> leader =
        compatible.empty() ? nullptr : compatible.front();
    // Always offered; the abbreviation guard lives inside so a 简拼 input is left
    // exactly as it was, while a short input whose literal reading is partial
    // still gets a repaired reading.
    const std::vector<an<Candidate>>& repairs = take_repairs(leader);
    if (!compatible.empty()) {
      auto fifo = New<FifoTranslation>();
      // The literal leader keeps slot 0 (invariant I1) and the repairs take the
      // slot right after it, which is the contract branch 1 already honours. The
      // repairs used to be prepended here, where a short input that also had a
      // compatibility reading lost its first-slots contract, and - worse - the
      // whole list was dropped by the fall-through below when there was none.
      // The row that reaches the menu for a non-parsing short input is usually a
      // compatibility row, not a repaired one: `CompatibilityMatcher::Collect`
      // matches the reading by initials, so `shurfa` already comes back as
      // `输入法` (comment `shū rù fǎ`) and the repair lattice's copy of that text is
      // dropped by the engine's adjacent-duplicate pass in favour of this one.
      // That is why the leader and the rest of the block are wrapped here instead
      // of relying on the repair rows to carry the header.
      fifo->Append(MarkCompatLeader(compatible.front(), input));
      for (const auto& cand : repairs) fifo->Append(cand);
      for (size_t i = 1; i < compatible.size(); ++i) {
        fifo->Append(MarkCompatRow(compatible[i], input));
      }
      return fifo->exhausted() ? nullptr : fifo;
    }
    // No compatibility reading: fall through to branch 3 and let it place the
    // repairs after its own first candidate.
  }

  // Branch 3: fallback to exact_main
  if (!exact_main_) {
    exact_main_ = CompatibilityMatcher::CreateSubTranslator(
        engine_, "exact_main", "script_translator");
  }
  if (!exact_main_) return nullptr;

  an<Translation> exact_translation = exact_main_->Query(input, segment);
  auto head = New<FifoTranslation>();
  bool first = true;

  if (exact_translation && !exact_translation->exhausted()) {
    first = false;
    an<Candidate> first_cand = exact_translation->Peek();
    exact_translation->Next();

    if (first_cand) {
      if (first_cand->end() == segment.end) {
        if (Eligible(input, segment, ctx)) {
          Trace(ctx, "strict_full", 0);
        }
        head->Append(MarkLiteralLeader(first_cand));
        // A fuzzy reading that already covers the whole segment is not proof the
        // typed keys were right, and this path used to return before the repair
        // was ever asked for.
        for (const auto& candidate : take_repairs(first_cand)) {
          head->Append(candidate);
        }
        std::vector<an<Candidate>> fuzzy_items;
        CollectFuzzy(input, segment, &compat_env_, ctx, first_cand,
                     &fuzzy_items);
        if (input_parses) {
          // P1-B: at most kTopSlots exact readings keep the home screen (the leader
          // already took one slot); the fuzzy recall comes next, then the rest of
          // exact_main.
          size_t head_exact = 1;
          while (head_exact < kTopSlots && exact_translation &&
                 !exact_translation->exhausted()) {
            an<Candidate> next = exact_translation->Peek();
            exact_translation->Next();
            if (!next) continue;
            head->Append(std::move(next));
            ++head_exact;
          }
          if (!fuzzy_items.empty()) {
            auto fuzzy_fifo = New<FifoTranslation>();
            for (auto& cand : fuzzy_items) {
              fuzzy_fifo->Append(std::move(cand));
            }
            exact_translation = fuzzy_fifo + exact_translation;
          }
        } else {
          // The typed string does not parse, so exact_main has no reading of it and
          // the fuzzy spellings are the only recall.  They stay right behind the
          // leader, where they were before P1-B.
          for (auto& cand : fuzzy_items) {
            head->Append(std::move(cand));
          }
        }
      } else {
        // The first reading does not cover the whole segment, so there is no
        // literal leader to protect: the compatibility readings lead the menu and
        // the repairs follow them.
        std::string compat_head;
        bool head_marked = false;
        if (!is_short && !ctx->get_option("smart_sensitive_input") &&
            !ctx->get_option("ascii_mode")) {
          auto compat =
              CompatibilityMatcher::Collect(input, segment, &compat_env_);
          for (auto& cand : compat) {
            if (compat_head.empty()) compat_head = cand->text();
            if (!head_marked) {
              head->Append(MarkCompatLeader(cand, input));
              head_marked = true;
            } else {
              head->Append(MarkCompatRow(cand, input));
            }
          }
        }
        head->Append(head_marked ? first_cand : MarkLiteralLeader(first_cand));
        // The repair slot, same contract as branch 1: right after the literal
        // leader.
        std::string repair_texts;
        for (const auto& candidate : take_repairs(first_cand)) {
          if (!repair_texts.empty()) repair_texts += ",";
          repair_texts += candidate->text();
          head->Append(candidate);
        }
        Detail(ctx, "branch3b first=" + first_cand->text() +
                        " first_end=" + std::to_string(first_cand->end()) +
                        " segment_end=" + std::to_string(segment.end) +
                        " compat0=" +
                        (compat_head.empty() ? std::string("-") : compat_head) +
                        " repairs=[" + repair_texts + "]");
      }
    }
  }

  // Nothing at all read the typed string: exact_main produced no candidate, so
  // there is no literal leader to protect and the repairs are the whole menu.
  // This path used to return an empty translation and drop the repairs with it.
  if (first) {
    for (const auto& candidate : take_repairs(nullptr)) {
      head->Append(candidate);
    }
  }

  if (first && !is_short && !ctx->get_option("smart_sensitive_input") &&
      !ctx->get_option("ascii_mode")) {
    auto compat = CompatibilityMatcher::Collect(input, segment, &compat_env_);
    for (auto& cand : compat) head->Append(MarkCompatRow(cand, input));
  }

  auto result = New<ChainedFallbackTranslation>(
      std::move(head), std::move(exact_translation));
  return result->exhausted() ? nullptr : result;
}

}  // namespace rime::liyu
