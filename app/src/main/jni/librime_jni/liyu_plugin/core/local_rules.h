// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_CORE_LOCAL_RULES_H_
#define RIME_LIYU_CORE_LOCAL_RULES_H_

#include <cstddef>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace rime::liyu {

// The user's own shortcut rules, as written by `LocalRuleStore` on the Kotlin
// side:
//
//   clean_local_rules.tsv     `kind<TAB>trigger<TAB>value`, one candidate per row
//   clean_email_domains.txt   one domain per line
//
// Both files are user-owned: they can change at any time while the engine is
// running, so every read validates a fingerprint (size + mtime) and reloads the
// whole revision at once.  A malformed file is treated as "no rules" instead of
// a partial set: half a rule file would silently invent candidates.
class LocalRules {
 public:
  static LocalRules& Instance();

  // Exact trigger hit.  `trigger` is one of `[a-z]+` or a single symbol from
  // `#$%&*+=`; values keep the file order the user set in the UI.
  bool ShortcutCandidates(const std::string& trigger,
                          std::vector<std::string>* values);

  // Whether `trigger` has at least one usable shortcut, so the processor can
  // decide to take the key without building a candidate list.
  bool HasShortcut(const std::string& trigger);

  // `typed` is the whole composition and must start with `@`.  Returns the
  // domains that start with the typed prefix, in file order, each written as
  // the full `@domain` text the user expects to see.
  bool EmailCandidates(const std::string& typed,
                       std::vector<std::string>* values);

  // Whether `@` should start an email composition at all.
  bool HasEmailDomains();

  // Test seam: forget the loaded revision so the next call re-reads the files.
  void ResetForTest(const std::string& user_data_dir);

 private:
  LocalRules() = default;

  struct Fingerprint {
    bool present = false;
    long long size = 0;
    long long mtime = 0;
    bool operator==(const Fingerprint& other) const;
  };

  void RefreshLocked();
  void BindLocked(const std::string& user_data_dir);

  mutable std::mutex mutex_;
  std::string directory_;
  std::string rules_path_;
  std::string domains_path_;
  Fingerprint rules_fingerprint_;
  Fingerprint domains_fingerprint_;
  bool loaded_ = false;
  std::unordered_map<std::string, std::vector<std::string>> shortcuts_;
  std::vector<std::string> domains_;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_CORE_LOCAL_RULES_H_
