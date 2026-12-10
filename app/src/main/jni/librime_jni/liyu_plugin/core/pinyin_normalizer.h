// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

#include <rime/candidate.h>
#include <rime/common.h>

namespace rime::liyu {

struct EditOperation {
  std::string kind;  // "transpose", "replace", "delete", "insert"
  int position = 0;
  std::string from;
  std::string to;
};

struct EditResult {
  bool valid = false;
  std::vector<EditOperation> operations;
  int distance = 0;
};

// UTF-8 utilities
size_t Utf8CharCount(std::string_view text);
bool IsSingleUtf8Char(std::string_view text);
bool DecodeFirstUtf8(std::string_view text, uint32_t* cp, size_t* byte_len);
bool DecodeLastUtf8(std::string_view text, uint32_t* cp, size_t* byte_len);
bool IsHanCodepoint(uint32_t cp);          // clean_correction_ranker.lua is_han
bool IsHanCodepointExtended(uint32_t cp);  // clean_sentence_model.lua count_han_characters
size_t CountHanCharacters(std::string_view text);  // uses extended range

// Tone & spelling normalization
// Exact alignment with clean_correction_evidence.lua normalize_spelling.
std::string NormalizeSpelling(std::string_view value);
// Exact alignment with clean_sentence_model.lua / clean_neighbor_correction.lua normalize.
std::string FoldToneAndCompact(std::string_view value);
// Strip '\x1f' and trailing diagnostic suffix.
std::string_view StripDiagnosticSuffix(std::string_view value);
// Exact alignment with clean_correction_evidence.lua extract_spelling.
std::string ExtractSpelling(std::string_view comment);
// Replace U+2019 with '\'' then split on whitespace/'\'', NormalizeSpelling each token,
// and verify PinyinSyllables::IsSyllable. Returns false if empty or any token is invalid.
bool ExtractSyllableTokens(std::string_view comment, std::vector<std::string>* out_tokens);
// Replace U+2019 with '\'' then split on whitespace/'\'', NormalizeSpelling each token
// without checking IsSyllable.
void SplitAndNormalizeCommentTokens(std::string_view comment, std::vector<std::string>* out_tokens);

// Correction protocol marker: U+2063 INVISIBLE SEPARATOR followed by
// `local:correction|`.  The app is the authority on the grammar
// (`CorrectionPresentation.parse`): the marker must be the very first bytes of
// `Candidate::comment()`, and exactly three `|`-separated fields follow
// (`correction`, the typed reading, the candidate reading).  Anything appended
// after a fourth `|` makes the app reject the whole comment, so the candidate's
// own spelling goes into the third field rather than after it - which is also
// why `ExtractSpelling` reads the payload after the second `|`.
inline constexpr std::string_view kCorrectionMarkerPrefix(
    "\xe2\x81\xa3local:correction|", 20);

// True when `comment` already carries the correction marker.  A channel that
// receives an already-marked row must not stack a second prefix on it.
bool HasCorrectionMarker(std::string_view comment);

// The comment a correction row ships: `kCorrectionMarkerPrefix + typed + "|" +
// reading` when the candidate reading differs from what was typed, otherwise
// `reading` byte for byte.
//
// "Differs" is decided on the tone/space-free form (`FoldToneAndCompact`), i.e.
// on the letters alone: a row whose spelling is exactly the typed keys is an
// ordinary reading and stays unmarked, which keeps every existing parser
// (`ExtractSpelling`, `char_grammar_filter`'s ReadingLetters, the app's layering)
// on the same bytes it saw before the marker existed.  An empty reading cannot be
// compared and is never marked.
std::string MarkCorrectionComment(std::string_view input, std::string_view reading);

// True when `reading` rewrites the typed letters instead of continuing them, i.e.
// when the row is a repair rather than the user still typing.
//
// Three tests, all on the letters (`FoldToneAndCompact`), in this order:
//
//  1. the reading must differ from what was typed - the same reading is the same
//     word, whatever the characters are;
//  2. a reading that only *appends* to the typed letters is completion
//     (`niha` -> `ni hao`), not a correction, so it is refused;
//  3. the typed letters must survive *in order* (LCS >= 2/3 of the typed length).
//     This is the same rule `neighbor_correction_translator.cc` uses to separate a
//     typo from a 简拼 reading the fuzzy channel merely matched by initials:
//     `bihaoma` -> `bú shì nà` folds to `bushina`, keeps 3 of 7 typed letters, and
//     is not a correction of what was typed.
bool IsCorrectionReading(std::string_view typed, std::string_view reading);

// Exact alignment with clean_correction_evidence.lua edit_operations
// (Damerau-Levenshtein with identical tie-breaking backtrace order).
EditResult ComputeEditOperations(std::string_view source, std::string_view target);

// Extract Candidate Spans vertices directly from librime Phrase/Spans
// (matching librime-lua CandidateReg::spans + SpansReg::get_vertices).
std::vector<size_t> GetCandidateVertices(const an<Candidate>& cand);

// DJB2 fingerprint matching clean_correction_evidence.lua fingerprint:
// hash = 5381; hash = (hash * 33 + byte) % 2^32; formatted as %08x.
std::string EvidenceFingerprint(std::string_view value);

}  // namespace rime::liyu
