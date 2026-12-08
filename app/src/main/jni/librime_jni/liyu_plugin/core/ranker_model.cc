// SPDX-License-Identifier: GPL-3.0-or-later
#include "core/ranker_model.h"

#include <algorithm>

#include "core/pinyin_normalizer.h"
#include "core/ranker_model_data.h"

namespace rime::liyu {

namespace {

constexpr bool kHasUnigrams = kUnigramTableSize > 0;

const UnigramEntry* FindUnigram(uint32_t cp) {
  const UnigramEntry* begin = kUnigramTable;
  const UnigramEntry* end = begin + kUnigramTableSize;
  auto it = std::lower_bound(begin, end, cp,
                             [](const UnigramEntry& entry, uint32_t value) {
                               return entry.cp < value;
                             });
  if (it == end || it->cp != cp) {
    return nullptr;
  }
  return it;
}

const BigramEntry* FindBigram(uint64_t pair) {
  const BigramEntry* begin = kBigramTable;
  const BigramEntry* end = begin + kBigramTableSize;
  auto it = std::lower_bound(begin, end, pair,
                             [](const BigramEntry& entry, uint64_t value) {
                               return entry.pair < value;
                             });
  if (it == end || it->pair != pair) {
    return nullptr;
  }
  return it;
}

}  // namespace

double RankerModel::UnknownScore() {
  return kRankerUnknown;
}

bool RankerModel::HasUnigrams() {
  return kHasUnigrams;
}

bool RankerModel::LookupUnigram(uint32_t cp, double* out_score) {
  const UnigramEntry* entry = FindUnigram(cp);
  if (!entry) {
    return false;
  }
  if (out_score) {
    *out_score = entry->score;
  }
  return true;
}

bool RankerModel::LookupBigram(uint32_t cp1, uint32_t cp2, double* out_score) {
  const uint64_t pair = (static_cast<uint64_t>(cp1) << 32) | cp2;
  const BigramEntry* entry = FindBigram(pair);
  if (!entry) {
    return false;
  }
  if (out_score) {
    *out_score = entry->score;
  }
  return true;
}

bool RankerModel::PrefixWeight(std::string_view text, double* out_weight) {
  if (text.empty()) {
    return false;
  }
  // A single-character word is its own unigram score.  The Lua side builds the
  // single-character table once at load time for exactly this reason.
  if (IsSingleUtf8Char(text)) {
    uint32_t cp = 0;
    size_t byte_len = 0;
    if (DecodeFirstUtf8(text, &cp, &byte_len)) {
      double direct = 0.0;
      if (LookupUnigram(cp, &direct)) {
        if (out_weight) {
          *out_weight = direct;
        }
        return true;
      }
    }
  }

  const double unknown = UnknownScore();
  double total = 0.0;
  size_t count = 0;
  size_t offset = 0;
  while (offset < text.size()) {
    uint32_t cp = 0;
    size_t byte_len = 0;
    if (!DecodeFirstUtf8(text.substr(offset), &cp, &byte_len) || byte_len == 0) {
      break;
    }
    double score = 0.0;
    total += LookupUnigram(cp, &score) ? score : unknown;
    ++count;
    offset += byte_len;
  }
  if (count == 0) {
    return false;
  }
  if (out_weight) {
    *out_weight = total / static_cast<double>(count);
  }
  return true;
}

}  // namespace rime::liyu
