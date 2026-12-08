// SPDX-License-Identifier: GPL-3.0-or-later
#include "core/char_grammar_model.h"

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <map>
#include <mutex>

namespace rime::liyu {

namespace {

constexpr char kMagic[8] = {'R', 'R', 'C', 'M', '0', '1', '\0', '\0'};
constexpr size_t kHeaderBytes = 24;    // magic(8) + n_chars + n_bigram + n_trigram + reserved
constexpr size_t kCodepointBytes = 4;  // all codepoints, then all unigram totals
constexpr size_t kBigramRecord = 12;   // u32 c1, u32 c2, u32 count
constexpr size_t kTrigramRecord = 16;  // u32 c1, u32 c2, u32 c3, u32 count

inline uint32_t ReadU32(const uint8_t* p) {
  return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
         (static_cast<uint32_t>(p[2]) << 16) |
         (static_cast<uint32_t>(p[3]) << 24);
}

// Same ranges the trainer counts; every codepoint inside has category Lo, so
// the C++ and Python sides agree on what a "Han character" is.
inline bool IsHan(uint32_t cp) {
  return (cp >= 0x3400 && cp <= 0x4DBF) || (cp >= 0x4E00 && cp <= 0x9FFF) ||
         (cp >= 0xF900 && cp <= 0xFAFF) || (cp >= 0x20000 && cp <= 0x323AF);
}

bool NextCodepoint(std::string_view text, size_t* offset, uint32_t* cp) {
  const size_t i = *offset;
  if (i >= text.size()) {
    return false;
  }
  const auto byte = [&](size_t n) { return static_cast<uint8_t>(text[i + n]); };
  const uint8_t first = byte(0);
  if (first < 0x80) {
    *cp = first;
    *offset = i + 1;
    return true;
  }
  size_t extra = 0;
  uint32_t value = 0;
  uint32_t minimum = 0;
  if ((first & 0xE0) == 0xC0) {
    extra = 1;
    value = first & 0x1F;
    minimum = 0x80;
  } else if ((first & 0xF0) == 0xE0) {
    extra = 2;
    value = first & 0x0F;
    minimum = 0x800;
  } else if ((first & 0xF8) == 0xF0) {
    extra = 3;
    value = first & 0x07;
    minimum = 0x10000;
  } else {
    return false;
  }
  if (i + extra >= text.size()) {
    return false;
  }
  for (size_t n = 1; n <= extra; ++n) {
    const uint8_t next = byte(n);
    if ((next & 0xC0) != 0x80) {
      return false;
    }
    value = (value << 6) | (next & 0x3F);
  }
  if (value < minimum || value > 0x10FFFF ||
      (value >= 0xD800 && value <= 0xDFFF)) {
    return false;
  }
  *cp = value;
  *offset = i + extra + 1;
  return true;
}

}  // namespace

CharGrammarModel::~CharGrammarModel() {
  if (map_ && map_size_) {
    munmap(map_, map_size_);
  }
  if (fd_ >= 0) {
    close(fd_);
  }
}

std::shared_ptr<const CharGrammarModel> CharGrammarModel::Load(
    const std::string& path,
    std::string* error) {
  const auto fail = [error](const std::string& message) {
    if (error) {
      *error = message;
    }
    return std::shared_ptr<const CharGrammarModel>();
  };

  const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
  if (fd < 0) {
    return fail("open failed: " + path);
  }
  struct stat info {};
  if (fstat(fd, &info) != 0 ||
      info.st_size < static_cast<off_t>(kHeaderBytes)) {
    close(fd);
    return fail("stat failed or file shorter than the header");
  }
  const size_t size = static_cast<size_t>(info.st_size);
  void* map = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
  if (map == MAP_FAILED) {
    close(fd);
    return fail("mmap failed");
  }

  // The destructor must own fd/mapping from here on, so build through an
  // already-constructed instance.
  auto model = std::shared_ptr<CharGrammarModel>(new CharGrammarModel());
  model->fd_ = fd;
  model->map_ = static_cast<uint8_t*>(map);
  model->map_size_ = size;
  model->size_bytes_ = size;

  const uint8_t* base = model->map_;
  if (std::memcmp(base, kMagic, sizeof(kMagic)) != 0) {
    return fail("bad RRCM01 magic");
  }
  const uint32_t n_chars = ReadU32(base + 8);
  const uint32_t n_bigram = ReadU32(base + 12);
  const uint32_t n_trigram = ReadU32(base + 16);
  const uint32_t reserved = ReadU32(base + 20);
  const uint64_t expected =
      static_cast<uint64_t>(kHeaderBytes) +
      static_cast<uint64_t>(kCodepointBytes) * 2 * n_chars +
      static_cast<uint64_t>(kBigramRecord) * n_bigram +
      static_cast<uint64_t>(kTrigramRecord) * n_trigram;
  if (reserved != 0 || n_chars == 0 || expected != size) {
    return fail("invalid RRCM01 header or length");
  }

  const uint8_t* codepoints = base + kHeaderBytes;
  const uint8_t* totals = codepoints + static_cast<size_t>(kCodepointBytes) * n_chars;
  model->codepoints_.resize(n_chars);
  model->uni_.resize(n_chars);
  model->id_by_codepoint_.reserve(static_cast<size_t>(n_chars) * 2);
  for (uint32_t i = 0; i < n_chars; ++i) {
    const uint32_t cp = ReadU32(codepoints + static_cast<size_t>(i) * 4);
    const uint32_t total = ReadU32(totals + static_cast<size_t>(i) * 4);
    if (cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF) || total == 0) {
      return fail("invalid codepoint table entry");
    }
    // Ids are assigned by frequency, not by codepoint, so the table is not
    // sorted; uniqueness is the invariant the id map depends on.
    if (!model->id_by_codepoint_.emplace(cp, i).second) {
      return fail("duplicate codepoint in the char table");
    }
    model->codepoints_[i] = cp;
    model->uni_[i] = total;
    model->total_unigrams_ += total;
  }

