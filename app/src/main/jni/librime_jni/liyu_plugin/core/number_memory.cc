// SPDX-License-Identifier: GPL-3.0-or-later
#include "core/number_memory.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <sstream>
#include <sys/stat.h>

#include <glog/logging.h>

namespace rime::liyu {

namespace {

constexpr const char kFileName[] = "number-memory.tsv";
constexpr const char kHeader[] = "# rime-liyu-number-memory 1";
constexpr long long kMaxFileBytes = 4LL * 1024 * 1024;
constexpr size_t kMaxLineBytes = 512;
constexpr size_t kMaxRawBytes = 64;
constexpr size_t kMaxPrefixBytes = 32;
constexpr size_t kHardMaxEntries = 20000;
constexpr size_t kHardMaxMinLength = 32;
constexpr int kHardMaxExpireDays = 3650;

long long NowMillis() {
  using namespace std::chrono;
  return duration_cast<milliseconds>(system_clock::now().time_since_epoch())
      .count();
}

// Splits on '\t'; returns false unless exactly `expected` fields are present.
bool SplitTabs(const std::string& line, size_t expected,
               std::vector<std::string>* fields) {
  fields->clear();
  size_t start = 0;
  while (true) {
    const size_t tab = line.find('\t', start);
    if (tab == std::string::npos) {
      fields->push_back(line.substr(start));
      break;
    }
    fields->push_back(line.substr(start, tab - start));
    start = tab + 1;
  }
  return fields->size() == expected;
}

bool ParseLongLong(const std::string& text, long long* out) {
  if (text.empty()) {
    return false;
  }
  char* end = nullptr;
  const long long value = std::strtoll(text.c_str(), &end, 10);
  if (end == nullptr || *end != '\0') {
    return false;
  }
  *out = value;
  return true;
}

bool AllDigits(const std::string& text) {
  if (text.empty()) {
    return false;
  }
  for (char ch : text) {
    if (ch < '0' || ch > '9') {
      return false;
    }
  }
  return true;
}

/**
 * 把 UTF-8 文本截到至多 `max_bytes` 字节，**永远落在完整字符边界上**。
 *
 * 按字节直接 `substr` 会把末尾的多字节汉字截成前几个字节（实测「，」只剩 EF BC），
 * 存进 TSV 的这一行从此是非法 UTF-8；JNI 侧读到它再转 Java 字符串就会 abort
 * 整个输入法进程（BUG-04 的「页面卡死」）。读取侧已换成宽松转换，这里把写入也截对。
 */
std::string TruncateUtf8(const std::string& text, size_t max_bytes) {
  if (text.size() <= max_bytes) {
    return text;
  }
  size_t boundary = 0;
  size_t i = 0;
  while (i < text.size()) {
    const unsigned char lead = static_cast<unsigned char>(text[i]);
    size_t length = 1;
    if (lead >= 0x80) {
      if ((lead & 0xE0) == 0xC0) {
        length = 2;
      } else if ((lead & 0xF0) == 0xE0) {
        length = 3;
      } else if ((lead & 0xF8) == 0xF0) {
        length = 4;
      }
    }
    if (i + length > max_bytes) {
      break;
    }
    i += length;
    boundary = i;
  }
  return text.substr(0, boundary);
}

}  // namespace

bool NormalizeNumberMemoryKey(const std::string& text, std::string* out) {
  if (out == nullptr) {
    return false;
  }
  std::string digits;
  digits.reserve(text.size());
  for (char ch : text) {
    if (ch >= '0' && ch <= '9') {
      digits.push_back(ch);
    }
  }
  if (digits.size() > kMaxPrefixBytes * 4) {
    return false;
  }
  // Drop a leading mainland country code only when the remainder is exactly
  // the 11-digit shape, so an unrelated long number keeps its own key.
  if (digits.size() == 13 && digits.compare(0, 2, "86") == 0 &&
      digits[2] == '1') {
    digits.erase(0, 2);
  }
  if (digits.empty()) {
    return false;
  }
  *out = std::move(digits);
  return true;
}

bool IsSensitiveNumberMemoryKey(const std::string& key) {
  return key.size() >= 15;
}

std::string MaskNumberMemoryForDisplay(const std::string& raw) {
  // Keep the last four digits, mask everything before them.  Separators that
  // survived in `raw` are dropped so the mask reads as one token.
  std::string digits;
  digits.reserve(raw.size());
  for (char ch : raw) {
    if (ch >= '0' && ch <= '9') {
      digits.push_back(ch);
    }
  }
  if (digits.size() <= 4) {
    return std::string(4, '*');
  }
  return std::string(digits.size() - 4, '*') + digits.substr(digits.size() - 4);
}

NumberMemoryStore& NumberMemoryStore::Instance() {
  static NumberMemoryStore store;
  return store;
}

void NumberMemoryStore::SetDirectory(const std::string& user_data_dir) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (user_data_dir.empty() || directory_ == user_data_dir) {
    return;
  }
  directory_ = user_data_dir;
  // The deployed directory always exists, but binding must not silently become
  // read-only when it does not (a fresh install, or a caller that passes its own).
  ::mkdir(directory_.c_str(), 0755);
  path_ = directory_;
  if (!path_.empty() && path_.back() != '/') {
    path_.push_back('/');
  }
  path_ += kFileName;
  loaded_ = false;
  entries_.clear();
  EnsureLoadedLocked();
}

