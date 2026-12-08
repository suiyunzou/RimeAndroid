// SPDX-License-Identifier: GPL-3.0-or-later
#include "core/local_rules.h"

#include <algorithm>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <string_view>

#include <rime/service.h>

namespace rime::liyu {

namespace {

constexpr const char kRulesFileName[] = "clean_local_rules.tsv";
constexpr const char kDomainsFileName[] = "clean_email_domains.txt";
// Same caps as `LocalRuleStore`: the UI refuses to write anything larger, so a
// bigger file on disk can only be an edit made outside the app.
constexpr long long kMaxRulesBytes = 65536;
constexpr long long kMaxDomainsBytes = 17000;
constexpr size_t kMaxRules = 128;
constexpr size_t kMaxValuesPerTrigger = 32;
constexpr size_t kMaxTriggerCodePoints = 32;
constexpr size_t kMaxValueCodePoints = 80;
constexpr size_t kMaxDomains = 64;
constexpr size_t kMaxDomainLength = 253;
constexpr size_t kMaxDomainLabel = 63;
constexpr const char kShortcutKind[] = "shortcut";
constexpr const char kSymbolTriggers[] = "#$%&*+=";
constexpr const char kDefaultDomains[] =
    "qq.com\ngmail.com\nproton.me\n163.com\n126.com\noutlook.com\nhotmail.com\n"
    "icloud.com";

bool IsAsciiLower(char ch) { return ch >= 'a' && ch <= 'z'; }

bool IsAsciiDigit(char ch) { return ch >= '0' && ch <= '9'; }

bool HasControlChar(std::string_view text) {
  for (char ch : text) {
    const unsigned char byte = static_cast<unsigned char>(ch);
    if (byte < 0x20 || byte == 0x7f) {
      return true;
    }
  }
  return false;
}

size_t CodePoints(std::string_view text) {
  size_t count = 0;
  for (char ch : text) {
    // Count only UTF-8 lead bytes; the tail bytes are ignored on purpose: this
    // is a length guard, not a decoder.
    if ((static_cast<unsigned char>(ch) & 0xc0) != 0x80) {
      ++count;
    }
  }
  return count;
}

void StripCarriageReturn(std::string* line) {
  if (!line->empty() && line->back() == '\r') {
    line->pop_back();
  }
}

// `LocalRuleStore.normalizeRule`: a shortcut trigger is `[a-z]+` or exactly one
// of the symbol keys; anything else belongs to the post-commit rule kind.
bool IsShortcutTrigger(std::string_view trigger) {
  if (trigger.empty() || CodePoints(trigger) > kMaxTriggerCodePoints) {
    return false;
  }
  if (trigger.size() == 1 &&
      std::string_view(kSymbolTriggers).find(trigger[0]) !=
          std::string_view::npos) {
    return true;
  }
  return std::all_of(trigger.begin(), trigger.end(), IsAsciiLower);
}

bool IsValidValue(std::string_view value) {
  return !value.empty() && CodePoints(value) <= kMaxValueCodePoints &&
         !HasControlChar(value) &&
         value.find_first_not_of(' ') != std::string_view::npos;
}

// `LocalRuleStore.normalizeDomain`: lower-case, no leading `@`, no trailing dot,
// every label 1..63 of `[a-z0-9-]` and not starting/ending with `-`.
bool IsValidDomain(std::string_view domain) {
  if (domain.size() < 3 || domain.size() > kMaxDomainLength ||
      domain.find('.') == std::string_view::npos ||
      domain.front() == '.' || domain.back() == '.' ||
      domain.find("..") != std::string_view::npos) {
    return false;
  }
  size_t label_start = 0;
  while (label_start <= domain.size()) {
    const size_t dot = domain.find('.', label_start);
    const size_t label_end =
        dot == std::string_view::npos ? domain.size() : dot;
    const std::string_view label =
        domain.substr(label_start, label_end - label_start);
    if (label.empty() || label.size() > kMaxDomainLabel ||
        label.front() == '-' || label.back() == '-') {
      return false;
    }
    for (char ch : label) {
      if (!IsAsciiLower(ch) && !IsAsciiDigit(ch) && ch != '-') {
        return false;
      }
    }
    if (dot == std::string_view::npos) {
      break;
    }
    label_start = dot + 1;
  }
  const std::string_view last = domain.substr(domain.rfind('.') + 1);
  return !std::all_of(last.begin(), last.end(), IsAsciiDigit);
}

std::string AsciiLower(std::string_view text) {
  std::string lowered(text);
  for (char& ch : lowered) {
    if (ch >= 'A' && ch <= 'Z') {
      ch = static_cast<char>(ch - 'A' + 'a');
    }
  }
  return lowered;
}

std::string TrimSpaces(std::string_view text) {
  const size_t first = text.find_first_not_of(" \t\r\n\v\f");
  if (first == std::string_view::npos) {
    return std::string();
  }
  const size_t last = text.find_last_not_of(" \t\r\n\v\f");
  return std::string(text.substr(first, last - first + 1));
}

// `LocalRuleStore.parseRules` writes `kind\ttrigger\tvalue`; a row with a
// different field count is drift, not a rule.
bool ParseRuleLine(std::string_view line,
                   std::string* kind,
                   std::string* trigger,
                   std::string* value) {
  const size_t first = line.find('\t');
  if (first == std::string_view::npos) {
    return false;
  }
  const size_t second = line.find('\t', first + 1);
  if (second == std::string_view::npos) {
    return false;
  }
  if (line.find('\t', second + 1) != std::string_view::npos) {
    return false;
  }
  *kind = std::string(line.substr(0, first));
  *trigger = std::string(line.substr(first + 1, second - first - 1));
  *value = std::string(line.substr(second + 1));
  return true;
}

}  // namespace

LocalRules& LocalRules::Instance() {
  static LocalRules instance;
  return instance;
}

bool LocalRules::Fingerprint::operator==(const Fingerprint& other) const {
  return present == other.present && size == other.size &&
         mtime == other.mtime;
}

void LocalRules::ResetForTest(const std::string& user_data_dir) {
  std::lock_guard<std::mutex> lock(mutex_);
  BindLocked(user_data_dir);
}

void LocalRules::BindLocked(const std::string& user_data_dir) {
  directory_ = user_data_dir;
  rules_path_ = (std::filesystem::path(user_data_dir) / kRulesFileName).string();
  domains_path_ =
      (std::filesystem::path(user_data_dir) / kDomainsFileName).string();
  rules_fingerprint_ = Fingerprint();
  domains_fingerprint_ = Fingerprint();
  loaded_ = false;
  shortcuts_.clear();
  domains_.clear();
}

void LocalRules::RefreshLocked() {
  if (rules_path_.empty()) {
    const std::string directory =
        Service::instance().deployer().user_data_dir.to_utf8_string();
    if (directory.empty()) {
      return;
    }
    BindLocked(directory);
  }

  auto fingerprint = [](const std::string& path) {
    Fingerprint result;
    std::error_code error;
    if (!std::filesystem::exists(path, error) || error) {
      return result;
    }
    auto size = std::filesystem::file_size(path, error);
    if (error) {
      return result;
    }
    auto stamp = std::filesystem::last_write_time(path, error);
    if (error) {
      return result;
    }
    result.present = true;
    result.size = static_cast<long long>(size);
    result.mtime = static_cast<long long>(stamp.time_since_epoch().count());
    return result;
  };

  const Fingerprint rules_now = fingerprint(rules_path_);
  const Fingerprint domains_now = fingerprint(domains_path_);
  if (loaded_ && rules_now == rules_fingerprint_ &&
      domains_now == domains_fingerprint_) {
    return;
  }

  std::unordered_map<std::string, std::vector<std::string>> shortcuts;
  std::vector<std::string> domains;

  if (rules_now.present && rules_now.size <= kMaxRulesBytes) {
    std::ifstream stream(rules_path_, std::ios::binary | std::ios::in);
    std::string line;
    size_t rows = 0;
    bool usable = static_cast<bool>(stream);
    while (usable && std::getline(stream, line)) {
      StripCarriageReturn(&line);
      if (line.empty()) {
        continue;
      }
      if (rows >= kMaxRules) {
        // The UI caps the file at 128 rows; a longer file is not a revision we
        // can represent, so keep the rules we already understood and drop the
        // rest instead of half-loading an unknown format.
        break;
      }
      std::string kind;
      std::string trigger;
      std::string value;
      if (!ParseRuleLine(line, &kind, &trigger, &value)) {
        usable = false;
        break;
      }
      if (kind != kShortcutKind) {
        // `next` rows are a post-commit recommendation; they have no place in
        // a translator and are skipped on purpose.
        continue;
      }
      if (!IsShortcutTrigger(trigger) || !IsValidValue(value)) {
        usable = false;
        break;
      }
      std::vector<std::string>& values = shortcuts[trigger];
      if (values.size() < kMaxValuesPerTrigger) {
        values.push_back(value);
      }
      ++rows;
    }
    if (!usable) {
      shortcuts.clear();
    }
  }

  if (domains_now.present && domains_now.size <= kMaxDomainsBytes) {
    std::ifstream stream(domains_path_, std::ios::binary | std::ios::in);
    std::string line;
    bool usable = static_cast<bool>(stream);
    while (usable && std::getline(stream, line)) {
      const std::string trimmed = TrimSpaces(line);
      if (trimmed.empty()) {
        continue;
      }
      if (domains.size() >= kMaxDomains) {
        break;
      }
      std::string domain = AsciiLower(trimmed);
      if (!domain.empty() && domain.front() == '@') {
        domain.erase(0, 1);
      }
      if (!domain.empty() && domain.back() == '.') {
        domain.pop_back();
      }
      if (!IsValidDomain(domain)) {
        usable = false;
        break;
      }
      if (std::find(domains.begin(), domains.end(), domain) == domains.end()) {
        domains.push_back(std::move(domain));
      }
    }
    if (!usable) {
      domains.clear();
    }
  } else if (!domains_now.present) {
    // `LocalRuleStore.parseDomains(null)` hands the UI a default list when the
    // file does not exist yet; the engine shows the same list so `@` is never a
    // dead key on a fresh install.
    std::string_view rest(kDefaultDomains);
    while (!rest.empty()) {
      const size_t end = rest.find('\n');
      domains.emplace_back(rest.substr(0, end));
      if (end == std::string_view::npos) {
        break;
      }
      rest.remove_prefix(end + 1);
    }
  }

  shortcuts_ = std::move(shortcuts);
  domains_ = std::move(domains);
  rules_fingerprint_ = rules_now;
  domains_fingerprint_ = domains_now;
  loaded_ = true;
}

bool LocalRules::ShortcutCandidates(const std::string& trigger,
                                    std::vector<std::string>* values) {
  if (values == nullptr) {
    return false;
  }
  values->clear();
  std::lock_guard<std::mutex> lock(mutex_);
  RefreshLocked();
  auto found = shortcuts_.find(trigger);
  if (found == shortcuts_.end() || found->second.empty()) {
    return false;
  }
  *values = found->second;
  return true;
}

bool LocalRules::HasShortcut(const std::string& trigger) {
  std::lock_guard<std::mutex> lock(mutex_);
  RefreshLocked();
  auto found = shortcuts_.find(trigger);
  return found != shortcuts_.end() && !found->second.empty();
}

bool LocalRules::EmailCandidates(const std::string& typed,
                                 std::vector<std::string>* values) {
  if (values == nullptr) {
    return false;
  }
  values->clear();
  std::lock_guard<std::mutex> lock(mutex_);
  RefreshLocked();
  if (typed.empty() || typed.front() != '@' || domains_.empty()) {
    return false;
  }
  const std::string prefix = AsciiLower(std::string_view(typed).substr(1));
  for (const std::string& domain : domains_) {
    if (!domain.empty() && domain.compare(0, prefix.size(), prefix) == 0) {
      values->push_back("@" + domain);
    }
  }
  return !values->empty();
}

bool LocalRules::HasEmailDomains() {
  std::lock_guard<std::mutex> lock(mutex_);
  RefreshLocked();
  return !domains_.empty();
}

}  // namespace rime::liyu
