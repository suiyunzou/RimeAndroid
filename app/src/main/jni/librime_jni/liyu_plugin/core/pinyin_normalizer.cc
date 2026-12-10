// SPDX-License-Identifier: GPL-3.0-or-later
#include "core/pinyin_normalizer.h"

#include <algorithm>
#include <cstdio>

#include <rime/gear/translator_commons.h>

#include "core/pinyin_syllables.h"

namespace rime::liyu {

namespace {

constexpr std::string_view kLocalPrefix("\xe2\x81\xa3local:", 9);
constexpr size_t kMaxEditSource = 80;
constexpr size_t kMaxEditTarget = 160;

inline bool IsAsciiSpace(unsigned char c) {
  // Lua %s in C locale: space, \t, \n, \v, \f, \r.
  return c == ' ' || (c >= '\t' && c <= '\r');
}

// Decode a single UTF-8 sequence starting at data[0..len).
// Returns false on invalid UTF-8.
bool DecodeUtf8At(const unsigned char* data, size_t len, uint32_t* cp, size_t* byte_len) {
  if (len == 0) return false;
  unsigned char b0 = data[0];
  if (b0 < 0x80u) {
    *cp = b0;
    *byte_len = 1;
    return true;
  }
  if ((b0 & 0xE0u) == 0xC0u) {
    if (len < 2) return false;
    unsigned char b1 = data[1];
    if ((b1 & 0xC0u) != 0x80u) return false;
    uint32_t v = ((static_cast<uint32_t>(b0 & 0x1Fu) << 6) |
                  static_cast<uint32_t>(b1 & 0x3Fu));
    if (v < 0x80u) return false;
    *cp = v;
    *byte_len = 2;
    return true;
  }
  if ((b0 & 0xF0u) == 0xE0u) {
    if (len < 3) return false;
    unsigned char b1 = data[1];
    unsigned char b2 = data[2];
    if ((b1 & 0xC0u) != 0x80u || (b2 & 0xC0u) != 0x80u) return false;
    uint32_t v = ((static_cast<uint32_t>(b0 & 0x0Fu) << 12) |
                  (static_cast<uint32_t>(b1 & 0x3Fu) << 6) |
                  static_cast<uint32_t>(b2 & 0x3Fu));
    if (v < 0x800u || (v >= 0xD800u && v <= 0xDFFFu)) return false;
    *cp = v;
    *byte_len = 3;
    return true;
  }
  if ((b0 & 0xF8u) == 0xF0u) {
    if (len < 4) return false;
    unsigned char b1 = data[1];
    unsigned char b2 = data[2];
    unsigned char b3 = data[3];
    if ((b1 & 0xC0u) != 0x80u || (b2 & 0xC0u) != 0x80u || (b3 & 0xC0u) != 0x80u) {
      return false;
    }
    uint32_t v = ((static_cast<uint32_t>(b0 & 0x07u) << 18) |
                  (static_cast<uint32_t>(b1 & 0x3Fu) << 12) |
                  (static_cast<uint32_t>(b2 & 0x3Fu) << 6) |
                  static_cast<uint32_t>(b3 & 0x3Fu));
    if (v < 0x10000u || v > 0x10FFFFu) return false;
    *cp = v;
    *byte_len = 4;
    return true;
  }
  return false;
}

// Match the 2-byte / 3-byte precomposed tone vowels and nasal consonants in
// clean_correction_evidence.lua / clean_sentence_model.lua / clean_neighbor_correction.lua.
// Returns 0 if not a mapped precomposed tone sequence.
char MatchToneSequence(const unsigned char* data, size_t remaining, size_t* consumed) {
  if (remaining < 2) return 0;
  const unsigned char b0 = data[0];
  const unsigned char b1 = data[1];
  if (b0 == 0xC3u) {
    *consumed = 2;
    switch (b1) {
      case 0xA0u: case 0xA1u: return 'a';  // à á
      case 0xA8u: case 0xA9u: return 'e';  // è é
      case 0xACu: case 0xADu: return 'i';  // ì í
      case 0xB2u: case 0xB3u: return 'o';  // ò ó
      case 0xB9u: case 0xBAu: return 'u';  // ù ú
      case 0xBCu: return 'v';              // ü
      default: return 0;
    }
  }
  if (b0 == 0xC4u) {
    *consumed = 2;
    switch (b1) {
      case 0x81u: return 'a';  // ā
      case 0x93u: return 'e';  // ē
      case 0x9Bu: return 'e';  // ě
      case 0xABu: return 'i';  // ī
      default: return 0;
    }
  }
  if (b0 == 0xC5u) {
    *consumed = 2;
    switch (b1) {
      case 0x84u: case 0x88u: return 'n';  // ń ň
      case 0x8Du: return 'o';              // ō
      case 0xABu: return 'u';              // ū
      default: return 0;
    }
  }
  if (b0 == 0xC7u) {
    *consumed = 2;
    switch (b1) {
      case 0x8Eu: return 'a';  // ǎ
      case 0x90u: return 'i';  // ǐ
      case 0x92u: return 'o';  // ǒ
      case 0x94u: return 'u';  // ǔ
      case 0x96u: case 0x98u: case 0x9Au: case 0x9Cu: return 'v';  // ǖ ǘ ǚ ǜ
      case 0xB9u: return 'n';  // ǹ
      default: return 0;
    }
  }
  if (b0 == 0xE1u && remaining >= 3 && b1 == 0xB8u && data[2] == 0xBFu) {
    *consumed = 3;
    return 'm';  // ḿ
  }
  return 0;
}

inline bool IsCombiningToneMark(const unsigned char* data, size_t remaining) {
  if (remaining < 2 || data[0] != 0xCCu) return false;
  const unsigned char b1 = data[1];
  return b1 == 0x80u || b1 == 0x81u || b1 == 0x84u || b1 == 0x8Cu;
}

inline bool IsCurlyApostrophe(const unsigned char* data, size_t remaining) {
  return remaining >= 3 && data[0] == 0xE2u && data[1] == 0x80u &&
         (data[2] == 0x98u || data[2] == 0x99u);
}

inline bool IsRightSingleQuote(const unsigned char* data, size_t remaining) {
  return remaining >= 3 && data[0] == 0xE2u && data[1] == 0x80u && data[2] == 0x99u;
}

}  // namespace

size_t Utf8CharCount(std::string_view text) {
  // Matches Lua gmatch('[%z\1-\127\194-\244][\128-\191]*') and valid UTF-8 lead counting.
  size_t count = 0;
  size_t i = 0;
  const size_t n = text.size();
  while (i < n) {
    unsigned char b = static_cast<unsigned char>(text[i]);
    if (b < 0x80u || (b >= 0xC2u && b <= 0xF4u)) {
      ++count;
      ++i;
      while (i < n) {
        unsigned char c = static_cast<unsigned char>(text[i]);
        if (c >= 0x80u && c <= 0xBFu) {
          ++i;
        } else {
          break;
        }
      }
    } else {
      ++i;
    }
  }
  return count;
}

bool IsSingleUtf8Char(std::string_view text) {
  if (text.empty() || text.size() > 4) return false;
  unsigned char b0 = static_cast<unsigned char>(text[0]);
  if (b0 == 0x00u) return false;
  if (!(b0 < 0x80u || (b0 >= 0xC2u && b0 <= 0xF4u))) return false;
  for (size_t i = 1; i < text.size(); ++i) {
    unsigned char c = static_cast<unsigned char>(text[i]);
    if (c < 0x80u || c > 0xBFu) return false;
  }
  return true;
}

bool DecodeFirstUtf8(std::string_view text, uint32_t* cp, size_t* byte_len) {
  if (text.empty() || !cp || !byte_len) return false;
  return DecodeUtf8At(reinterpret_cast<const unsigned char*>(text.data()),
                      text.size(), cp, byte_len);
}

bool DecodeLastUtf8(std::string_view text, uint32_t* cp, size_t* byte_len) {
  if (text.empty() || !cp || !byte_len) return false;
  const auto* data = reinterpret_cast<const unsigned char*>(text.data());
  size_t i = text.size() - 1;
  // Walk back over at most 3 continuation bytes.
  size_t steps = 0;
  while (i > 0 && (data[i] & 0xC0u) == 0x80u && steps < 3) {
    --i;
    ++steps;
  }
  size_t decoded_len = 0;
  if (!DecodeUtf8At(data + i, text.size() - i, cp, &decoded_len)) {
    return false;
  }
  if (i + decoded_len != text.size()) {
    return false;
  }
  *byte_len = decoded_len;
  return true;
}

bool IsHanCodepoint(uint32_t cp) {
  return cp == 0x3007u || (cp >= 0x3400u && cp <= 0x9FFFu) ||
         (cp >= 0xF900u && cp <= 0xFAFFu) ||
         (cp >= 0x20000u && cp <= 0x3347Fu);
}

bool IsHanCodepointExtended(uint32_t cp) {
  return cp == 0x3007u || (cp >= 0x3400u && cp <= 0x4DBFu) ||
         (cp >= 0x4E00u && cp <= 0x9FFFu) || (cp >= 0xF900u && cp <= 0xFAFFu) ||
         (cp >= 0x20000u && cp <= 0x2EE5Fu) ||
         (cp >= 0x2F800u && cp <= 0x2FA1Fu) ||
         (cp >= 0x30000u && cp <= 0x3347Fu);
}

size_t CountHanCharacters(std::string_view text) {
  const auto* data = reinterpret_cast<const unsigned char*>(text.data());
  size_t count = 0;
  size_t i = 0;
  while (i < text.size()) {
    uint32_t cp = 0;
    size_t step = 0;
    if (!DecodeUtf8At(data + i, text.size() - i, &cp, &step)) {
      ++i;
      continue;
    }
    if (IsHanCodepointExtended(cp)) {
      ++count;
    }
    i += step;
  }
  return count;
}

std::string NormalizeSpelling(std::string_view value) {
  std::string out;
  out.reserve(value.size());
  const auto* data = reinterpret_cast<const unsigned char*>(value.data());
  const size_t n = value.size();
  size_t i = 0;
  while (i < n) {
    unsigned char b = data[i];
    if (b < 0x80u) {
      // Lua :lower() converts A-Z to a-z.
      if (b >= 'A' && b <= 'Z') {
        b = static_cast<unsigned char>(b - 'A' + 'a');
      }
      // Check 'u' + U+0308 (0xCC 0x88) -> 'v'.
      if (b == 'u' && i + 2 < n && data[i + 1] == 0xCCu && data[i + 2] == 0x88u) {
        out.push_back('v');
        i += 3;
        continue;
      }
      if (b >= 'a' && b <= 'z') {
        out.push_back(static_cast<char>(b));
        ++i;
        continue;
      }
      if ((b >= '1' && b <= '5') || b == '\'' || IsAsciiSpace(b)) {
        ++i;
        continue;
      }
      // Any other ASCII byte fails the final ^[a-z]*$ check.
      return {};
    }

    if (IsCurlyApostrophe(data + i, n - i)) {
      // Replaced with '\'' then stripped by [%s'].
      i += 3;
      continue;
    }
    size_t consumed = 0;
    char mapped = MatchToneSequence(data + i, n - i, &consumed);
    if (mapped != 0) {
      out.push_back(mapped);
      i += consumed;
      continue;
    }
    if (IsCombiningToneMark(data + i, n - i)) {
      i += 2;
      continue;
    }
    // Any remaining non-ASCII byte fails the final ^[a-z]*$ check.
    return {};
  }
  return out;
}

std::string FoldToneAndCompact(std::string_view value) {
  std::string out;
  out.reserve(value.size());
  const auto* data = reinterpret_cast<const unsigned char*>(value.data());
  const size_t n = value.size();
  size_t i = 0;
  while (i < n) {
    unsigned char b = data[i];
    if (b < 0x80u) {
      // Exact lowercase 'u' + U+0308 (Lua does not lowercase here).
      if (b == 'u' && i + 2 < n && data[i + 1] == 0xCCu && data[i + 2] == 0x88u) {
        out.push_back('v');
        i += 3;
        continue;
      }
      if (b == '\'' || IsAsciiSpace(b)) {
        ++i;
        continue;
      }
      out.push_back(static_cast<char>(b));
      ++i;
      continue;
    }
    size_t consumed = 0;
    char mapped = MatchToneSequence(data + i, n - i, &consumed);
    if (mapped != 0) {
      out.push_back(mapped);
      i += consumed;
      continue;
    }
    if (IsCombiningToneMark(data + i, n - i)) {
      i += 2;
      continue;
    }
    out.push_back(static_cast<char>(b));
    ++i;
  }
  return out;
}

std::string_view StripDiagnosticSuffix(std::string_view value) {
  size_t marker = value.find('\x1f');
  if (marker != std::string_view::npos) {
    return value.substr(0, marker);
  }
  return value;
}

std::string ExtractSpelling(std::string_view comment) {
  std::string_view value = StripDiagnosticSuffix(comment);
  if (value.size() >= kLocalPrefix.size() &&
      value.compare(0, kLocalPrefix.size(), kLocalPrefix) == 0) {
    std::string_view payload = value.substr(kLocalPrefix.size());
    size_t first = payload.find('|');
    if (first != std::string_view::npos) {
      size_t second = payload.find('|', first + 1);
      if (second != std::string_view::npos) {
        return NormalizeSpelling(payload.substr(second + 1));
      }
    }
  }
  return NormalizeSpelling(value);
}

void SplitAndNormalizeCommentTokens(std::string_view comment,
                                    std::vector<std::string>* out_tokens) {
  out_tokens->clear();
  const auto* data = reinterpret_cast<const unsigned char*>(comment.data());
  const size_t n = comment.size();
  size_t i = 0;
  while (i < n) {
    // Skip delimiters: ASCII whitespace, '\'', or U+2019 (E2 80 99).
    while (i < n) {
      if (data[i] == '\'' || IsAsciiSpace(data[i])) {
        ++i;
      } else if (IsRightSingleQuote(data + i, n - i)) {
        i += 3;
      } else {
        break;
      }
    }
    if (i >= n) break;
    size_t start = i;
    while (i < n) {
      if (data[i] == '\'' || IsAsciiSpace(data[i])) {
        break;
      }
      if (IsRightSingleQuote(data + i, n - i)) {
        break;
      }
      ++i;
    }
    out_tokens->push_back(NormalizeSpelling(comment.substr(start, i - start)));
  }
}

bool ExtractSyllableTokens(std::string_view comment,
                           std::vector<std::string>* out_tokens) {
  out_tokens->clear();
  const auto* data = reinterpret_cast<const unsigned char*>(comment.data());
  const size_t n = comment.size();
  size_t i = 0;
  while (i < n) {
    while (i < n) {
      if (data[i] == '\'' || IsAsciiSpace(data[i])) {
        ++i;
      } else if (IsRightSingleQuote(data + i, n - i)) {
        i += 3;
      } else {
        break;
      }
    }
    if (i >= n) break;
    size_t start = i;
    while (i < n) {
      if (data[i] == '\'' || IsAsciiSpace(data[i])) {
        break;
      }
      if (IsRightSingleQuote(data + i, n - i)) {
        break;
      }
      ++i;
    }
    std::string normalized = NormalizeSpelling(comment.substr(start, i - start));
    if (!PinyinSyllables::IsSyllable(normalized)) {
      out_tokens->clear();
      return false;
    }
    out_tokens->push_back(std::move(normalized));
  }
  return !out_tokens->empty();
}

bool HasCorrectionMarker(std::string_view comment) {
  return comment.size() >= kCorrectionMarkerPrefix.size() &&
         comment.compare(0, kCorrectionMarkerPrefix.size(),
                         kCorrectionMarkerPrefix) == 0;
}

namespace {

// Longest common subsequence of two short letter strings, two rolling rows.
// Bounded by the syllable tables' own input ceiling, so the rows live on the
// stack: this runs once per compatibility row and must not allocate.
size_t CommonLetterRun(std::string_view a, std::string_view b) {
  const size_t n = b.size();
  if (a.empty() || n == 0 || n > kMaxEditSource) {
    return 0;
  }
  size_t previous[kMaxEditSource + 1] = {};
  size_t current[kMaxEditSource + 1] = {};
  for (size_t i = 1; i <= a.size(); ++i) {
    for (size_t j = 1; j <= n; ++j) {
      current[j] = (a[i - 1] == b[j - 1])
                       ? previous[j - 1] + 1
                       : std::max(previous[j], current[j - 1]);
    }
    for (size_t j = 0; j <= n; ++j) {
      previous[j] = current[j];
      current[j] = 0;
    }
  }
  return previous[n];
}

}  // namespace

bool IsCorrectionReading(std::string_view typed, std::string_view reading) {
  if (typed.empty() || reading.empty()) {
    return false;
  }
  const std::string letters = FoldToneAndCompact(typed);
  const std::string compact = FoldToneAndCompact(reading);
  if (letters.empty() || compact.empty() || compact == letters) {
    return false;
  }
  if (letters.size() > kMaxEditSource) {
    return false;
  }
  // Completion: the reading only adds letters to the end of what was typed.
  if (compact.size() > letters.size() &&
      compact.compare(0, letters.size(), letters) == 0) {
    return false;
  }
  return 3 * CommonLetterRun(compact, letters) >= 2 * letters.size();
}

std::string MarkCorrectionComment(std::string_view input,
                                  std::string_view reading) {
  if (reading.empty() || HasCorrectionMarker(reading)) {
    return std::string(reading);
  }
  // The marker may never claim a correction that did not happen.  The repair
  // lattice can hand back the typed spelling itself (a fragment that already is
  // a legal syllable costs zero), and marking that row would turn an ordinary
  // reading into a correction in both the menu and the feedback store.
  if (FoldToneAndCompact(reading) == FoldToneAndCompact(input)) {
    return std::string(reading);
  }
  std::string out;
  out.reserve(kCorrectionMarkerPrefix.size() + input.size() + 1 +
              reading.size());
  out.append(kCorrectionMarkerPrefix);
  out.append(input);
  out.push_back('|');
  out.append(reading);
  return out;
}

EditResult ComputeEditOperations(std::string_view source, std::string_view target) {
  EditResult result;
  if (source.size() > kMaxEditSource || target.size() > kMaxEditTarget) {
    return result;
  }
  for (char c : source) {
    if (c < 'a' || c > 'z') return result;
  }
  for (char c : target) {
    if (c < 'a' || c > 'z') return result;
  }

  const size_t rows = source.size();
  const size_t cols = target.size();
  // Fixed stack DP table: 81 * 161 * 2 = 26,082 bytes.
  uint16_t costs[kMaxEditSource + 1][kMaxEditTarget + 1];
  for (size_t r = 0; r <= rows; ++r) {
    costs[r][0] = static_cast<uint16_t>(r);
  }
  for (size_t c = 0; c <= cols; ++c) {
    costs[0][c] = static_cast<uint16_t>(c);
  }
  for (size_t r = 1; r <= rows; ++r) {
    for (size_t c = 1; c <= cols; ++c) {
      const bool same = (source[r - 1] == target[c - 1]);
      uint16_t value = std::min<uint16_t>(
          static_cast<uint16_t>(costs[r - 1][c] + 1),
          std::min<uint16_t>(
              static_cast<uint16_t>(costs[r][c - 1] + 1),
              static_cast<uint16_t>(costs[r - 1][c - 1] + (same ? 0 : 1))));
      if (r > 1 && c > 1 && source[r - 1] == target[c - 2] &&
          source[r - 2] == target[c - 1]) {
        value = std::min<uint16_t>(value, static_cast<uint16_t>(costs[r - 2][c - 2] + 1));
      }
      costs[r][c] = value;
    }
  }

  std::vector<EditOperation> reversed;
  size_t r = rows;
  size_t c = cols;
  while (r > 0 || c > 0) {
    if (r > 1 && c > 1 && source[r - 1] == target[c - 2] &&
        source[r - 2] == target[c - 1] &&
        costs[r][c] == costs[r - 2][c - 2] + 1) {
      reversed.push_back(EditOperation{
          "transpose",
          static_cast<int>(r - 2),
          std::string(source.substr(r - 2, 2)),
          std::string(target.substr(c - 2, 2)),
      });
      r -= 2;
      c -= 2;
    } else if (r > 0 && c > 0 && source[r - 1] == target[c - 1] &&
               costs[r][c] == costs[r - 1][c - 1]) {
      --r;
      --c;
    } else if (r > 0 && c > 0 && costs[r][c] == costs[r - 1][c - 1] + 1) {
      reversed.push_back(EditOperation{
          "replace",
          static_cast<int>(r - 1),
          std::string(1, source[r - 1]),
          std::string(1, target[c - 1]),
      });
      --r;
      --c;
    } else if (r > 0 && costs[r][c] == costs[r - 1][c] + 1) {
      reversed.push_back(EditOperation{
          "delete",
          static_cast<int>(r - 1),
          std::string(1, source[r - 1]),
          "",
      });
      --r;
    } else if (c > 0) {
      reversed.push_back(EditOperation{
          "insert",
          static_cast<int>(r),
          "",
          std::string(1, target[c - 1]),
      });
      --c;
    } else {
      break;
    }
  }

  result.valid = true;
  result.distance = static_cast<int>(costs[rows][cols]);
  result.operations.assign(reversed.rbegin(), reversed.rend());
  return result;
}

std::vector<size_t> GetCandidateVertices(const an<Candidate>& cand) {
  if (!cand) return {};
  Spans spans;
  if (auto phrase = As<Phrase>(Candidate::GetGenuineCandidate(cand))) {
    spans = phrase->spans();
  } else {
    spans.AddSpan(cand->start(), cand->end());
  }
  std::vector<size_t> res;
  const size_t end = spans.end();
  for (size_t stop = spans.start();; stop = spans.NextStop(stop)) {
    if (spans.HasVertex(stop)) {
      res.push_back(stop);
    }
    if (stop == end) {
      break;
    }
    // Defensive guard if Spans is malformed (NextStop returns stop).
    const size_t next = spans.NextStop(stop);
    if (next == stop) {
      break;
    }
  }
  return res;
}

std::string EvidenceFingerprint(std::string_view value) {
  uint32_t hash = 5381u;
  for (char ch : value) {
    hash = static_cast<uint32_t>(hash * 33u + static_cast<unsigned char>(ch));
  }
  char buf[9];
  std::snprintf(buf, sizeof(buf), "%08x", hash);
  return std::string(buf, 8);
}

}  // namespace rime::liyu