void NumberMemoryStore::SetLimits(size_t max_entries,
                                  int expire_days,
                                  int half_life_days) {
  std::lock_guard<std::mutex> lock(mutex_);
  max_entries_ = std::clamp<size_t>(max_entries, 1, kHardMaxEntries);
  expire_days_ = std::clamp(expire_days, 1, kHardMaxExpireDays);
  half_life_days_ = std::clamp(half_life_days, 1, kHardMaxExpireDays);
}

void NumberMemoryStore::SetMinLength(size_t min_length) {
  std::lock_guard<std::mutex> lock(mutex_);
  min_length_ = std::clamp<size_t>(min_length, 1, kHardMaxMinLength);
}

size_t NumberMemoryStore::max_entries() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return max_entries_;
}

size_t NumberMemoryStore::min_length() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return min_length_;
}

void NumberMemoryStore::EnsureLoadedLocked() const {
  if (loaded_) {
    return;
  }
  loaded_ = true;
  const_cast<NumberMemoryStore*>(this)->LoadLocked();
}

void NumberMemoryStore::LoadLocked() {
  entries_.clear();
  if (path_.empty()) {
    return;
  }
  std::ifstream stream(path_, std::ios::binary | std::ios::in);
  if (!stream) {
    return;
  }
  std::string line;
  if (!std::getline(stream, line)) {
    return;
  }
  if (!line.empty() && line.back() == '\r') {
    line.pop_back();
  }
  if (line != kHeader) {
    LOG(WARNING) << "number memory: unexpected header, starting empty";
    return;
  }
  long long consumed = static_cast<long long>(line.size()) + 1;
  size_t parsed = 0;
  while (std::getline(stream, line)) {
    consumed += static_cast<long long>(line.size()) + 1;
    if (consumed > kMaxFileBytes) {
      LOG(WARNING) << "number memory: file exceeds the size budget";
      break;
    }
    if (!line.empty() && line.back() == '\r') {
      line.pop_back();
    }
    if (line.empty() || line.size() > kMaxLineBytes) {
      continue;
    }
    std::vector<std::string> fields;
    if (!SplitTabs(line, 6, &fields)) {
      continue;
    }
    if (!AllDigits(fields[0]) || fields[0].size() > kMaxPrefixBytes) {
      continue;
    }
    NumberMemoryEntry entry;
    entry.key = fields[0];
    entry.raw = TruncateUtf8(fields[1], kMaxRawBytes);
    long long first = 0;
    long long last = 0;
    long long count = 0;
    long long source = 0;
    if (!ParseLongLong(fields[2], &first) || !ParseLongLong(fields[3], &last) ||
        !ParseLongLong(fields[4], &count) ||
        !ParseLongLong(fields[5], &source)) {
      continue;
    }
    entry.first_seen = first;
    entry.last_used = last;
    entry.use_count = count < 0 ? 0 : static_cast<uint32_t>(count);
    entry.source = source == 1 ? 1 : 0;
    entries_[entry.key] = std::move(entry);
    if (++parsed >= kHardMaxEntries) {
      break;
    }
  }
  if (entries_.size() > max_entries_) {
    EvictLocked();
    SaveLocked();
  }
}

void NumberMemoryStore::SaveLocked() {
  if (path_.empty()) {
    return;
  }
  const std::string temp = path_ + ".tmp";
  {
    std::ofstream stream(temp, std::ios::binary | std::ios::out |
                                   std::ios::trunc);
    if (!stream) {
      LOG(WARNING) << "number memory: cannot open the temp file for writing";
      return;
    }
    stream << kHeader << '\n';
    for (const auto& pair : entries_) {
      const NumberMemoryEntry& entry = pair.second;
      stream << entry.key << '\t' << entry.raw << '\t' << entry.first_seen
             << '\t' << entry.last_used << '\t' << entry.use_count << '\t'
             << static_cast<int>(entry.source) << '\n';
    }
    stream.flush();
    if (!stream) {
      LOG(WARNING) << "number memory: write failed";
      std::remove(temp.c_str());
      return;
    }
  }
  if (std::rename(temp.c_str(), path_.c_str()) != 0) {
    LOG(WARNING) << "number memory: atomic rename failed";
    std::remove(temp.c_str());
  }
}

