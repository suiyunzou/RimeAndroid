// SPDX-License-Identifier: GPL-3.0-or-later
#include "core/pinyin_syllables.h"

#include <algorithm>
#include <array>
#include <cstring>
#include <unordered_map>
#include <unordered_set>
#include <utility>

namespace rime::liyu {

namespace {

constexpr size_t kMaxSyllable = 6;
constexpr size_t kMaxInput = 80;

// Standard full-pinyin spellings matching clean_pinyin_syllables.lua INVENTORY.
constexpr std::string_view kAllSyllables[] = {
    "a",      "ai",     "an",     "ang",    "ao",
    "ba",     "bai",    "ban",    "bang",   "bao",    "bei",    "ben",    "beng",   "bi",     "bian",   "biao",   "bie",    "bin",    "bing",   "bo",     "bu",
    "ca",     "cai",    "can",    "cang",   "cao",    "ce",     "cen",    "ceng",   "cha",    "chai",   "chan",   "chang",  "chao",   "che",    "chen",   "cheng",  "chi",    "chong",  "chou",   "chu",    "chua",   "chuai",  "chuan",  "chuang", "chui",   "chun",   "chuo",   "ci",     "cong",   "cou",    "cu",     "cuan",   "cui",    "cun",    "cuo",
    "da",     "dai",    "dan",    "dang",   "dao",    "de",     "dei",    "den",    "deng",   "di",     "dia",    "dian",   "diao",   "die",    "ding",   "diu",    "dong",   "dou",    "du",     "duan",   "dui",    "dun",    "duo",
    "e",      "ei",     "en",     "eng",    "er",
    "fa",     "fan",    "fang",   "fei",    "fen",    "feng",   "fiao",   "fo",     "fou",    "fu",
    "ga",     "gai",    "gan",    "gang",   "gao",    "ge",     "gei",    "gen",    "geng",   "gong",   "gou",    "gu",     "gua",    "guai",   "guan",   "guang",  "gui",    "gun",    "guo",
    "ha",     "hai",    "han",    "hang",   "hao",    "he",     "hei",    "hen",    "heng",   "hm",     "hng",    "hong",   "hou",    "hu",     "hua",    "huai",   "huan",   "huang",  "hui",    "hun",    "huo",
    "ji",     "jia",    "jian",   "jiang",  "jiao",   "jie",    "jin",    "jing",   "jiong",  "jiu",    "ju",     "juan",   "jue",    "jun",
    "ka",     "kai",    "kan",    "kang",   "kao",    "ke",     "kei",    "ken",    "keng",   "kong",   "kou",    "ku",     "kua",    "kuai",   "kuan",   "kuang",  "kui",    "kun",    "kuo",
    "la",     "lai",    "lan",    "lang",   "lao",    "le",     "lei",    "leng",   "li",     "lia",    "lian",   "liang",  "liao",   "lie",    "lin",    "ling",   "liu",    "lo",     "long",   "lou",    "lu",     "luan",   "lue",    "lun",    "luo",    "lv",     "lve",
    "m",      "ma",     "mai",    "man",    "mang",   "mao",    "me",     "mei",    "men",    "meng",   "mi",     "mian",   "miao",   "mie",    "min",    "ming",   "miu",    "mo",     "mou",    "mu",
    "n",      "na",     "nai",    "nan",    "nang",   "nao",    "ne",     "nei",    "nen",    "neng",   "ng",     "ni",     "nian",   "niang",  "niao",   "nie",    "nin",    "ning",   "niu",    "nong",   "nou",    "nu",     "nuan",   "nue",    "nuo",    "nv",     "nve",
    "o",      "ou",
    "pa",     "pai",    "pan",    "pang",   "pao",    "pei",    "pen",    "peng",   "pi",     "pian",   "piao",   "pie",    "pin",    "ping",   "po",     "pou",    "pu",
    "qi",     "qia",    "qian",   "qiang",  "qiao",   "qie",    "qin",    "qing",   "qiong",  "qiu",    "qu",     "quan",   "que",    "qun",
    "ran",    "rang",   "rao",    "re",     "ren",    "reng",   "ri",     "rong",   "rou",    "ru",     "rua",    "ruan",   "rui",    "run",    "ruo",
    "sa",     "sai",    "san",    "sang",   "sao",    "se",     "sen",    "seng",   "sha",    "shai",   "shan",   "shang",  "shao",   "she",    "shei",   "shen",   "sheng",  "shi",    "shou",   "shu",    "shua",   "shuai",  "shuan",  "shuang", "shui",   "shun",   "shuo",   "si",     "song",   "sou",    "su",     "suan",   "sui",    "sun",    "suo",
    "ta",     "tai",    "tan",    "tang",   "tao",    "te",     "tei",    "teng",   "ti",     "tian",   "tiao",   "tie",    "ting",   "tong",   "tou",    "tu",     "tuan",   "tui",    "tun",    "tuo",
    "wa",     "wai",    "wan",    "wang",   "wei",    "wen",    "weng",   "wo",     "wu",
    "xi",     "xia",    "xian",   "xiang",  "xiao",   "xie",    "xin",    "xing",   "xiong",  "xiu",    "xu",     "xuan",   "xue",    "xun",
    "ya",     "yan",    "yang",   "yao",    "ye",     "yi",     "yin",    "ying",   "yo",     "yong",   "you",    "yu",     "yuan",   "yue",    "yun",
    "za",     "zai",    "zan",    "zang",   "zao",    "ze",     "zei",    "zen",    "zeng",   "zha",    "zhai",   "zhan",   "zhang",  "zhao",   "zhe",    "zhei",   "zhen",   "zheng",  "zhi",    "zhong",  "zhou",   "zhu",    "zhua",   "zhuai",  "zhuan",  "zhuang", "zhui",   "zhun",   "zhuo",   "zi",     "zong",   "zou",    "zu",     "zuan",   "zui",    "zun",    "zuo",
};

constexpr bool IsStandaloneConst(std::string_view value) {
  return value == "m" || value == "n" || value == "ng" || value == "hm" ||
         value == "hng";
}

struct TrieNode {
  int16_t next[26];
  bool is_syllable = false;
  bool is_standalone = false;
  bool is_regular_prefix = false;
};

struct KeyCoord {
  double x = 0.0;
  double y = 0.0;
};

struct SyllableTables {
  std::vector<TrieNode> trie;
  std::array<std::vector<std::string_view>, kMaxSyllable + 1> by_length;
  std::unordered_map<std::string, std::vector<std::string_view>> longer;
  KeyCoord keys[26];
  double distance_matrix[26][26];
  bool neighbor_matrix[26][26];
  std::array<std::string, 26> neighbors_of;