  model->bigrams_ = base + kHeaderBytes + static_cast<size_t>(kCodepointBytes) * 2 * n_chars;
  model->trigrams_ = model->bigrams_ + static_cast<size_t>(kBigramRecord) * n_bigram;
  model->n_bigram_ = n_bigram;
  model->n_trigram_ = n_trigram;

  model->bi_totals_.assign(n_chars, 0);
  uint32_t previous_c1 = 0;
  uint32_t previous_c2 = 0;
  for (uint32_t i = 0; i < n_bigram; ++i) {
    const uint8_t* row = model->bigrams_ + static_cast<size_t>(i) * kBigramRecord;
    const uint32_t c1 = ReadU32(row);
    const uint32_t c2 = ReadU32(row + 4);
    const uint32_t count = ReadU32(row + 8);
    if (c1 >= n_chars || c2 >= n_chars || count == 0) {
      return fail("invalid bigram record");
    }
    if (i > 0 &&
        !(c1 > previous_c1 || (c1 == previous_c1 && c2 > previous_c2))) {
      return fail("bigram table not strictly increasing");
    }
    previous_c1 = c1;
    previous_c2 = c2;
    const uint64_t sum = static_cast<uint64_t>(model->bi_totals_[c1]) + count;
    if (sum > 0xFFFFFFFFull) {
      return fail("bigram total overflow");
    }
    model->bi_totals_[c1] = static_cast<uint32_t>(sum);
  }

  uint32_t last1 = 0;
  uint32_t last2 = 0;
  uint32_t last3 = 0;
  for (uint32_t i = 0; i < n_trigram; ++i) {
    const uint8_t* row = model->trigrams_ + static_cast<size_t>(i) * kTrigramRecord;
    const uint32_t c1 = ReadU32(row);
    const uint32_t c2 = ReadU32(row + 4);
    const uint32_t c3 = ReadU32(row + 8);
    const uint32_t count = ReadU32(row + 12);
    if (c1 >= n_chars || c2 >= n_chars || c3 >= n_chars || count == 0) {
      return fail("invalid trigram record");
    }
    if (i > 0 &&
        !(c1 > last1 ||
          (c1 == last1 &&
           (c2 > last2 || (c2 == last2 && c3 > last3))))) {
      return fail("trigram table not strictly increasing");
    }
    last1 = c1;
    last2 = c2;
    last3 = c3;
  }

  if (error) {
    error->clear();
  }
  return model;
}

std::shared_ptr<const CharGrammarModel> CharGrammarModel::LoadShared(
    const std::string& path,
    std::string* error) {
  static std::mutex mutex;
  static std::map<std::string, std::weak_ptr<const CharGrammarModel>> cache;
  std::lock_guard<std::mutex> lock(mutex);
  const auto found = cache.find(path);
  if (found != cache.end()) {
    if (auto existing = found->second.lock()) {
      if (error) {
        error->clear();
      }
      return existing;
    }
  }
  auto model = Load(path, error);
  if (model) {
    cache[path] = model;
  } else {
    // A failed load is not cached: deploying the model later must work without
    // restarting the engine.
    cache.erase(path);
  }
  return model;
}