void NumberMemoryStore::EvictLocked() {
  if (entries_.size() <= max_entries_) {
    return;
  }
  std::vector<std::pair<long long, std::string>> order;
  order.reserve(entries_.size());
  for (const auto& pair : entries_) {
    order.emplace_back(pair.second.last_used, pair.first);
  }
  std::sort(order.begin(), order.end());
  const size_t excess = entries_.size() - max_entries_;
  for (size_t i = 0; i < excess && i < order.size(); ++i) {
    entries_.erase(order[i].second);
  }
}

bool NumberMemoryStore::Upsert(const std::string& text, uint8_t source) {
  std::string key;
  if (!NormalizeNumberMemoryKey(text, &key)) {
    return false;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  EnsureLoadedLocked();
  if (key.size() < min_length_) {
    return false;
  }
  const long long now = NowMillis();
  auto found = entries_.find(key);
  if (found == entries_.end()) {
    if (entries_.size() >= max_entries_) {
      EvictLocked();
    }
    NumberMemoryEntry entry;
    entry.key = key;
    entry.raw = TruncateUtf8(text, kMaxRawBytes);
    entry.first_seen = now;
    entry.last_used = now;
    entry.use_count = 1;
    entry.source = source == 1 ? 1 : 0;
    entries_[key] = std::move(entry);
  } else {
    NumberMemoryEntry& entry = found->second;
    entry.raw = TruncateUtf8(text, kMaxRawBytes);
    entry.last_used = now;
    if (entry.use_count < UINT32_MAX) {
      ++entry.use_count;
    }
    entry.source = source == 1 ? 1 : 0;
  }
  SaveLocked();
  return true;
}

bool NumberMemoryStore::HasPrefix(const std::string& prefix) const {
  if (prefix.empty() || !AllDigits(prefix)) {
    return false;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  EnsureLoadedLocked();
  auto it = entries_.lower_bound(prefix);
  return it != entries_.end() && it->first.compare(0, prefix.size(), prefix) == 0;
}

double NumberMemoryStore::ScoreLocked(const NumberMemoryEntry& entry,
                                      long long now) const {
  const double age_ms =
      std::max<long long>(0, now - entry.last_used);
  const double age_days = age_ms / (1000.0 * 60.0 * 60.0 * 24.0);
  const double half_life = static_cast<double>(half_life_days_);
  const double decay = std::exp(-age_days * std::log(2.0) / half_life);
  const double weight =
      std::log2(1.0 + static_cast<double>(entry.use_count));
  return weight * decay;
}

std::vector<NumberMemoryEntry> NumberMemoryStore::Match(
    const std::string& prefix,
    size_t limit) const {
  std::vector<NumberMemoryEntry> result;
  if (prefix.empty() || !AllDigits(prefix) || limit == 0) {
    return result;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  EnsureLoadedLocked();
  const long long now = NowMillis();
  const long long expire_ms =
      static_cast<long long>(expire_days_) * 24LL * 60LL * 60LL * 1000LL;
  std::vector<std::pair<double, NumberMemoryEntry>> scored;
  for (auto it = entries_.lower_bound(prefix);
       it != entries_.end() &&
       it->first.compare(0, prefix.size(), prefix) == 0;
       ++it) {
    const NumberMemoryEntry& entry = it->second;
    if (entry.key == prefix) {
      continue;  // already typed in full; nothing left to complete
    }
    if (entry.use_count < 2 && now - entry.last_used > expire_ms) {
      continue;
    }
    scored.emplace_back(ScoreLocked(entry, now), entry);
  }
  std::stable_sort(scored.begin(), scored.end(),
                   [](const auto& left, const auto& right) {
                     return left.first > right.first;
                   });
  result.reserve(std::min(limit, scored.size()));
  for (size_t i = 0; i < scored.size() && i < limit; ++i) {
    result.push_back(std::move(scored[i].second));
  }
  return result;
}

std::vector<NumberMemoryEntry> NumberMemoryStore::List() const {
  std::lock_guard<std::mutex> lock(mutex_);
  EnsureLoadedLocked();
  std::vector<NumberMemoryEntry> result;
  result.reserve(entries_.size());
  for (const auto& pair : entries_) {
    result.push_back(pair.second);
  }
  std::stable_sort(result.begin(), result.end(),
                   [](const NumberMemoryEntry& left,
                      const NumberMemoryEntry& right) {
                     return left.last_used > right.last_used;
                   });
  return result;
}

bool NumberMemoryStore::Remove(const std::string& key) {
  std::string normalized;
  if (!NormalizeNumberMemoryKey(key, &normalized)) {
    return false;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  EnsureLoadedLocked();
  if (entries_.erase(normalized) == 0) {
    return false;
  }
  SaveLocked();
  return true;
}

void NumberMemoryStore::Clear() {
  std::lock_guard<std::mutex> lock(mutex_);
  entries_.clear();
  loaded_ = true;
  SaveLocked();
}

void NumberMemoryStore::ResetForTest() {
  std::lock_guard<std::mutex> lock(mutex_);
  entries_.clear();
  loaded_ = false;
  directory_.clear();
  path_.clear();
}

}  // namespace rime::liyu
