// SPDX-License-Identifier: GPL-3.0-or-later
#include "translators/local_dictionary_translator.h"

#include <algorithm>
#include <climits>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <string_view>

#include <rime/candidate.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/segmentation.h>
#include <rime/service.h>
#include <rime/translation.h>

namespace rime::liyu {

namespace {

constexpr const char kFileName[] = "smart_imported.tsv";
constexpr const char kRevisionPrefix[] = "# revision ";
constexpr const char kPackDirectory[] = "smart_packs";
constexpr const char kPackSuffix[] = ".tsv";
constexpr long long kMaxFileBytes = 8LL * 1024 * 1024;
constexpr long long kMaxPackTotalBytes = 32LL * 1024 * 1024;
constexpr size_t kMaxPackFiles = 64;
constexpr size_t kMaxLineBytes = 1024;
constexpr size_t kMaxEntriesPerCode = 64;
// Imported words plus every installed pack; the three shipped packs are ~41k
// rows together, so the ceiling has to leave room for a full personal file too.
constexpr size_t kMaxParsedEntries = 200000;
constexpr size_t kMaxInputLength = 160;
constexpr size_t kMaxCandidates = 32;
constexpr double kImportedQualityBase = 99.0;
// Packs rank under the user's own words but still above ordinary dictionary
// rows, which carry weights well below this band.
constexpr double kPackQualityBase = 98.0;
constexpr double kImportedWeightCeiling = 1000000.0;

bool IsValidInput(std::string_view input) {
  if (input.empty() || input.size() > kMaxInputLength) {
    return false;
  }
  for (char ch : input) {
    const bool lower = ch >= 'a' && ch <= 'z';
    if (!lower && ch != '\'') {
      return false;
    }
  }
  return true;
}

bool IsLowercaseOrSpace(std::string_view code) {
  if (code.empty()) {
    return false;
  }
  for (char ch : code) {
    if (ch != ' ' && (ch < 'a' || ch > 'z')) {
      return false;
    }
  }
  return true;
}

bool AllDigits(std::string_view value) {
  if (value.empty()) {
    return false;
  }
  for (char ch : value) {
    if (ch < '0' || ch > '9') {
      return false;
    }
  }
  return true;
}

void StripCarriageReturn(std::string* line) {
  if (!line->empty() && line->back() == '\r') {
    line->pop_back();
  }
}

// Lua pattern '^([^\t]+)\t([^\t]+)\t(%d+)$'
bool ParseLine(std::string_view line,
               std::string* text,
               std::string* code,
               long long* weight) {
  const size_t first = line.find('\t');
  if (first == std::string_view::npos || first == 0) {
    return false;
  }
  const size_t second = line.find('\t', first + 1);
  if (second == std::string_view::npos || second == first + 1) {
    return false;
  }
  const std::string_view text_part = line.substr(0, first);
  const std::string_view code_part = line.substr(first + 1, second - first - 1);
  const std::string_view weight_part = line.substr(second + 1);
  if (!AllDigits(weight_part)) {
    return false;
  }
  *text = std::string(text_part);
  *code = std::string(code_part);
  long long parsed = 0;
  bool overflow = false;
  for (char ch : weight_part) {
    const int digit = ch - '0';
    if (parsed > (LLONG_MAX - digit) / 10) {
      overflow = true;
      break;
    }
    parsed = parsed * 10 + digit;
  }
  *weight = overflow ? LLONG_MAX : parsed;
  return true;
}

}  // namespace

bool LiyuLocalDictionaryTranslator::PackFile::operator==(
    const PackFile& other) const {
  return name == other.name && size == other.size && mtime == other.mtime;
}

LiyuLocalDictionaryTranslator::LiyuLocalDictionaryTranslator(
    const Ticket& ticket)
    : Translator(ticket) {
  rime::path directory = rime::Service::instance().deployer().user_data_dir;
  if (!directory.empty()) {
    path_ = (directory / kFileName).to_utf8_string();
    packs_dir_ = (directory / kPackDirectory).to_utf8_string();
  }
}

LiyuLocalDictionaryTranslator::~LiyuLocalDictionaryTranslator() {
  words_.clear();
  imported_words_.clear();
  pack_words_.clear();
  packs_.clear();
  revision_.clear();
  has_revision_ = false;
  packs_loaded_ = false;
}

bool LiyuLocalDictionaryTranslator::FingerprintPacks(
    const std::string& directory,
    std::vector<PackFile>* packs) {
  packs->clear();
  std::error_code error;
  if (!std::filesystem::is_directory(directory, error) || error) {
    return true;
  }
  for (std::filesystem::directory_iterator it(directory, error), end;
       !error && it != end; it.increment(error)) {
    if (!it->is_regular_file(error) || error) {
      break;
    }
    const std::string name = it->path().filename().string();
    if (name.size() <= std::string_view(kPackSuffix).size() ||
        name.compare(name.size() - std::string_view(kPackSuffix).size(),
                     std::string_view(kPackSuffix).size(), kPackSuffix) != 0) {
      continue;
    }
    if (packs->size() >= kMaxPackFiles) {
      break;
    }
    PackFile entry;
    entry.name = name;
    const auto size = it->file_size(error);
    if (error) {
      break;
    }
    const auto stamp = it->last_write_time(error);
    if (error) {
      break;
    }
    entry.size = static_cast<long long>(size);
    entry.mtime = static_cast<long long>(stamp.time_since_epoch().count());
    packs->push_back(std::move(entry));
  }
  if (error) {
    packs->clear();
    return false;
  }
  // Stable order: the same set of files must always merge the same way.
  std::sort(packs->begin(), packs->end(),
            [](const PackFile& left, const PackFile& right) {
              return left.name < right.name;
            });
  return true;
}

bool LiyuLocalDictionaryTranslator::RefreshImported() {
  if (path_.empty()) {
    imported_words_.clear();
    revision_.clear();
    has_revision_ = false;
    return true;
  }
  std::ifstream stream(path_, std::ios::binary | std::ios::in);
  if (!stream) {
    const bool changed = !imported_words_.empty() || has_revision_;
    imported_words_.clear();
    revision_.clear();
    has_revision_ = false;
    return changed;
  }

  std::string first_line;
  if (!std::getline(stream, first_line)) {
    first_line.clear();
  }
  StripCarriageReturn(&first_line);
  const std::streampos body_offset = stream.tellg();
  stream.seekg(0, std::ios::end);
  const long long file_bytes = static_cast<long long>(stream.tellg());
  stream.seekg(body_offset);

  if (has_revision_ && first_line == revision_) {
    return false;
  }
  if (file_bytes > kMaxFileBytes || first_line.empty() ||
      first_line.compare(0, sizeof(kRevisionPrefix) - 1, kRevisionPrefix) !=
          0 ||
      body_offset == std::streampos(-1)) {
    imported_words_.clear();
    revision_.clear();
    has_revision_ = false;
    return true;
  }

  std::unordered_map<std::string, std::vector<Entry>> words;
  size_t count = 0;
  std::string line;
  while (std::getline(stream, line)) {
    StripCarriageReturn(&line);
    if (line.size() <= kMaxLineBytes) {
      std::string text;
      std::string code;
      long long weight = 0;
      if (ParseLine(line, &text, &code, &weight) &&
          IsLowercaseOrSpace(code)) {
        code.erase(std::remove(code.begin(), code.end(), ' '), code.end());
        std::vector<Entry>& entries = words[code];
        if (entries.size() < kMaxEntriesPerCode) {
          entries.push_back(Entry{std::move(text), weight, 0});
        }
        ++count;
      }
    }
    if (count >= kMaxParsedEntries) {
      break;
    }
  }
  imported_words_ = std::move(words);
  revision_ = first_line;
  has_revision_ = true;
  return true;
}

bool LiyuLocalDictionaryTranslator::RefreshPacks() {
  std::vector<PackFile> current;
  if (packs_dir_.empty() || !FingerprintPacks(packs_dir_, &current)) {
    const bool changed = !pack_words_.empty() || packs_loaded_;
    pack_words_.clear();
    packs_.clear();
    packs_loaded_ = false;
    return changed;
  }
  if (packs_loaded_ && current == packs_) {
    return false;
  }

  std::unordered_map<std::string, std::vector<Entry>> words;
  long long total_bytes = 0;
  size_t count = 0;
  for (const PackFile& pack : current) {
    if (pack.size > kMaxFileBytes || total_bytes + pack.size > kMaxPackTotalBytes) {
      continue;
    }
    const std::string path = (std::filesystem::path(packs_dir_) / pack.name).string();
    std::ifstream stream(path, std::ios::binary | std::ios::in);
    if (!stream) {
      continue;
    }
    total_bytes += pack.size;
    std::string line;
    while (std::getline(stream, line)) {
      StripCarriageReturn(&line);
      if (line.empty() || line.front() == '#') {
        // Pack files are written by `scripts/packs-to-tsv.py`; a comment line is
        // allowed and carries no entry.
        continue;
      }
      if (line.size() > kMaxLineBytes) {
        continue;
      }
      std::string text;
      std::string code;
      long long weight = 0;
      if (ParseLine(line, &text, &code, &weight) &&
          IsLowercaseOrSpace(code)) {
        code.erase(std::remove(code.begin(), code.end(), ' '), code.end());
        std::vector<Entry>& entries = words[code];
        if (entries.size() < kMaxEntriesPerCode) {
          entries.push_back(Entry{std::move(text), weight, 1});
        }
        ++count;
      }
      if (count >= kMaxParsedEntries) {
        break;
      }
    }
    if (count >= kMaxParsedEntries) {
      break;
    }
  }
  pack_words_ = std::move(words);
  packs_ = std::move(current);
  packs_loaded_ = true;
  return true;
}

void LiyuLocalDictionaryTranslator::RebuildMerged() {
  std::unordered_map<std::string, std::vector<Entry>> merged;
  for (const auto& pair : imported_words_) {
    std::vector<Entry>& target = merged[pair.first];
    for (const Entry& entry : pair.second) {
      if (target.size() >= kMaxEntriesPerCode) {
        break;
      }
      target.push_back(entry);
    }
  }
  for (const auto& pair : pack_words_) {
    std::vector<Entry>& target = merged[pair.first];
    for (const Entry& entry : pair.second) {
      if (target.size() >= kMaxEntriesPerCode) {
        break;
      }
      target.push_back(entry);
    }
  }
  for (auto& pair : merged) {
    std::stable_sort(pair.second.begin(), pair.second.end(),
                     [](const Entry& left, const Entry& right) {
                       return left.weight > right.weight;
                     });
  }
  words_ = std::move(merged);
}

void LiyuLocalDictionaryTranslator::Refresh() {
  const bool imported_changed = RefreshImported();
  const bool packs_changed = RefreshPacks();
  if (imported_changed || packs_changed) {
    RebuildMerged();
  }
}

an<Translation> LiyuLocalDictionaryTranslator::Query(
    const string& input,
    const Segment& segment) {
  if (!engine_ || !engine_->context()) {
    return nullptr;
  }
  Context* ctx = engine_->context();
  if (ctx->get_option("ascii_mode") ||
      ctx->get_option("smart_sensitive_input")) {
    return nullptr;
  }
  if (!IsValidInput(input)) {
    return nullptr;
  }
  Refresh();

  std::string key;
  key.reserve(input.size());
  for (char ch : input) {
    if (ch != '\'') {
      key.push_back(ch);
    }
  }
  auto found = words_.find(key);
  if (found == words_.end() || found->second.empty()) {
    return nullptr;
  }
  auto translation = New<FifoTranslation>();
  size_t index = 0;
  for (const Entry& entry : found->second) {
    const double capped = entry.weight > 0
                              ? std::min(static_cast<double>(entry.weight),
                                         kImportedWeightCeiling)
                              : 0.0;
    const bool from_pack = entry.source == 1;
    auto candidate = New<SimpleCandidate>(
        from_pack ? "clean_pack" : "clean_imported", segment.start, segment.end,
        entry.text, from_pack ? std::string("词包") : std::string("用户词库"));
    const double base = from_pack ? kPackQualityBase : kImportedQualityBase;
    candidate->set_quality(base + capped / kImportedWeightCeiling);
    translation->Append(std::move(candidate));
    ++index;
    if (index >= kMaxCandidates) {
      break;
    }
  }
  return translation->exhausted() ? nullptr : translation;
}

}  // namespace rime::liyu
