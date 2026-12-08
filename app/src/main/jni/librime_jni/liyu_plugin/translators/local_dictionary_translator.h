// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_TRANSLATORS_LOCAL_DICTIONARY_TRANSLATOR_H_
#define RIME_LIYU_TRANSLATORS_LOCAL_DICTIONARY_TRANSLATOR_H_

#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

#include <rime/translator.h>

namespace rime::liyu {

// App-private imported words (`smart_imported.tsv`) plus the public word packs
// installed under `smart_packs/*.tsv`.
//
// The imported file is reloaded when its `# revision <id>` header changes. Each
// pack file is fingerprinted by name, size and mtime, and the whole set is
// re-read when any of them changes, so installing, updating or deleting a pack
// takes effect on the next query without restarting the engine.
class LiyuLocalDictionaryTranslator : public Translator {
 public:
  explicit LiyuLocalDictionaryTranslator(const Ticket& ticket);
  ~LiyuLocalDictionaryTranslator() override;

  an<Translation> Query(const string& input, const Segment& segment) override;

 private:
  struct Entry {
    std::string text;
    long long weight = 0;
    // 0 = the user's own imported words, 1 = a downloaded word pack.
    uint8_t source = 0;
  };

  struct PackFile {
    std::string name;
    long long size = 0;
    long long mtime = 0;
    bool operator==(const PackFile& other) const;
  };

  void Refresh();
  bool RefreshImported();
  bool RefreshPacks();
  void RebuildMerged();
  static bool FingerprintPacks(const std::string& directory,
                               std::vector<PackFile>* packs);

  std::string path_;
  std::string packs_dir_;
  std::string revision_;
  bool has_revision_ = false;
  bool packs_loaded_ = false;
  std::vector<PackFile> packs_;
  std::unordered_map<std::string, std::vector<Entry>> imported_words_;
  std::unordered_map<std::string, std::vector<Entry>> pack_words_;
  std::unordered_map<std::string, std::vector<Entry>> words_;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_TRANSLATORS_LOCAL_DICTIONARY_TRANSLATOR_H_