  SyllableTables() {
    TrieNode root{};
    std::fill(std::begin(root.next), std::end(root.next), int16_t{-1});
    trie.reserve(512);
    trie.push_back(root);

    for (std::string_view syl : kAllSyllables) {
      bool standalone = IsStandaloneConst(syl);
      int node = 0;
      for (size_t i = 0; i < syl.size(); ++i) {
        int c = syl[i] - 'a';
        if (trie[node].next[c] < 0) {
          TrieNode fresh{};
          std::fill(std::begin(fresh.next), std::end(fresh.next), int16_t{-1});
          trie[node].next[c] = static_cast<int16_t>(trie.size());
          trie.push_back(fresh);
        }
        node = trie[node].next[c];
        if (!standalone && i + 1 < syl.size()) {
          trie[node].is_regular_prefix = true;
        }
      }
      trie[node].is_syllable = true;
      trie[node].is_standalone = standalone;

      if (!standalone) {
        by_length[syl.size()].push_back(syl);
        for (size_t i = 0; i < syl.size(); ++i) {
          std::string missing;
          missing.reserve(syl.size() - 1);
          missing.append(syl.substr(0, i));
          missing.append(syl.substr(i + 1));
          auto& bucket = longer[missing];
          if (bucket.empty() || bucket.back() != syl) {
            bucket.push_back(syl);
          }
        }
      }
    }

    constexpr std::string_view kKeyRows[3] = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    constexpr double kKeyOffsets[3] = {0.0, 0.25, 0.75};
    for (int row = 0; row < 3; ++row) {
      for (size_t col = 0; col < kKeyRows[row].size(); ++col) {
        int idx = kKeyRows[row][col] - 'a';
        // Matches Lua 1-based row/index: { index + KEY_OFFSETS[row], row }.
        keys[idx] = KeyCoord{static_cast<double>(col + 1) + kKeyOffsets[row],
                             static_cast<double>(row + 1)};
      }
    }
    for (int i = 0; i < 26; ++i) {
      for (int j = 0; j < 26; ++j) {
        double dx = keys[i].x - keys[j].x;
        double dy = keys[i].y - keys[j].y;
        double dist = dx * dx + dy * dy;
        distance_matrix[i][j] = dist;
        bool is_nb = (i != j) && (dist <= 2.5625);
        neighbor_matrix[i][j] = is_nb;
        if (is_nb) {
          neighbors_of[i].push_back(static_cast<char>('a' + j));
        }
      }
    }
  }

