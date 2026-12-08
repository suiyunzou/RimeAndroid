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