bool CharGrammarModel::IdOf(uint32_t codepoint, uint32_t* id) const {
  const auto found = id_by_codepoint_.find(codepoint);
  if (found == id_by_codepoint_.end()) {
    return false;
  }
  *id = found->second;
  return true;
}

uint32_t CharGrammarModel::Count(uint32_t c1, uint32_t c2) const {
  size_t lo = 0;
  size_t hi = n_bigram_;
  while (lo < hi) {
    const size_t mid = (lo + hi) / 2;
    const uint8_t* row = bigrams_ + mid * kBigramRecord;
    const uint32_t a = ReadU32(row);
    const uint32_t b = ReadU32(row + 4);
    if (a < c1 || (a == c1 && b < c2)) {
      lo = mid + 1;
    } else {
      hi = mid;
    }
  }
  if (lo >= n_bigram_) {
    return 0;
  }
  const uint8_t* row = bigrams_ + lo * kBigramRecord;
  return (ReadU32(row) == c1 && ReadU32(row + 4) == c2) ? ReadU32(row + 8) : 0;
}

uint32_t CharGrammarModel::Count(uint32_t c1, uint32_t c2, uint32_t c3) const {
  size_t lo = 0;
  size_t hi = n_trigram_;
  while (lo < hi) {
    const size_t mid = (lo + hi) / 2;
    const uint8_t* row = trigrams_ + mid * kTrigramRecord;
    const uint32_t a = ReadU32(row);
    const uint32_t b = ReadU32(row + 4);
    const uint32_t c = ReadU32(row + 8);
    if (a < c1 || (a == c1 && (b < c2 || (b == c2 && c < c3)))) {
      lo = mid + 1;
    } else {
      hi = mid;
    }
  }
  if (lo >= n_trigram_) {
    return 0;
  }
  const uint8_t* row = trigrams_ + lo * kTrigramRecord;
  return (ReadU32(row) == c1 && ReadU32(row + 4) == c2 &&
          ReadU32(row + 8) == c3)
             ? ReadU32(row + 12)
             : 0;
}

uint64_t CharGrammarModel::BigramTotal(uint32_t c1) const {
  return c1 < bi_totals_.size() ? bi_totals_[c1] : 0;
}