  int LookupNode(std::string_view value) const {
    if (value.empty() || value.size() > kMaxSyllable) return -1;
    int node = 0;
    for (char ch : value) {
      if (ch < 'a' || ch > 'z') return -1;
      int next = trie[node].next[ch - 'a'];
      if (next < 0) return -1;
      node = next;
    }
    return node;
  }
};

const SyllableTables& Tables() {
  static const SyllableTables kTables;
  return kTables;
}

inline void PutMin(int8_t& slot, int8_t value) {
  if (slot < 0 || value < slot) {
    slot = value;
  }
}

inline void PutMinScore(std::unordered_map<std::string, double>& guesses,
                        std::string&& key,
                        double score) {
  auto it = guesses.find(key);
  if (it == guesses.end()) {
    guesses.emplace(std::move(key), score);
  } else if (score < it->second) {
    it->second = score;
  }
}

bool Backtrace(std::string_view input,
               const int8_t prefix[81],
               size_t size,
               std::vector<size_t>* out_vertices) {
  std::vector<size_t> rev;
  rev.reserve(static_cast<size_t>(prefix[size]) + 1);
  rev.push_back(size);
  size_t stop = size;
  while (stop > 0) {
    // Lua: first starts at stop (1-based), loops while first > 1 and condition fails.
    // In 0-based [first_idx, stop): first_idx starts at stop - 1, decrements while first_idx > 0.
    size_t first_idx = stop - 1;
    while (first_idx > 0 &&
           (prefix[first_idx] < 0 || prefix[stop] != prefix[first_idx] + 1 ||
            !PinyinSyllables::WordEdge(input, first_idx, stop))) {
      --first_idx;
    }
    if (prefix[first_idx] < 0 || prefix[stop] != prefix[first_idx] + 1 ||
        !PinyinSyllables::WordEdge(input, first_idx, stop)) {
      return false;
    }
    rev.push_back(first_idx);
    stop = first_idx;
  }
  out_vertices->assign(rev.rbegin(), rev.rend());
  return true;
}

void SuffixCosts(std::string_view input, int8_t suffix[82]) {
  const size_t size = input.size();
  std::fill(suffix, suffix + size + 1, int8_t{-1});
  suffix[size] = 0;
  for (size_t last = size; last >= 1; --last) {
    const int8_t count = suffix[last];
    if (count < 0) continue;
    if (input[last - 1] == '\'') {
      suffix[last - 1] = count;
    } else {
      const size_t min_first =
          (last >= kMaxSyllable) ? (last - kMaxSyllable) : 0;
      for (size_t first = last; first-- > min_first;) {
        if (PinyinSyllables::WordEdge(input, first, last)) {
          PutMin(suffix[first], static_cast<int8_t>(count + 1));
        }
      }
    }
  }
}

template <typename OfferFn>
void Substitutions(std::string_view fragment, int limit, OfferFn&& offer) {
  if (fragment.size() > kMaxSyllable) return;
  const auto& tables = Tables();
  for (std::string_view spelling : tables.by_length[fragment.size()]) {
    int changes = 0;
    double distance = 0.0;
    bool nearby = true;
    for (size_t i = 0; i < fragment.size(); ++i) {
      char before = fragment[i];
      char after = spelling[i];
      if (before != after) {
        ++changes;
        double step = PinyinSyllables::KeyDistance(before, after);
        if (changes > limit || step > 8.0) {
          nearby = false;
          break;
        }
        distance += step;
        if (i == 0) {
          distance += 1.5;
        }
      }
    }
    if (nearby && changes > 0 && (changes == 1 || distance <= 7.0)) {
      offer(spelling, 0.85 * static_cast<double>(changes) + 0.13 * distance);
    }
  }
}

template <typename OfferFn>
void Repairs(std::string_view fragment, OfferFn&& offer) {
  const auto& tables = Tables();
  char buf[kMaxSyllable + 2];
  if (fragment.size() >= 2 && fragment.size() <= kMaxSyllable + 1) {
    for (size_t i = 0; i + 1 < fragment.size(); ++i) {
      char first = fragment[i];
      char second = fragment[i + 1];
      if (first == second) {
        // Delete one of the duplicate adjacent letters.
        std::memcpy(buf, fragment.data(), i + 1);
        size_t tail_len = fragment.size() - (i + 2);
        if (tail_len > 0) {
          std::memcpy(buf + i + 1, fragment.data() + i + 2, tail_len);
        }
        std::string_view spelling(buf, fragment.size() - 1);
        if (PinyinSyllables::IsRegularSyllable(spelling)) {
          offer(spelling, 0.65);
        }
      } else {
        std::memcpy(buf, fragment.data(), fragment.size());
        buf[i] = second;
        buf[i + 1] = first;
        std::string_view spelling(buf, fragment.size());
        if (PinyinSyllables::IsRegularSyllable(spelling)) {
          offer(spelling, 0.7);
        }
      }
    }
  }

  std::string frag_key(fragment);
  auto it = tables.longer.find(frag_key);
  if (it != tables.longer.end()) {
    for (std::string_view spelling : it->second) {
      offer(spelling, 1.15);
    }
  }

  Substitutions(fragment, 2, offer);
}

// ---------------------------------------------------------------------------
// Syllable lattice for whole-string repair
// ---------------------------------------------------------------------------
// A pinyin typo is a syllable that is not a syllable, so the repair is a graph
// problem over syllable boundaries rather than a character enumeration: every
// span of the input is an edge to every legal syllable priced within budget, and
// a shortest path from 0 to input.size() is the cheapest complete re-spelling.
// The cost scale is the one `EditDistanceCorrector::RestrictedDistance` uses -
// substitution 0 / 1 / 4 by key distance, insert, delete and transpose 2 each -
// so one unit means one plausible key slip and two units mean one dropped or
// extra letter.
constexpr int kRepairSubstNear = 1;
constexpr int kRepairSubstFar = 4;
constexpr int kRepairIndel = 2;
constexpr int kRepairTranspose = 2;
constexpr int kRepairBudget = 5;
// Cheapest few syllables kept per (position, span). Every deviation is priced by
// the best alternative at its span, so a deeper tail never changes an answer.
// Four, not three: the options at one slot are ordered alphabetically inside the
// same cost, so the key that was actually mistyped is often the fourth - `bi` has
// `bo`/`bu`/`mi` ahead of `ni`, and `nihaoma` was unreachable for `bihaoma`
// because of it.
constexpr size_t kSlotOptions = 4;
// The memo behind `repairs_for` is keyed by the fragment text alone, so it cannot
// hold anything position-dependent and it is shared by calls with and without
// touch evidence.  It therefore keeps a wider prefix; a call without evidence
// cuts that prefix back to `kSlotOptions` under the same comparator, which is the
// same list (a sorted 8-prefix truncated to 4 equals a sorted 4-prefix).  Only a
// call with evidence may reorder inside one cost band and pick a different four.
constexpr size_t kSlotOptionsWide = 8;
// A span can only be longer than the longest syllable by the letters the budget
// lets the user have typed for nothing, and shorter the same way.
constexpr size_t kRepairSpan = kMaxSyllable + (kRepairBudget / kRepairIndel);
constexpr int kRepairOver = kRepairBudget + 1;

int RepairSubstCost(char typed, char intended) {
  if (typed == intended) {
    return 0;
  }
  return PinyinSyllables::KeyDistance(typed, intended) <= 2.5625
             ? kRepairSubstNear
             : kRepairSubstFar;
}

// Cost of turning one typed fragment into one syllable, with the row-wise early
// exit the distance implementations in this tree share: once no cell of a row
// is within budget the alignment cannot recover.
int RepairSpanCost(std::string_view typed, std::string_view intended) {
  const size_t n = typed.size();
  const size_t m = intended.size();
  if (n > kRepairSpan || m > kMaxSyllable) {
    return kRepairOver;
  }
  int distance[kRepairSpan + 1][kMaxSyllable + 1] = {};
  for (size_t i = 0; i <= n; ++i) {
    distance[i][0] = static_cast<int>(i) * kRepairIndel;
  }
  for (size_t j = 0; j <= m; ++j) {
    distance[0][j] = static_cast<int>(j) * kRepairIndel;
  }
  for (size_t i = 1; i <= n; ++i) {
    int row_min = kRepairOver + kRepairBudget;
    for (size_t j = 1; j <= m; ++j) {
      int best = std::min(distance[i - 1][j] + kRepairIndel,
                          distance[i][j - 1] + kRepairIndel);
      best = std::min(best, distance[i - 1][j - 1] +
                                RepairSubstCost(typed[i - 1], intended[j - 1]));
      if (i > 1 && j > 1 && typed[i - 2] == intended[j - 1] &&
          typed[i - 1] == intended[j - 2]) {
        best = std::min(best, distance[i - 2][j - 2] + kRepairTranspose);
      }
      distance[i][j] = best;
      row_min = std::min(row_min, best);
    }
    if (row_min > kRepairBudget) {
      return kRepairOver;
    }
  }
  return distance[n][m];
}

}  // namespace

bool PinyinSyllables::IsSyllable(std::string_view value) {  const auto& tables = Tables();
  int node = tables.LookupNode(value);
  return node >= 0 && tables.trie[node].is_syllable;
}

bool PinyinSyllables::IsStandalone(std::string_view value) {
  return IsStandaloneConst(value);
}

bool PinyinSyllables::IsRegularSyllable(std::string_view value) {
  const auto& tables = Tables();
  int node = tables.LookupNode(value);
  return node >= 0 && tables.trie[node].is_syllable && !tables.trie[node].is_standalone;
}

bool PinyinSyllables::IsKeyboardNeighbor(char from, char to) {
  if (from < 'a' || from > 'z' || to < 'a' || to > 'z') return false;
  return Tables().neighbor_matrix[from - 'a'][to - 'a'];
}

double PinyinSyllables::KeyDistance(char a, char b) {
  if (a < 'a' || a > 'z' || b < 'a' || b > 'z') return 1e9;
  return Tables().distance_matrix[a - 'a'][b - 'a'];
}

bool PinyinSyllables::IsLocalReading(std::string_view typed,
                                     std::string_view reading) {
  const size_t n = typed.size();
  const size_t m = reading.size();
  if (n == 0 || m == 0 || n > kMaxInput || m > kMaxInput) {
    return false;
  }
  for (char ch : typed) {
    if (ch < 'a' || ch > 'z') return false;
  }
  for (char ch : reading) {
    if (ch < 'a' || ch > 'z') return false;
  }
  if (typed == reading) {
    return true;
  }
  // A typist who produced the same number of letters either hit the wrong key or
  // swapped two of them; they did not also drop one and add one.  Allowing an
  // indel pair here would let a delete+insert stand in for a far substitution
  // (cost 2+2 = 4, exactly the far price), which is the whole point of the rule.
  const bool same_length = (n == m);
  const int indel = same_length ? kRepairOver : kRepairIndel;

  // Three rolling rows: the transposition step reads the row before last.
  int before_last[kMaxInput + 1];
  int last[kMaxInput + 1];
  int row[kMaxInput + 1];
  for (size_t j = 0; j <= m; ++j) {
    before_last[j] = kRepairOver;
    last[j] = static_cast<int>(j) * indel;
  }

  // Cheapest cell of the previous row.  Row 0's cheapest cell is the empty prefix.
  int last_row_min = 0;

  for (size_t i = 1; i <= n; ++i) {
    row[0] = static_cast<int>(i) * indel;
    int row_min = row[0];
    for (size_t j = 1; j <= m; ++j) {
      int best = std::min(last[j], row[j - 1]) + indel;
      const char left = typed[i - 1];
      const char right = reading[j - 1];
      if (left == right) {
        best = std::min(best, last[j - 1]);
      } else if (IsKeyboardNeighbor(left, right)) {
        best = std::min(best, last[j - 1] + kRepairSubstNear);
      }
      if (i > 1 && j > 1 && typed[i - 2] == right && left == reading[j - 2]) {
        best = std::min(best, before_last[j - 2] + kRepairTranspose);
      }
      row[j] = best;
      if (best < row_min) {
        row_min = best;
      }
    }
    // The transposition step reaches back two rows, so one over-budget row alone
    // proves nothing: a later row could still be fed from the row before it.  Two
    // consecutive over-budget rows do prove it, because every remaining step adds
    // a non-negative cost and can only move forward.
    if (row_min > kRepairBudget && last_row_min > kRepairBudget) {
      return false;
    }
    last_row_min = row_min;
    for (size_t j = 0; j <= m; ++j) {
      before_last[j] = last[j];
      last[j] = row[j];
    }
  }
  return last[m] <= kRepairBudget;
}

std::string_view PinyinSyllables::NeighborsOf(char ch) {
  if (ch < 'a' || ch > 'z') return {};
  return Tables().neighbors_of[ch - 'a'];
}

bool PinyinSyllables::WordEdge(std::string_view input,
                               size_t first_zero_based,
                               size_t last_exclusive) {
  if (first_zero_based >= last_exclusive || last_exclusive > input.size()) {
    return false;
  }
  const size_t len = last_exclusive - first_zero_based;
  if (len > kMaxSyllable) return false;
  const auto& tables = Tables();
  int node = tables.LookupNode(input.substr(first_zero_based, len));
  if (node < 0 || !tables.trie[node].is_syllable) return false;
  if (!tables.trie[node].is_standalone) return true;
  bool left_ok = (first_zero_based == 0 || input[first_zero_based - 1] == '\'');
  bool right_ok = (last_exclusive == input.size() || input[last_exclusive] == '\'');
  return left_ok && right_ok;
}

SyllableAnalysis PinyinSyllables::Analyze(std::string_view input) {
  SyllableAnalysis out;
  std::fill(std::begin(out.prefix), std::end(out.prefix), int8_t{-1});
  if (input.empty() || input.size() > kMaxInput) {
    return out;
  }
  if (input.front() == '\'') {
    return out;
  }
  bool has_letter = false;
  for (size_t i = 0; i < input.size(); ++i) {
    char c = input[i];
    if (c >= 'a' && c <= 'z') {
      has_letter = true;
    } else if (c == '\'') {
      if (i > 0 && input[i - 1] == '\'') {
        return out;
      }
    } else {
      return out;
    }
  }
  if (!has_letter) {
    return out;
  }

  const size_t size = input.size();
  out.valid = true;
  out.input_len = size;
  out.prefix[0] = 0;

  for (size_t first = 0; first < size; ++first) {
    const int8_t count = out.prefix[first];
    if (count < 0) continue;
    if (input[first] == '\'') {
      out.prefix[first + 1] = count;
    } else {
      const size_t max_last = std::min(size, first + kMaxSyllable);
      for (size_t last = first + 1; last <= max_last; ++last) {
        if (WordEdge(input, first, last)) {
          PutMin(out.prefix[last], static_cast<int8_t>(count + 1));
        }
      }
    }
  }

  if (out.prefix[size] >= 0) {
    out.has_invalid_span = false;
    out.complete = true;
    out.incomplete_tail = false;
    if (!Backtrace(input, out.prefix, size, &out.vertices)) {
      out.vertices.clear();
    }
    return out;
  }

  const auto& tables = Tables();
  // Lua: for first = math.max(1, size - MAX_SYLLABLE + 2), size do
  // 0-based: start_first = size >= kMaxSyllable - 1 ? size - (kMaxSyllable - 1) : 0
  const size_t start_first =
      (size >= kMaxSyllable - 1) ? (size - (kMaxSyllable - 1)) : 0;
  for (size_t first = start_first; first < size; ++first) {
    if (out.prefix[first] >= 0) {
      int node = tables.LookupNode(input.substr(first));
      if (node >= 0 && tables.trie[node].is_regular_prefix) {
        out.has_invalid_span = true;
        out.complete = false;
        out.incomplete_tail = true;
        return out;
      }
    }
  }

  out.has_invalid_span = true;
  out.complete = false;
  out.incomplete_tail = false;
  return out;
}

bool PinyinSyllables::HasInvalidSpan(std::string_view input) {
  SyllableAnalysis analysis = Analyze(input);
  return analysis.valid && analysis.has_invalid_span;
}

std::vector<std::string> PinyinSyllables::Probes(std::string_view input,
                                                 const SyllableAnalysis& analysis,
                                                 size_t max_count,
                                                 bool allow_legal_variant) {
  if (!analysis.valid || (analysis.complete && !allow_legal_variant) ||
      max_count == 0 || input.size() != analysis.input_len ||
      input.size() > kMaxInput) {
    return {};
  }

  const size_t size = input.size();
  int8_t suffix[82];
  SuffixCosts(input, suffix);
  std::unordered_map<std::string, double> guesses;

  for (size_t first = 0; first < size; ++first) {
    const int8_t before = analysis.prefix[first];
    if (before < 0) continue;
    // Lua: for last = first, math.min(size, first + MAX_SYLLABLE) do
    // Note: in Lua inclusive [first, first + MAX_SYLLABLE] has max length MAX_SYLLABLE + 1 = 7!
    const size_t max_last = std::min(size, first + kMaxSyllable + 1);
    for (size_t last = first + 1; last <= max_last; ++last) {
      if (input[last - 1] == '\'') break;
      const int8_t after = suffix[last];
      if (after < 0) continue;
      std::string_view fragment = input.substr(first, last - first);
      const bool frag_has_v = (fragment.find('v') != std::string_view::npos);
      auto offer = [&](std::string_view spelling, double cost) {
        std::string candidate;
        candidate.reserve(first + spelling.size() + (size - last));
        candidate.append(input.substr(0, first));
        candidate.append(spelling);
        candidate.append(input.substr(last));
        double score = cost + static_cast<double>(before) +
                       static_cast<double>(after) +
                       (spelling.size() == 1 ? 0.75 : 0.0);
        if (spelling.find('v') != std::string_view::npos && !frag_has_v) {
          score += 0.3;
        }
        PutMinScore(guesses, std::move(candidate), score);
      };
      if (analysis.complete) {
        if (WordEdge(input, first, last)) {
          Substitutions(fragment, 1, offer);
        }
      } else {
        Repairs(fragment, offer);
      }
    }
  }

  std::vector<SyllableProbe> ordered;
  ordered.reserve(guesses.size());
  for (auto& kv : guesses) {
    ordered.push_back(SyllableProbe{std::move(kv.first), kv.second});
  }
  std::sort(ordered.begin(), ordered.end(),
            [](const SyllableProbe& a, const SyllableProbe& b) {
              if (a.score != b.score) return a.score < b.score;
              return a.spelling < b.spelling;
            });

  const size_t count = std::min(ordered.size(), max_count);
  std::vector<std::string> result;
  result.reserve(count);
  for (size_t i = 0; i < count; ++i) {
    result.push_back(std::move(ordered[i].spelling));
  }
  return result;
}

std::vector<RepairVariant> PinyinSyllables::RepairVariants(
    std::string_view input,
    size_t max_count,
    const std::vector<TouchLetterCost>& evidence) {
  std::vector<RepairVariant> variants;
  if (input.empty() || input.size() > kMaxInput || max_count == 0) {
    return variants;
  }
  for (char ch : input) {
    if (ch < 'a' || ch > 'z') {
      return variants;  // delimiters and digits are not repairable here
    }
  }

  const size_t size = input.size();
  const auto& tables = Tables();

  // Touch evidence, reduced to what the ranking needs.  Entries that do not
  // describe this exact input are dropped here as well: the processor already
  // validates them, but stale evidence must never credit the wrong letter.  The
  // total is capped at one substitution point so a pile of evidence cannot
  // outweigh a geometric decision.
  int touch_total = 0;
  for (const TouchLetterCost& item : evidence) {
    if (item.cost <= 0 || item.cost > kTouchCostCap) {
      continue;
    }
    if (item.index >= size || input[item.index] != item.typed ||
        item.typed == item.alternate) {
      continue;
    }
    touch_total += item.cost;
  }
  touch_total = std::min(touch_total, kTouchCostCap);
  const bool touched = touch_total > 0;

  // One slot per (position, span), holding the cheapest few syllables for it. A
  // deviation is priced by the best alternative at its span, so a fourth
  // cheapest syllable of the same length never changes an answer.
  struct Option {
    int cost = 0;
    std::string_view syllable;
  };
  // One fragment's cheapest syllables.  Pure in the fragment text: the tables it
  // reads are static, and the `string_view`s it stores point into them.
  struct FragmentRepairs {
    bool broken = true;  // the typed fragment is not itself a regular syllable
    std::vector<Option> options;
  };
  struct Slot {
    size_t from = 0;
    size_t span = 0;
    bool broken = true;
    std::vector<Option> options;
  };

  const auto cheaper = [](const Option& left, const Option& right) {
    if (left.cost != right.cost) {
      return left.cost < right.cost;
    }
    return left.syllable < right.syllable;
  };

  // How much of the touch evidence a syllable earns at one slot.  Only an
  // equal-length substitution can earn anything: an insertion, a deletion or a
  // transposition rewrites letters the evidence never described, so it gets no
  // credit and is pushed back by the full total instead of the remainder.
  const auto credit_of = [&](size_t from, size_t span, std::string_view syllable) {
    if (!touched || span != syllable.size()) {
      return 0;
    }
    int credit = 0;
    for (const TouchLetterCost& item : evidence) {
      if (item.cost <= 0 || item.cost > kTouchCostCap) {
        continue;
      }
      if (item.index < from || item.index >= from + span) {
        continue;
      }
      if (input[item.index] != item.typed ||
          syllable[item.index - from] != item.alternate) {
        continue;
      }
      credit += item.cost;
    }
    return credit;
  };
  // Sum, not product and not minimum.  A product would erase every unmodified
  // edge (cost 0), and a minimum would let the touch layer price a 4-point far
  // substitution as 1 point, which is the S2 failure mode all over again.
  const auto penalty_of = [&](int credit) {
    return std::max(0, touch_total - credit);
  };

  // A keystroke rewrites the whole input, and the typing appends one key at a
  // time, so the fragment at (position, span) is the same string for every
  // keystroke whose length still covers it.  Without this memo each of those
  // fragments re-scans every syllable of every admissible length, which is the
  // dominant cost of this function (~O(positions x spans x syllables)).
  static thread_local std::unordered_map<std::string, FragmentRepairs> cache;
  if (cache.size() > 4096) {
    cache.clear();
  }
  const auto repairs_for = [&](std::string_view fragment) -> const FragmentRepairs& {
    std::string key(fragment);
    auto it = cache.find(key);
    if (it != cache.end()) {
      return it->second;
    }
    FragmentRepairs entry;
    entry.broken = !IsRegularSyllable(fragment);
    const size_t span = fragment.size();
    for (size_t length = 1; length <= kMaxSyllable; ++length) {
      const int delta = static_cast<int>(span) - static_cast<int>(length);
      if ((delta < 0 ? -delta : delta) * kRepairIndel > kRepairBudget) {
        continue;
      }
      for (std::string_view spelling : tables.by_length[length]) {
        const int cost = RepairSpanCost(fragment, spelling);
        if (cost <= kRepairBudget) {
          entry.options.push_back(Option{cost, spelling});
        }
      }
    }
    if (!entry.options.empty()) {
      const size_t keep = std::min(entry.options.size(), kSlotOptionsWide);
      std::partial_sort(entry.options.begin(), entry.options.begin() + keep,
                        entry.options.end(), cheaper);
      entry.options.resize(keep);
    }
    return cache.emplace(std::move(key), std::move(entry)).first->second;
  };

  std::vector<Slot> slots;
  slots.reserve(size * kRepairSpan);
  for (size_t from = 0; from < size; ++from) {
    const size_t max_span = std::min(size - from, kRepairSpan);
    for (size_t span = 1; span <= max_span; ++span) {
      const FragmentRepairs& repairs = repairs_for(input.substr(from, span));
      if (repairs.options.empty()) {
        continue;
      }
      Slot slot;
      slot.from = from;
      slot.span = span;
      slot.broken = repairs.broken;
      slot.options = repairs.options;
      if (!touched) {
        // Shipped path, unchanged: the memo's sorted wide prefix cut back to
        // kSlotOptions is exactly the list kSlotOptions used to keep.
        if (slot.options.size() > kSlotOptions) {
          slot.options.resize(kSlotOptions);
        }
      } else {
        // Cost stays the primary key, so evidence never moves a syllable across
        // cost bands; it only decides which of the equally-priced ones this slot
        // keeps, and `front()` is what the prefix/suffix splice uses.
        std::sort(slot.options.begin(), slot.options.end(),
                  [&](const Option& left, const Option& right) {
                    if (left.cost != right.cost) {
                      return left.cost < right.cost;
                    }
                    const int left_penalty =
                        penalty_of(credit_of(from, span, left.syllable));
                    const int right_penalty =
                        penalty_of(credit_of(from, span, right.syllable));
                    if (left_penalty != right_penalty) {
                      return left_penalty < right_penalty;
                    }
                    return left.syllable < right.syllable;
                  });
        if (slot.options.size() > kSlotOptions) {
          slot.options.resize(kSlotOptions);
        }
      }
      slots.push_back(std::move(slot));
    }
  }

  // Forward pass: cheapest path from 0 to every position.
  std::vector<int> forward(size + 1, -1);
  std::vector<int> forward_slot(size + 1, -1);
  forward[0] = 0;
  for (size_t index = 0; index < slots.size(); ++index) {
    const Slot& slot = slots[index];
    const size_t from = slot.from;
    if (forward[from] < 0) {
      continue;
    }
    const size_t to = from + slot.span;
    const int total = forward[from] + slot.options.front().cost;
    if (forward[to] < 0 || total < forward[to]) {
      forward[to] = total;
      forward_slot[to] = static_cast<int>(index);
    }
  }
  if (forward[size] < 0) {
    return variants;  // no re-spelling fits the budget
  }

  // Abbreviation guard. A bare initial that the cheapest path had to complete
  // into a syllable ("f" for "fa") means the user left letters out on purpose:
  // that is a 简拼 spelling, not a slipped key, and repairing it would replace the
  // abbreviation reading with a full-pinyin guess. A key slip never needs that
  // shape - it re-cuts the string instead (wo|a|ni read as wo|ai|ni).
  for (size_t position = size; position > 0;) {
    const int slot_index = forward_slot[position];
    if (slot_index < 0) {
      break;
    }
    const Slot& slot = slots[static_cast<size_t>(slot_index)];
    if (slot.span == 1 && slot.options.front().cost > 0 &&
        slot.options.front().syllable.size() > 1) {
      return variants;
    }
    position = slot.from;
  }

  // Backward pass: cheapest path from every position to the end.
  std::vector<int> backward(size + 1, -1);  std::vector<int> backward_slot(size + 1, -1);
  backward[size] = 0;
  for (size_t index = slots.size(); index-- > 0;) {
    const Slot& slot = slots[index];
    const size_t to = slot.from + slot.span;
    if (backward[to] < 0) {
      continue;
    }
    const int total = slot.options.front().cost + backward[to];
    if (backward[slot.from] < 0 || total < backward[slot.from]) {
      backward[slot.from] = total;
      backward_slot[slot.from] = static_cast<int>(index);
    }
  }

  // The cheapest spelling of every prefix and every suffix, so one deviation can
  // be spliced between the best of both halves.
  std::vector<std::string> prefix_text(size + 1);
  std::vector<size_t> cheapest_span(size + 1, 0);
  for (size_t position = 1; position <= size; ++position) {
    if (forward_slot[position] < 0) {
      continue;
    }
    const Slot& slot = slots[static_cast<size_t>(forward_slot[position])];
    if (forward[slot.from] < 0) {
      continue;
    }
    const Option& option = slot.options.front();
    cheapest_span[slot.from] = slot.span;
    prefix_text[position] = prefix_text[slot.from];
    prefix_text[position].append(option.syllable.data(), option.syllable.size());
  }
  std::vector<std::string> suffix_text(size + 1);
  for (size_t position = size; position-- > 0;) {
    if (backward[position] < 0 || backward_slot[position] < 0) {
      continue;
    }
    const Slot& slot = slots[static_cast<size_t>(backward_slot[position])];
    const Option& option = slot.options.front();
    suffix_text[position].assign(option.syllable.data(), option.syllable.size());
    suffix_text[position].append(suffix_text[position + slot.span]);
  }

  const std::string literal(input);
  std::unordered_set<std::string> seen;
  auto offer = [&](std::string spelling, int cost) {
    if (cost <= 0 || spelling.empty() || spelling == literal) {
      return;
    }
    if (!seen.insert(spelling).second) {
      return;
    }
    variants.push_back(RepairVariant{std::move(spelling), cost});
  };

  // 1. The whole re-spelling: an input with several independent slips needs them
  //    all at once (their costs add up, so this *is* the cheapest path), and only
  //    the language model can tell that reading from a single-place guess.
  offer(prefix_text[size], forward[size]);

  // 2. One-edge deviations, cheapest total first. This is what fixes an input
  //    that already parses: its cheapest path costs 0, so the repair only exists
  //    as "same string, one syllable spelled differently".
  struct Deviation {
    int total = 0;
    int penalty = 0;
    bool broken = false;
    bool recut = false;
    size_t from = 0;
    std::string spelling;
  };
  std::vector<Deviation> deviations;
  for (const Slot& slot : slots) {
    const size_t from = slot.from;
    const size_t to = from + slot.span;
    if (forward[from] < 0 || backward[to] < 0) {
      continue;
    }
    for (const Option& option : slot.options) {
      if (option.cost <= 0) {
        continue;
      }
      const int total = forward[from] + option.cost + backward[to];
      if (total > kRepairBudget) {
        continue;
      }
      std::string spelling = prefix_text[from];
      spelling.append(option.syllable.data(), option.syllable.size());
      spelling.append(suffix_text[to]);
      deviations.push_back(Deviation{total,
                                     penalty_of(credit_of(from, slot.span,
                                                          option.syllable)),
                                     slot.broken, cheapest_span[from] != slot.span,
                                     from, std::move(spelling)});
    }
  }
  std::stable_sort(deviations.begin(), deviations.end(),
                   [](const Deviation& left, const Deviation& right) {
                     if (left.total != right.total) {
                       return left.total < right.total;
                     }
                     // Same geometric cost: the variant the touch layer can
                     // credit comes first.  With no evidence every penalty is 0
                     // and this comparison is a no-op, which is what keeps the
                     // empty-evidence path identical to the shipped one.
                     if (left.penalty != right.penalty) {
                       return left.penalty < right.penalty;
                     }
                     // A fragment that is not a syllable is where the typed
                     // string is actually broken, so that repair is worth a query
                     // before an equally-priced guess about a fragment that was
                     // fine.
                     if (left.broken != right.broken) {
                       return left.broken;
                     }
                     // A repair that re-cuts the cheapest parse (its span differs
                     // from the segment the parse used there) is the shape of a
                     // slide that the parse smoothed over, e.g. wo|a|ni read as
                     // wo|ai|ni.
                     if (left.recut != right.recut) {
                       return left.recut;
                     }
                     // Typos cluster at the tail; later positions first.
                     if (left.from != right.from) {
                       return left.from > right.from;
                     }
                     return left.spelling < right.spelling;
                   });
  for (const Deviation& deviation : deviations) {
    if (variants.size() >= max_count) {
      break;
    }
    offer(deviation.spelling, deviation.total);
  }

  if (variants.size() > max_count) {
    variants.resize(max_count);
  }
  return variants;
}

}  // namespace rime::liyu
