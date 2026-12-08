// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_CORE_NUMBER_MEMORY_H_
#define RIME_LIYU_CORE_NUMBER_MEMORY_H_

#include <cstdint>
#include <map>
#include <mutex>
#include <string>
#include <vector>

namespace rime::liyu {

// One remembered digit string.  `key` is the normalized form (digits only) and
// is what prefix matching runs against; `raw` is what gets committed.
struct NumberMemoryEntry {
  std::string key;
  std::string raw;
  long long first_seen = 0;
  long long last_used = 0;
  uint32_t use_count = 0;
  uint8_t source = 0;  // 0 = committed text, 1 = clipboard
};

// Digit-string memory: what the user has committed or pasted, remembered so a
// later prefix can be completed.  Persistence is one small TSV rewritten
// atomically, matching the `smart_imported.tsv` precedent in this module
// rather than pulling in a second storage engine.
class NumberMemoryStore {
 public:
  static NumberMemoryStore& Instance();

  // Binds the store to the deployed user data directory.  Idempotent; the
  // first successful call loads the file.
  void SetDirectory(const std::string& user_data_dir);

  // Normalizes `text` and records it.  Returns false when the text is not an
  // eligible digit string (too short, or not digits after normalization).
  bool Upsert(const std::string& text, uint8_t source);

  // Prefix lookup, best first.  Empty when `prefix` is not all digits.
  std::vector<NumberMemoryEntry> Match(const std::string& prefix,
                                       size_t limit) const;

  // Whether any entry starts with `prefix`; lets the processor decide whether
  // to take over the key without building a candidate list.
  bool HasPrefix(const std::string& prefix) const;

  std::vector<NumberMemoryEntry> List() const;
  bool Remove(const std::string& key);
  void Clear();

  // Runtime knobs, mirrored from the host.  Clamped to sane ranges.
  void SetLimits(size_t max_entries, int expire_days, int half_life_days);
  void SetMinLength(size_t min_length);

  size_t max_entries() const;
  size_t min_length() const;

  // Test seam: forget everything including the bound directory.
  void ResetForTest();

 private:
  NumberMemoryStore() = default;

  void EnsureLoadedLocked() const;
  void LoadLocked();
  void SaveLocked();
  void EvictLocked();

  static bool Normalize(const std::string& text, std::string* out);
  static bool IsSensitiveKey(const std::string& key);
  double ScoreLocked(const NumberMemoryEntry& entry, long long now) const;

  mutable std::mutex mutex_;
  mutable std::map<std::string, NumberMemoryEntry> entries_;
  mutable bool loaded_ = false;
  std::string directory_;
  std::string path_;

  size_t max_entries_ = 2000;
  size_t min_length_ = 6;
  int expire_days_ = 7;
  int half_life_days_ = 7;
};

// Strips everything but ASCII digits, then drops a leading "86" country code
// when what remains looks like an 11-digit mainland mobile number.
bool NormalizeNumberMemoryKey(const std::string& text, std::string* out);

// True for 15+ digit keys: ID cards and bank cards, which are masked in the
// candidate bar.
bool IsSensitiveNumberMemoryKey(const std::string& key);

// Keeps the tail readable: "**** **** 1234" style masking for the menu.
std::string MaskNumberMemoryForDisplay(const std::string& raw);

}  // namespace rime::liyu

#endif  // RIME_LIYU_CORE_NUMBER_MEMORY_H_