// Sum of retained trigram counts for the (c1, c2) context; the records are
// sorted, so the context occupies one contiguous range.
//
// The sum walks every retained trigram of the context - for a common character
// pair that is thousands of records - and the re-rank filter asks for the same
// contexts on every keystroke, so the answer is memoised per thread.  Without it,
// scoring the buffer's sentences cost more than the engine's own search.
uint64_t CharGrammarModel::ContextTotal(uint32_t c1, uint32_t c2) const {
  struct Cache {
    const void* model = nullptr;
    std::unordered_map<uint64_t, uint64_t> values;
  };
  static thread_local Cache cache;
  if (cache.model != this) {
    cache.values.clear();
    cache.model = this;
  }
  if (cache.values.size() > 8192) {
    cache.values.clear();
  }
  const uint64_t key = (static_cast<uint64_t>(c1) << 32) | c2;
  auto cached = cache.values.find(key);
  if (cached != cache.values.end()) {
    return cached->second;
  }
  const auto lower_bound_of = [&](uint32_t a, uint32_t b) {
    size_t lo = 0;
    size_t hi = n_trigram_;
    while (lo < hi) {
      const size_t mid = (lo + hi) / 2;
      const uint8_t* row = trigrams_ + mid * kTrigramRecord;
      const uint32_t r1 = ReadU32(row);
      const uint32_t r2 = ReadU32(row + 4);
      if (r1 < a || (r1 == a && r2 < b)) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    return lo;
  };
  const size_t begin = lower_bound_of(c1, c2);
  const size_t end = (c2 == 0xFFFFFFFFu) ? n_trigram_ : lower_bound_of(c1, c2 + 1);
  uint64_t total = 0;
  for (size_t i = begin; i < end; ++i) {
    total += ReadU32(trigrams_ + i * kTrigramRecord + 12);
  }
  cache.values.emplace(key, total);
  return total;
}

double CharGrammarModel::UnigramProbability(uint32_t codepoint) const {
  uint32_t id = 0;
  const uint64_t count = IdOf(codepoint, &id) ? uni_[id] : 0;
  const double denominator =
      static_cast<double>(total_unigrams_) +
      kUnigramAlpha * static_cast<double>(codepoints_.size() + 1);
  return (static_cast<double>(count) + kUnigramAlpha) / denominator;
}

// Interpolated probability from raw codepoints; `history` holds the previous
// one or two codepoints (0, 1 or 2 entries).
double CharGrammarModel::ProbabilityForIds(const uint32_t* history,
                                           size_t history_size,
                                           uint32_t target) const {
  const double p1 = UnigramProbability(target);
  if (history_size == 0) {
    return p1;
  }
  uint32_t b = 0;
  if (!IdOf(history[history_size - 1], &b)) {
    return p1;
  }
  uint32_t target_id = 0;
  // An unseen target still gets the interpolated mass: the trainer treats a
  // missing id as a zero count, so the backoff term is all that remains.
  const bool known_target = IdOf(target, &target_id);
  const double total2 = static_cast<double>(BigramTotal(b));
  const double p2 =
      ((known_target ? static_cast<double>(Count(b, target_id)) : 0.0) +
       kAlpha2 * p1) /
      (total2 + kAlpha2);
  if (history_size < 2 || !known_target) {
    return p2;
  }
  uint32_t a = 0;
  if (!IdOf(history[0], &a)) {
    return p2;
  }
  const double total3 = static_cast<double>(ContextTotal(a, b));
  const double p3 =
      (static_cast<double>(Count(a, b, target_id)) + kAlpha3 * p2) /
      (total3 + kAlpha3);
  return p3;
}

CharGrammarModel::Score CharGrammarModel::ScoreText(std::string_view text) const {
  Score score;
  uint32_t history[2] = {0, 0};
  size_t history_size = 0;
  size_t offset = 0;
  while (offset < text.size()) {
    uint32_t cp = 0;
    if (!NextCodepoint(text, &offset, &cp)) {
      break;
    }
    if (!IsHan(cp)) {
      history_size = 0;  // punctuation and latin text end the character run
      continue;
    }
    score.log_prob += std::log(ProbabilityForIds(history, history_size, cp));
    ++score.count;
    if (history_size == 0) {
      history[0] = cp;
      history_size = 1;
    } else if (history_size == 1) {
      history[1] = cp;
      history_size = 2;
    } else {
      history[0] = history[1];
      history[1] = cp;
    }
  }
  return score;
}

double CharGrammarModel::Probability(std::string_view history,
                                     std::string_view ch) const {
  uint32_t buffer[2] = {0, 0};
  size_t size = 0;
  size_t offset = 0;
  while (offset < history.size() && size < 2) {
    uint32_t cp = 0;
    if (!NextCodepoint(history, &offset, &cp)) {
      return 0.0;
    }
    buffer[size++] = cp;
  }
  uint32_t target = 0;
  size_t target_offset = 0;
  if (!NextCodepoint(ch, &target_offset, &target)) {
    return 0.0;
  }
  return ProbabilityForIds(buffer, size, target);
}

double CharGrammarModel::DeltaLogProb(std::string_view context,
                                      std::string_view word) const {
  uint32_t history[2] = {0, 0};
  size_t history_size = 0;
  // Keep only the trailing Han characters of the context: the model conditions
  // on at most two, and latin text or punctuation resets the run, which is what
  // ScoreText does when it scores the same sentence as a whole.
  size_t offset = 0;
  while (offset < context.size()) {
    uint32_t cp = 0;
    if (!NextCodepoint(context, &offset, &cp)) {
      history_size = 0;
      break;
    }
    if (!IsHan(cp)) {
      history_size = 0;
      continue;
    }
    if (history_size == 0) {
      history[0] = cp;
      history_size = 1;
    } else if (history_size == 1) {
      history[1] = cp;
      history_size = 2;
    } else {
      history[0] = history[1];
      history[1] = cp;
    }
  }

  double sum = 0.0;
  offset = 0;
  while (offset < word.size()) {
    uint32_t cp = 0;
    if (!NextCodepoint(word, &offset, &cp)) {
      break;
    }
    if (!IsHan(cp)) {
      history_size = 0;
      continue;
    }
    sum += std::log(ProbabilityForIds(history, history_size, cp));
    if (history_size == 0) {
      history[0] = cp;
      history_size = 1;
    } else if (history_size == 1) {
      history[1] = cp;
      history_size = 2;
    } else {
      history[0] = history[1];
      history[1] = cp;
    }
  }
  return sum;
}

}  // namespace rime::liyu
