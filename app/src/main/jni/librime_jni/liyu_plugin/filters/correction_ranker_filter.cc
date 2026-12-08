// SPDX-License-Identifier: GPL-3.0-or-later
#include "filters/correction_ranker_filter.h"

#include <algorithm>
#include <array>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <deque>
#include <optional>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include <rime/candidate.h>
#include <rime/commit_history.h>
#include <rime/common.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/gear/translator_commons.h>
#include <rime/translation.h>

#include "core/candidate_pool.h"
#include "core/linear_scorer.h"
#include "core/pinyin_normalizer.h"
#include "core/pinyin_syllables.h"
#include "core/ranker_model.h"

namespace rime::liyu {

namespace {

// 打分的权重表搬到 core/linear_scorer：这里只留「池子收集多少条候选」与
// 「重复文本如何折叠」两个策略常量，方便回归时单独切换。
constexpr size_t kMaxBuffered = 12;
constexpr int kMaxEditCost = 5;

// 折叠策略。kLastWins 是候选池的默认语义（后来者接管载荷、证据位取并集）；
// 换回 kFirstWins 就得到改造前「unordered_set 保留先到者」的行为，用于对拍。
constexpr FoldPolicy kFoldPolicy = FoldPolicy::kLastWins;

double Flag(bool value) {
  return value ? 1.0 : 0.0;
}

bool StartsWith(std::string_view text, std::string_view prefix) {
  return text.size() >= prefix.size() && text.substr(0, prefix.size()) == prefix;
}

bool EndsWith(std::string_view text, std::string_view suffix) {
  return text.size() >= suffix.size() &&
         text.substr(text.size() - suffix.size()) == suffix;
}

bool IsAllLowerAlphaOrApostrophe(std::string_view input) {
  if (input.empty()) {
    return false;
  }
  for (unsigned char ch : input) {
    if (!((ch >= 'a' && ch <= 'z') || ch == '\'')) {
      return false;
    }
  }
  return true;
}

bool IsAllAsciiAlpha(std::string_view text) {
  if (text.empty()) {
    return false;
  }
  for (unsigned char ch : text) {
    if (!((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z'))) {
      return false;
    }
  }
  return true;
}

std::string ToLowerAscii(std::string_view text) {
  std::string out;
  out.reserve(text.size());
  for (unsigned char ch : text) {
    if (ch >= 'A' && ch <= 'Z') {
      out.push_back(static_cast<char>(ch + ('a' - 'A')));
    } else {
      out.push_back(static_cast<char>(ch));
    }
  }
  return out;
}

std::string StripApostrophes(std::string_view input) {
  std::string out;
  out.reserve(input.size());
  for (char ch : input) {
    if (ch != '\'') {
      out.push_back(ch);
    }
  }
  return out;
}

bool IsNativeType(std::string_view type) {
  return type == "phrase" || type == "sentence" || type == "local_sentence" ||
         type == "user_phrase";
}

an<Candidate> GenuineOrSelf(const an<Candidate>& cand) {
  auto g = Candidate::GetGenuineCandidate(cand);
  return g ? g : cand;
}

bool IsUserPhrase(const an<Candidate>& cand, const an<Candidate>& source) {
  return cand->type() == "user_phrase" || source->type() == "user_phrase";
}

bool IsCorrectedType(const an<Candidate>& cand) {
  return cand->type() == "local_correction" ||
         cand->type() == "neighbor_correction";
}

std::string CanonicalSpelling(const an<Candidate>& cand,
                              const an<Candidate>& source) {
  std::string value = ExtractSpelling(cand->comment());
  if (!value.empty() || source == cand) {
    return value;
  }
  return ExtractSpelling(source->comment());
}

bool IsProtectedCandidate(const an<Candidate>& cand,
                          const an<Candidate>& source,
                          std::string_view raw) {
  const std::string& kind = cand->type();
  if (cand->start() != 0 || kind == "punct" || StartsWith(kind, "clean_") ||
      IsUserPhrase(cand, source)) {
    return true;
  }
  if (kind != "raw" && IsAllAsciiAlpha(cand->text()) &&
      ToLowerAscii(cand->text()) == raw) {
    return true;
  }
  return false;
}

bool HasFullCoverage(const an<Candidate>& cand, size_t input_len) {
  return cand->start() == 0 && cand->end() == input_len &&
         cand->type() != "completion";
}

bool IsStableFullFirst(const an<Candidate>& cand,
                       const an<Candidate>& source,
                       std::string_view raw,
                       size_t input_len) {
  if (!HasFullCoverage(cand, input_len) || IsCorrectedType(cand) ||
      !IsNativeType(source->type())) {
    return false;
  }
  if (cand->comment().empty() &&
      (source == cand || source->comment().empty())) {
    return true;
  }
  return CanonicalSpelling(cand, source) == raw;
}

struct EditFeatureResult {
  int distance = kMaxEditCost;
  double transpose = 0.0;
  double neighbor = 0.0;
};

EditFeatureResult ComputeEditFeatures(std::string_view raw,
                                      std::string_view spelling) {
  if (spelling.empty()) {
    return {kMaxEditCost, 0.0, 0.0};
  }
  size_t start = 0;
  size_t finish_raw = raw.size();
  size_t finish_spelling = spelling.size();
  while (start < finish_raw && start < finish_spelling &&
         raw[start] == spelling[start]) {
    ++start;
  }
  while (finish_raw > start && finish_spelling > start &&
         raw[finish_raw - 1] == spelling[finish_spelling - 1]) {
    --finish_raw;
    --finish_spelling;
  }
  std::string_view a = raw.substr(start, finish_raw - start);
  std::string_view b = spelling.substr(start, finish_spelling - start);
  if (a.empty() || b.empty()) {
    int dist = static_cast<int>(a.size() + b.size());
    return {std::min(dist, kMaxEditCost), 0.0, 0.0};
  }
  if (a.size() == 1 && b.size() == 1) {
    return {1, 0.0, Flag(PinyinSyllables::IsKeyboardNeighbor(a[0], b[0]))};
  }
  if (a.size() == 2 && b.size() == 2 && a[0] == b[1] && a[1] == b[0]) {
    return {1, 1.0, 0.0};
  }
  if (a.size() > 12 || b.size() > 12) {
    return {kMaxEditCost, 0.0, 0.0};
  }
  EditResult res = ComputeEditOperations(a, b);
  double transpose = 0.0;
  double neighbor = 0.0;
  if (res.valid) {
    for (const auto& op : res.operations) {
      if (op.kind == "transpose") {
        transpose = 1.0;
      }
      if (op.kind == "replace" && op.from.size() == 1 && op.to.size() == 1 &&
          PinyinSyllables::IsKeyboardNeighbor(op.from[0], op.to[0])) {
        neighbor = 1.0;
      }
    }
    return {std::min(res.distance, kMaxEditCost), transpose, neighbor};
  }
  return {kMaxEditCost, 0.0, 0.0};
}

std::vector<std::string> FuzzyForms(std::string_view syllable) {
  std::vector<std::string> forms;
  forms.reserve(4);
  forms.emplace_back(syllable);

  std::string_view onset;
  if (syllable.size() >= 2 && syllable[1] == 'h' &&
      (syllable[0] == 'z' || syllable[0] == 'c' || syllable[0] == 's')) {
    onset = syllable.substr(0, 2);
  } else if (!syllable.empty()) {
    onset = syllable.substr(0, 1);
  }

  std::string_view other_onset;
  if (onset == "zh") {
    other_onset = "z";
  } else if (onset == "z") {
    other_onset = "zh";
  } else if (onset == "ch") {
    other_onset = "c";
  } else if (onset == "c") {
    other_onset = "ch";
  } else if (onset == "sh") {
    other_onset = "s";
  } else if (onset == "s") {
    other_onset = "sh";
  } else if (onset == "n") {
    other_onset = "l";
  } else if (onset == "l") {
    other_onset = "n";
  }
  if (!other_onset.empty()) {
    std::string alt;
    alt.reserve(other_onset.size() + syllable.size() - onset.size());
    alt.append(other_onset);
    alt.append(syllable.substr(onset.size()));
    forms.push_back(std::move(alt));
  }

  std::string_view ending;
  std::string_view other_final;
  if (EndsWith(syllable, "uang")) {
    ending = "uang";
    other_final = "ung";
  } else if (EndsWith(syllable, "iang")) {
    ending = "iang";
    other_final = "ing";
  } else if (EndsWith(syllable, "ing")) {
    ending = "ing";
    other_final = "in";
  } else if (EndsWith(syllable, "eng")) {
    ending = "eng";
    other_final = "en";
  } else if (EndsWith(syllable, "in")) {
    ending = "in";
    other_final = "ing";
  } else if (EndsWith(syllable, "en")) {
    ending = "en";
    other_final = "eng";
  }

  if (!other_final.empty()) {
    size_t existing = forms.size();
    for (size_t i = 0; i < existing; ++i) {
      const std::string& form = forms[i];
      if (form.size() >= ending.size()) {
        std::string alt;
        alt.reserve(form.size() - ending.size() + other_final.size());
        alt.append(form.data(), form.size() - ending.size());
        alt.append(other_final);
        forms.push_back(std::move(alt));
      }
    }
  }
  return forms;
}

bool FuzzyMatch(std::string_view raw, std::string_view comment) {
  if (comment.empty()) {
    return false;
  }
  std::vector<bool> positions(raw.size() + 1, false);
  positions[0] = true;

  size_t pos = 0;
  const size_t n = comment.size();
  while (pos < n) {
    while (pos < n &&
           (std::isspace(static_cast<unsigned char>(comment[pos])) ||
            comment[pos] == '\'')) {
      ++pos;
    }
    if (pos >= n) {
      break;
    }
    size_t start = pos;
    while (pos < n &&
           !std::isspace(static_cast<unsigned char>(comment[pos])) &&
           comment[pos] != '\'') {
      ++pos;
    }
    std::string syllable = NormalizeSpelling(comment.substr(start, pos - start));
    if (syllable.empty() || syllable.size() > 6) {
      return false;
    }
    std::vector<std::string> forms = FuzzyForms(syllable);
    std::vector<bool> next_positions(raw.size() + 1, false);
    bool any_next = false;
    for (size_t p = 0; p <= raw.size(); ++p) {
      if (!positions[p]) {
        continue;
      }
      for (const auto& form : forms) {
        if (p + form.size() <= raw.size() &&
            raw.substr(p, form.size()) == form) {
          next_positions[p + form.size()] = true;
          any_next = true;
        }
      }
    }
    if (!any_next) {
      return false;
    }
    positions.swap(next_positions);
  }
  return positions[raw.size()];
}

std::optional<uint32_t> PreviousHanCodepoint(Context* ctx) {
  if (!ctx || !ctx->get_option("experimental_correction_context")) {
    return std::nullopt;
  }
  std::string text = ctx->commit_history().latest_text();
  if (text.empty()) {
    return std::nullopt;
  }
  uint32_t cp = 0;
  size_t byte_len = 0;
  if (!DecodeLastUtf8(text, &cp, &byte_len)) {
    return std::nullopt;
  }
  if (!IsHanCodepoint(cp)) {
    return std::nullopt;
  }
  return cp;
}

struct LanguageFeatureResult {
  double unigram = 0.0;
  double context = 0.0;
  double word_ratio = 0.0;
};

LanguageFeatureResult ComputeLanguageFeatures(
    std::string_view text,
    const an<Candidate>& source,
    std::optional<uint32_t> previous_cp) {
  size_t count = 0;
  double sum = 0.0;
  std::optional<uint32_t> first_cp;

  const double unknown = RankerModel::UnknownScore();
  std::string_view rem = text;
  while (!rem.empty()) {
    uint32_t cp = 0;
    size_t byte_len = 0;
    if (!DecodeFirstUtf8(rem, &cp, &byte_len) || byte_len == 0) {
      rem.remove_prefix(1);
      continue;
    }
    rem.remove_prefix(byte_len);
    if (IsHanCodepoint(cp)) {
      ++count;
      double u = unknown;
      if (!RankerModel::LookupUnigram(cp, &u)) {
        u = unknown;
      }
      sum += u;
      if (!first_cp.has_value()) {
        first_cp = cp;
      }
    }
  }
  if (count == 0) {
    return {0.0, 0.0, 0.0};
  }

  double unigram = 0.0;
  if (RankerModel::HasUnigrams()) {
    double avg = sum / static_cast<double>(count);
    unigram = std::clamp((avg + 24.0) / 24.0, 0.0, 1.0);
  }

  double context = 0.0;
  if (previous_cp.has_value() && first_cp.has_value()) {
    double conditional = 0.0;
    if (RankerModel::LookupBigram(*previous_cp, *first_cp, &conditional)) {
      double first_u = unknown;
      if (!RankerModel::LookupUnigram(*first_cp, &first_u)) {
        first_u = unknown;
      }
      context = std::clamp((conditional - first_u) / 10.0, -1.0, 1.0);
    }
  }

  size_t word_count = 1;
  if (source->type() == "sentence") {
    if (auto sentence = As<Sentence>(source)) {
      word_count = sentence->size();
    }
  }
  double word_ratio = std::max(
      0.0, 1.0 - static_cast<double>(word_count) / static_cast<double>(count));
  return {unigram, context, word_ratio};
}

// 候选不再有独立的 RankerRecord：文本、注释、分数与 8 字节元数据分别落在
// CandidatePool 的两条列里，候选句柄靠槽位的 payload 索引间接持有。这里只保留
// 「一次打分需要、但池子不解释」的中间量。
//
// 候选归属哪个桶，决定它有没有资格被挪到首位或第二位。判据刻意只看「覆盖是否
// 完整」与「是否带纠错证据」两件事：旧实现里手写的 exact_idx / best_idx 两段
// 下标搜索，本质上就是在找这两类，只是写成了两个循环加一串移动分支。分类落到
// 桶里以后，挑选变成一次桶内取最优。
Bucket ClassifyBucket(const an<Candidate>& cand,
                      const an<Candidate>& source,
                      bool full,
                      bool repair) {
  if (!full) {
    return Bucket::kFallback;  // 不完整覆盖：不参与竞争，留在尾段
  }
  if (IsCorrectedType(cand) || repair || !IsNativeType(source->type())) {
    // 纠错来源或带修复痕迹：只跟同类比，保证不靠分数挤掉干净命中。
    return Bucket::kSecondary;
  }
  // 完整覆盖 + 本地方案类型 + 无纠错证据：这就是用户想直接上屏的那一类。
  // 精确命中与它同类，靠锚点权重 kExactMatchGrant 在桶内自然排到最前，
  // 不需要再写一条「精确命中强制挪到 0 号位」的分支。
  return Bucket::kPrimary;
}

// 一次线性加权打分，并把结果写回池子的槽位。
//
// 旧实现只给 repair 记录打分、其余靠 0 分占位，那是增量迁移的中间状态：没有
// 分数的候选无法参与任何有意义的比较，排序只能靠手写的位置挪动。这里对每条
// 候选都算分，口径统一为 core/linear_scorer 的 12 维线性模型，权重表编译期固化。
void ScoreSlot(CandidatePool* pool,
               uint32_t slot,
               std::string_view raw,
               bool invalid,
               std::optional<uint32_t> previous_cp,
               const an<Candidate>& cand,
               const an<Candidate>& source,
               bool exact,
               bool repair,
               std::array<double, kFeatureIndexCount>* out_features) {
  const EditFeatureResult edit =
      ComputeEditFeatures(raw, ExtractSpelling(cand->comment()));
  // 模糊音只在「有完整拼写、非精确命中、且不是纠错来源」时才算弱证据：纠错候选
  // 的注释本来就与输入不同，再拿它参与模糊匹配等于双重扣分。
  const bool fuzzy =
      repair && !IsCorrectedType(cand) && FuzzyMatch(raw, cand->comment());
  const LanguageFeatureResult lang =
      ComputeLanguageFeatures(cand->text(), source, previous_cp);

  ScoreInput input;
  input.exact = exact;
  input.edit_distance = edit.distance;
  input.transpose = edit.transpose > 0.5;
  input.neighbor_sub = edit.neighbor > 0.5;
  input.fuzzy = fuzzy;
  input.unigram_score_norm = lang.unigram;
  input.bigram_context_score = lang.context;
  input.candidate_quality = std::clamp(cand->quality() / 4.0, -1.0, 1.0);
  input.char_count_ratio = lang.word_ratio;
  input.invalid_raw_span = invalid;
  // 原始序位直接用槽位下标：槽位下标就是上游到达序，与旧实现 record->index - 1
  // 同义，但不需要再单独维护一个 1-based 计数器。
  input.rank_index = static_cast<int>(slot);

  pool->SetScore(slot, Score(input));
  if (out_features != nullptr) {
    *out_features = BuildFeatures(input);
  }
}

// 诊断串的格式是外部测试探针的契约（`\x1franker:<f0>,...,<f11>;<index>;<score>`），
// 只换数据来源，不改字段顺序与分隔符。
std::string FormatRankerNote(
    const std::array<double, kFeatureIndexCount>& features,
    int index,
    double score) {
  std::string note;
  note.reserve(160);
  note.append("\x1f" "ranker:");
  char buf[64];
  for (size_t i = 0; i < features.size(); ++i) {
    if (i > 0) {
      note.push_back(',');
    }
    std::snprintf(buf, sizeof(buf), "%.9g", features[i]);
    note.append(buf);
  }
  note.push_back(';');
  note.append(std::to_string(index));
  note.push_back(';');
  std::snprintf(buf, sizeof(buf), "%.9g", score);
  note.append(buf);
  return note;
}

class CorrectionRankerTranslation : public Translation {
 public:
  CorrectionRankerTranslation(an<Translation> translation,
                              Context* context,
                              std::string input)
      : translation_(std::move(translation)) {
    Initialize(context, input);
  }

  bool Next() override {
    if (exhausted()) {
      return false;
    }
    if (!buffered_.empty()) {
      buffered_.pop_front();
      if (!buffered_.empty()) {
        return true;
      }
      // Buffered entries drained; fall through to remaining translation_
      if (translation_ && !translation_->exhausted()) {
        AdvanceTail();
      } else {
        set_exhausted(true);
      }
      return true;
    }
    if (translation_ && !translation_->exhausted()) {
      translation_->Next();
      AdvanceTail();
    } else {
      current_tail_.reset();
      set_exhausted(true);
    }
    return true;
  }

  an<Candidate> Peek() override {
    if (exhausted()) {
      return nullptr;
    }
    if (!buffered_.empty()) {
      return buffered_.front();
    }
    return current_tail_;
  }

 private:
  an<Candidate> PullNextFromUpstream() {
    while (translation_ && !translation_->exhausted()) {
      auto cand = translation_->Peek();
      translation_->Next();
      if (cand) {
        return cand;
      }
    }
    return nullptr;
  }

  void AdvanceTail() {
    while (translation_ && !translation_->exhausted()) {
      auto cand = translation_->Peek();
      if (cand) {
        current_tail_ = std::move(cand);
        set_exhausted(false);
        return;
      }
      translation_->Next();
    }
    current_tail_.reset();
    set_exhausted(true);
  }

  void Initialize(Context* ctx, const std::string& input) {
    auto first = PullNextFromUpstream();
    if (!first) {
      set_exhausted(true);
      return;
    }

    const std::string raw = StripApostrophes(input);
    const auto source = GenuineOrSelf(first);
    const bool diagnostic = ctx->get_option("correction_diagnostics");

    if (IsProtectedCandidate(first, source, raw) ||
        (!diagnostic && IsStableFullFirst(first, source, raw, input.size()))) {
      buffered_.push_back(std::move(first));
      set_exhausted(false);
      return;
    }

    SyllableAnalysis analysis = PinyinSyllables::Analyze(input);
    if (!analysis.valid) {
      buffered_.push_back(std::move(first));
      set_exhausted(false);
      return;
    }

    const bool invalid = analysis.has_invalid_span && !analysis.incomplete_tail;
    const std::optional<uint32_t> previous_cp = PreviousHanCodepoint(ctx);

    // 旧实现并行维护三个容器：records（候选+特征+分数）、slots（记录到缓冲位
    // 置的映射）、seen（文本去重的 unordered_set）。这里合并成一个候选池：
    // 数据列存文本偏移与分数，元数据列存特征掩码与到达序号，折叠索引取代
    // unordered_set，桶取代手写的 exact_idx / best_idx 两段下标搜索。
    pool_.Reset();
    pool_.Reserve(kMaxBuffered);
    notes_.clear();

    std::vector<an<Candidate>> buffer;
    buffer.reserve(kMaxBuffered);

    bool learned = false;
    an<Candidate> cand = first;
    while (cand && buffer.size() < kMaxBuffered) {
      const an<Candidate> original =
          (cand == first) ? source : GenuineOrSelf(cand);
      buffer.push_back(cand);
      const uint32_t payload = static_cast<uint32_t>(buffer.size() - 1);
      if (IsUserPhrase(cand, original)) {
        learned = true;
      }

      const bool full = HasFullCoverage(cand, input.size());
      std::string spelling =
          full ? CanonicalSpelling(cand, original) : std::string();
      if (full && spelling.empty() && IsNativeType(original->type()) &&
          !IsCorrectedType(cand) && cand->comment().empty() &&
          original->comment().empty()) {
        std::string pre = original->preedit();
        if (pre.empty()) {
          pre = cand->preedit();
        }
        if (NormalizeSpelling(pre) == raw) {
          spelling = raw;
        }
      }
      const bool exact = full && (spelling == raw);
      const bool repair =
          full && !spelling.empty() && !exact &&
          (IsCorrectedType(cand) || IsNativeType(original->type()));

      uint32_t features = 0;
      if (exact) {
        features |= kFeatureExact;
      }
      if (repair) {
        features |= kFeatureRepair;
      }
      if (full) {
        features |= kFeatureFullCoverage;
      }
      if (IsUserPhrase(cand, original)) {
        features |= kFeatureUserPhrase;
      }
      if (invalid && repair) {
        features |= kFeatureInvalidSpan;
      }

      CandidateInput entry;
      // Candidate::comment() 按值返回，直接赋给 string_view 会悬空（clang 的
      // -Wdangling-assignment-gsl 会当场报错）。先落到局部 string，池子 Push 时
      // 立刻把字节拷进自己的 arena，所以这次拷贝只是中转，不是额外留存。
      const std::string comment_value = cand->comment();
      entry.text = cand->text();
      entry.comment = comment_value;
      entry.label = std::string_view();
      entry.payload = payload;
      entry.features = features;
      entry.bucket = ClassifyBucket(cand, original, full, repair);
      const uint32_t slot = pool_.Push(entry, kFoldPolicy);

      // 打分紧跟 Push：编辑特征依赖只在这里存在的 spelling，而折叠命中的槽位
      // 需要用后到的证据重算分，正好与「后来者接管载荷」同向。
      ScoreSlot(&pool_, slot, raw, invalid, previous_cp, cand, original, exact,
                repair, diagnostic ? &pending_note_ : nullptr);
      if (diagnostic) {
        if (notes_.size() <= payload) {
          notes_.resize(static_cast<size_t>(payload) + 1);
        }
        // 按 buffer 下标存诊断特征：折叠只会让更靠后的 payload 接管某个槽位，
        // 而那个 payload 正是最后给该槽位打分的那一条，因此不会取到旧值。
        notes_[payload] = pending_note_;
      }

      // 池子容量就是缓冲上限；坐满即停，剩下的候选由 translation_ 继续吐，
      // 位置与旧实现一致（重排只作用于前 kMaxBuffered 条）。
      if (pool_.size() >= kMaxBuffered) {
        break;
      }
      cand = PullNextFromUpstream();
    }

    const auto emit = [this, &buffer, diagnostic](
                          const EmittedCandidate& entry) {
      an<Candidate> value = buffer[entry.payload];
      if (diagnostic && entry.payload < notes_.size()) {
        std::string comment = value->comment();
        // 诊断串中间那个字段是 1 基序位（旧实现是 record->index，从 1 开始），
        // 这里用 ordinal + 1 保持同一口径：不折叠时两者逐字相同。
        comment.append(FormatRankerNote(notes_[entry.payload],
                                        static_cast<int>(entry.ordinal) + 1,
                                        static_cast<double>(entry.score)));
        value = New<ShadowCandidate>(value, value->type(), value->text(),
                                     comment, false);
      }
      buffered_.push_back(std::move(value));
      return true;
    };

    // learned：这一页里出现了用户词组，说明用户亲自教过这个输入，任何重排都
    // 可能覆盖他的学习结果，因此保持到达序。其余情况交给池子分桶排序：主桶
    // （完整覆盖、无纠错证据）全部先出，精确命中靠锚点权重在桶内排到最前，
    // 纠错候选取分数最高者排在主桶之后。
    if (learned) {
      pool_.EmitInArrivalOrder(emit);
    } else {
      pool_.Finalize();
      pool_.Emit(emit);
    }
    set_exhausted(buffered_.empty());
  }

  // 候选池按 reference 复用：一次 Apply 建一个 Translation，连续按键之间
  // Reset() 保留容量，不为每一页重新申请槽位列。
  CandidatePool pool_;
  // 诊断模式下每条候选的 12 维特征。只在 correction_diagnostics 打开时填充，
  // 按 buffer 下标存放，与池子的 payload 同键。
  std::vector<std::array<double, kFeatureIndexCount>> notes_;
  // ScoreSlot 的可选输出落点：避免为了返回特征向量再引入一次 std::optional。
  std::array<double, kFeatureIndexCount> pending_note_{};
  an<Translation> translation_;
  std::deque<an<Candidate>> buffered_;
  an<Candidate> current_tail_;
};

}  // namespace

LiyuCorrectionRankerFilter::LiyuCorrectionRankerFilter(const Ticket& ticket)
    : Filter(ticket), TagMatching(ticket) {}

an<Translation> LiyuCorrectionRankerFilter::Apply(
    an<Translation> translation,
    CandidateList* /*candidates*/) {
  if (!translation || translation->exhausted() || !engine_ ||
      !engine_->context()) {
    return translation;
  }
  Context* ctx = engine_->context();
  const std::string& input = ctx->input();
  if (!ctx->get_option("experimental_candidate_ranker") ||
      !ctx->get_option("smart_correction") ||
      ctx->get_option("ascii_mode") ||
      ctx->get_option("smart_sensitive_input") ||
      ctx->caret_pos() != input.size() || input.size() < 3 ||
      input.size() > 80 || !IsAllLowerAlphaOrApostrophe(input)) {
    return translation;
  }
  return New<CorrectionRankerTranslation>(std::move(translation), ctx, input);
}

}  // namespace rime::liyu
