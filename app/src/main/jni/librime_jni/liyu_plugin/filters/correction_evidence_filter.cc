// SPDX-License-Identifier: GPL-3.0-or-later
#include "filters/correction_evidence_filter.h"

#include <algorithm>
#include <array>
#include <cctype>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <ctime>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

#include <rime/candidate.h>
#include <rime/common.h>
#include <rime/config.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/schema.h>
#include <rime/translation.h>

#include "core/pinyin_normalizer.h"

namespace rime::liyu {

namespace {

constexpr const char* kLogPrefix = "CORRECTION_EVIDENCE\t";
constexpr size_t kMaxInputLength = 80;
constexpr int kMaxDiagnosticCandidates = 32;

constexpr std::array<const char*, 7> kSourceOrder = {
    "exact",
    "user_phrase",
    "engine",
    "native_correction",
    "sentence",
    "lua_correction",
    "english",
};

size_t SourceIndex(std::string_view source) {
  for (size_t i = 0; i < kSourceOrder.size(); ++i) {
    if (source == kSourceOrder[i]) {
      return i;
    }
  }
  return kSourceOrder.size();
}

std::string ToLowerAscii(std::string_view input) {
  std::string out;
  out.reserve(input.size());
  for (unsigned char ch : input) {
    if (ch >= 'A' && ch <= 'Z') {
      out.push_back(static_cast<char>(ch + ('a' - 'A')));
    } else {
      out.push_back(static_cast<char>(ch));
    }
  }
  return out;
}

std::string ToLowerAsciiNoSpace(std::string_view input) {
  std::string out;
  out.reserve(input.size());
  for (unsigned char ch : input) {
    if (std::isspace(ch)) {
      continue;
    }
    if (ch >= 'A' && ch <= 'Z') {
      out.push_back(static_cast<char>(ch + ('a' - 'A')));
    } else {
      out.push_back(static_cast<char>(ch));
    }
  }
  return out;
}

bool StartsWith(std::string_view text, std::string_view prefix) {
  return text.size() >= prefix.size() && text.substr(0, prefix.size()) == prefix;
}

bool IsAsciiWordChar(unsigned char ch) {
  return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') ||
         (ch >= '0' && ch <= '9');
}

bool IsAsciiSymbolForObvious(unsigned char ch) {
  return (ch >= '0' && ch <= '9') || ch == '@' || ch == '.' || ch == ':' ||
         ch == '/' || ch == '_' || ch == '%' || ch == '+' || ch == '-';
}

bool ObviousAscii(std::string_view value) {
  if (value.find('@') != std::string_view::npos) {
    return true;
  }
  std::string lower = ToLowerAscii(value);
  if (StartsWith(lower, "http://") || StartsWith(lower, "https://") ||
      StartsWith(lower, "www.")) {
    return true;
  }
  if (value.empty()) {
    return false;
  }
  bool has_marker = false;
  for (unsigned char ch : value) {
    bool is_allowed = IsAsciiWordChar(ch) || IsAsciiSymbolForObvious(ch);
    if (!is_allowed) {
      return false;
    }
    if (IsAsciiSymbolForObvious(ch)) {
      has_marker = true;
    }
  }
  return has_marker;
}

bool ProtectedShape(std::string_view value) {
  if (Utf8CharCount(value) > kMaxInputLength) {
    return true;
  }
  if (value.find('@') != std::string_view::npos) {
    return true;
  }
  std::string lower = ToLowerAscii(value);
  return StartsWith(lower, "http://") || StartsWith(lower, "https://") ||
         StartsWith(lower, "www.");
}

bool SchemaConfigBool(Engine* engine, const std::string& key) {
  if (!engine || !engine->schema() || !engine->schema()->config()) {
    return false;
  }
  bool value = false;
  return engine->schema()->config()->GetBool(key, &value) && value;
}

std::string ResolveSchemaId(Engine* engine, const std::string& name_space) {
  if (engine && engine->schema() && !engine->schema()->schema_id().empty()) {
    return engine->schema()->schema_id();
  }
  return !name_space.empty() ? name_space : "wanxiang";
}

std::string FallbackSpelling(std::string_view candidate_type,
                             std::string_view preedit,
                             std::string_view normalized_input) {
  std::string spelling = NormalizeSpelling(preedit);
  if (spelling.empty()) {
    return "";
  }
  if (StartsWith(candidate_type, "local_") || candidate_type == "liyu_mixed_caps") {
    return spelling;
  }
  if (spelling != normalized_input) {
    return spelling;
  }
  return "";
}

std::string ClassifySource(std::string_view candidate_type,
                           std::string_view inherited_type,
                           bool exact_spelling,
                           bool full_coverage,
                           std::string_view raw_input) {
  if (candidate_type == "user_phrase" || inherited_type == "user_phrase") {
    return "user_phrase";
  }
  if (candidate_type == "local_sentence" || inherited_type == "local_sentence") {
    return "sentence";
  }
  if (candidate_type == "local_correction" || inherited_type == "local_correction") {
    return "lua_correction";
  }
  if (candidate_type == "neighbor_correction" || inherited_type == "neighbor_correction") {
    return "native_correction";
  }
  if (candidate_type == "sentence" || inherited_type == "sentence") {
    return "sentence";
  }
  if (candidate_type.find("english") != std::string_view::npos ||
      inherited_type.find("english") != std::string_view::npos) {
    return "english";
  }
  if (ObviousAscii(raw_input)) {
    return "english";
  }
  if (exact_spelling && full_coverage) {
    return "exact";
  }
  return "engine";
}

void AppendJsonString(std::string* out, std::string_view value) {
  out->push_back('"');
  for (unsigned char ch : value) {
    switch (ch) {
      case '"':
        out->append("\\\"");
        break;
      case '\\':
        out->append("\\\\");
        break;
      case '\b':
        out->append("\\b");
        break;
      case '\f':
        out->append("\\f");
        break;
      case '\n':
        out->append("\\n");
        break;
      case '\r':
        out->append("\\r");
        break;
      case '\t':
        out->append("\\t");
        break;
      default:
        if (ch <= 31) {
          char buf[8];
          std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned int>(ch));
          out->append(buf);
        } else {
          out->push_back(static_cast<char>(ch));
        }
        break;
    }
  }
  out->push_back('"');
}

void AppendJsonNumber(std::string* out, std::optional<double> value) {
  if (!value.has_value() || !std::isfinite(*value)) {
    out->append("null");
    return;
  }
  double v = *value;
  char buf[64];
  if (v == std::floor(v)) {
    std::snprintf(buf, sizeof(buf), "%.0f", v);
  } else {
    std::snprintf(buf, sizeof(buf), "%.3f", v);
  }
  out->append(buf);
}

void AppendJsonBool(std::string* out, bool value) {
  out->append(value ? "true" : "false");
}

struct EvidenceOptions {
  bool smart_correction = false;
  bool sensitive_input = false;
  bool ascii_mode = false;
  bool use_sentence_model = false;
  bool use_context = false;
  bool experimental_ranker = false;
};

struct EvidenceRequest {
  std::string request_id;
  std::string schema_id;
  std::string raw_input;
  std::string normalized_input;
  EvidenceOptions options;
  int context_version = 0;
  int max_candidates = kMaxDiagnosticCandidates;
  bool deadline_enforced = false;
  size_t input_length = 0;
  size_t input_bytes = 0;
  std::string input_fingerprint;
  bool is_protected = false;
};

void EmitRecord(const std::string& json) {
  LOG(INFO) << kLogPrefix << json;
}

void LogRequest(const EvidenceRequest& req) {
  std::string out;
  out.reserve(512);
  out.append("{\"event\":\"request\",\"requestId\":");
  AppendJsonString(&out, req.request_id);
  out.append(",\"schemaId\":");
  AppendJsonString(&out, req.schema_id);
  out.append(",\"inputFingerprint\":");
  AppendJsonString(&out, req.input_fingerprint);
  out.append(",\"inputLength\":");
  AppendJsonNumber(&out, static_cast<double>(req.input_length));
  out.append(",\"inputBytes\":");
  AppendJsonNumber(&out, static_cast<double>(req.input_bytes));
  out.append(",\"normalizedLength\":");
  AppendJsonNumber(&out, static_cast<double>(req.normalized_input.size()));
  out.append(",\"options\":{\"smartCorrection\":");
  AppendJsonBool(&out, req.options.smart_correction);
  out.append(",\"sensitiveInput\":");
  AppendJsonBool(&out, req.options.sensitive_input);
  out.append(",\"asciiMode\":");
  AppendJsonBool(&out, req.options.ascii_mode);
  out.append(",\"useSentenceModel\":");
  AppendJsonBool(&out, req.options.use_sentence_model);
  out.append(",\"useContext\":");
  AppendJsonBool(&out, req.options.use_context);
  out.append(",\"experimentalRanker\":");
  AppendJsonBool(&out, req.options.experimental_ranker);
  out.append("},\"contextVersion\":");
  AppendJsonNumber(&out, static_cast<double>(req.context_version));
  out.append(",\"maxCandidates\":");
  AppendJsonNumber(&out, static_cast<double>(req.max_candidates));
  out.append(",\"deadlineMs\":null,\"deadlineEnforced\":");
  AppendJsonBool(&out, req.deadline_enforced);
  out.append(",\"modelVersion\":null,\"protected\":");
  AppendJsonBool(&out, req.is_protected);
  out.push_back('}');
  EmitRecord(out);
}

class CorrectionEvidenceTranslation : public Translation {
 public:
  CorrectionEvidenceTranslation(
      an<Translation> translation,
      EvidenceRequest request,
      std::chrono::steady_clock::time_point started_at)
      : translation_(std::move(translation)),
        request_(std::move(request)),
        started_at_(started_at) {
    LogRequest(request_);
    Advance();
  }

  bool Next() override {
    if (exhausted()) {
      return false;
    }
    current_.reset();
    if (translation_ && !translation_->exhausted()) {
      translation_->Next();
    }
    Advance();
    return true;
  }

  an<Candidate> Peek() override {
    if (exhausted()) {
      return nullptr;
    }
    return current_;
  }

 private:
  double ElapsedMs() const {
    auto now = std::chrono::steady_clock::now();
    double ms = std::chrono::duration<double, std::milli>(now - started_at_).count();
    return ms > 0.0 ? ms : 0.0;
  }

  void RecordCandidate(const an<Candidate>& cand, int index) {
    const std::string& candidate_type = cand->type();
    auto genuine = Candidate::GetGenuineCandidate(cand);
    const std::string inherited_type = genuine ? genuine->type() : std::string();
    const std::string& raw_input = request_.raw_input;
    const bool ascii_input = ObviousAscii(raw_input);
    const bool english_type =
        candidate_type.find("english") != std::string::npos ||
        inherited_type.find("english") != std::string::npos;
    const bool ascii_candidate = ascii_input || english_type;

    std::string spelling = ExtractSpelling(cand->comment());
    if (spelling.empty()) {
      spelling = FallbackSpelling(candidate_type, cand->preedit(),
                                  request_.normalized_input);
    }
    if (spelling.empty() && ascii_candidate) {
      spelling = ToLowerAsciiNoSpace(cand->text());
    }

    const size_t start_pos = cand->start();
    const size_t end_pos = cand->end();
    const bool full_coverage = (start_pos == 0 && end_pos == raw_input.size());
    bool exact_spelling = false;
    if (ascii_candidate) {
      exact_spelling = (ToLowerAscii(cand->text()) == ToLowerAscii(raw_input));
    } else {
      exact_spelling = (!spelling.empty() && spelling == request_.normalized_input);
    }

    const std::string edit_source = ascii_candidate
                                        ? ToLowerAsciiNoSpace(raw_input)
                                        : request_.normalized_input;
    EditResult edit_result;
    if (!spelling.empty()) {
      edit_result = ComputeEditOperations(edit_source, spelling);
    }

    const bool user_phrase =
        (candidate_type == "user_phrase" || inherited_type == "user_phrase");
    const std::string source = ClassifySource(
        candidate_type, inherited_type, exact_spelling, full_coverage, raw_input);
    const double latency_ms = ElapsedMs();

    ++evidence_count_;
    const size_t src_idx = SourceIndex(source);
    if (src_idx < kSourceOrder.size()) {
      source_counts_[src_idx] += 1;
      if (!source_first_seen_[src_idx].has_value()) {
        source_first_seen_[src_idx] = latency_ms;
      }
    }

    char cand_id_buf[128];
    std::snprintf(cand_id_buf, sizeof(cand_id_buf), "%s-%03d",
                  request_.request_id.c_str(), index);

    std::string out;
    out.reserve(512);
    out.append("{\"event\":\"candidate\",\"requestId\":");
    AppendJsonString(&out, request_.request_id);
    out.append(",\"candidateId\":");
    AppendJsonString(&out, cand_id_buf);
    out.append(",\"index\":");
    AppendJsonNumber(&out, static_cast<double>(index));
    out.append(",\"text\":");
    AppendJsonString(&out, cand->text());
    out.append(",\"textLength\":");
    AppendJsonNumber(&out, static_cast<double>(Utf8CharCount(cand->text())));
    out.append(",\"source\":");
    AppendJsonString(&out, source);
    out.append(",\"engineType\":");
    AppendJsonString(&out, candidate_type);
    out.append(",\"inheritedType\":");
    AppendJsonString(&out, inherited_type);
    out.append(",\"spelling\":");
    AppendJsonString(&out, spelling);
    out.append(",\"spellingLength\":");
    AppendJsonNumber(&out, static_cast<double>(spelling.size()));
    out.append(",\"edits\":[");
    if (edit_result.valid) {
      for (size_t i = 0; i < edit_result.operations.size(); ++i) {
        const auto& op = edit_result.operations[i];
        if (i > 0) {
          out.push_back(',');
        }
        out.append("{\"kind\":");
        AppendJsonString(&out, op.kind);
        out.append(",\"position\":");
        AppendJsonNumber(&out, static_cast<double>(op.position));
        out.append(",\"from\":");
        AppendJsonString(&out, op.from);
        out.append(",\"to\":");
        AppendJsonString(&out, op.to);
        out.push_back('}');
      }
    }
    out.append("],\"editCost\":");
    if (edit_result.valid) {
      AppendJsonNumber(&out, static_cast<double>(edit_result.distance));
    } else {
      out.append("null");
    }
    out.append(",\"coverage\":{\"consumedStart\":");
    AppendJsonNumber(&out, static_cast<double>(start_pos));
    out.append(",\"consumedEnd\":");
    AppendJsonNumber(&out, static_cast<double>(end_pos));
    out.append(",\"full\":");
    AppendJsonBool(&out, full_coverage);
    out.append("},\"nativeQuality\":");
    AppendJsonNumber(&out, cand->quality());
    out.append(
        ",\"languageScore\":null,\"correctionScore\":null,"
        "\"contextScore\":null,\"totalScore\":null,\"exactSpelling\":");
    AppendJsonBool(&out, exact_spelling);
    out.append(",\"userPhrase\":");
    AppendJsonBool(&out, user_phrase);
    out.append(",\"protected\":");
    AppendJsonBool(&out, request_.is_protected || user_phrase);
    out.append(",\"latencyMs\":");
    AppendJsonNumber(&out, latency_ms);
    out.push_back('}');
    EmitRecord(out);
  }

  void LogSummary() {
    if (summary_logged_) {
      return;
    }
    summary_logged_ = true;
    const char* status = request_.is_protected
                             ? "protected"
                             : (candidate_count_ == 0 ? "empty" : "ok");
    const double elapsed_ms = ElapsedMs();

    std::string out;
    out.reserve(512);
    out.append("{\"event\":\"summary\",\"requestId\":");
    AppendJsonString(&out, request_.request_id);
    out.append(",\"status\":");
    AppendJsonString(&out, status);
    out.append(",\"candidateCount\":");
    AppendJsonNumber(&out, static_cast<double>(candidate_count_));
    out.append(",\"evidenceCandidateCount\":");
    AppendJsonNumber(&out, static_cast<double>(evidence_count_));
    out.append(",\"evidenceTruncated\":");
    AppendJsonBool(&out, candidate_count_ > request_.max_candidates);
    out.append(",\"modelVersion\":null,\"contextVersion\":");
    AppendJsonNumber(&out, static_cast<double>(request_.context_version));
    out.append(",\"candidateSources\":{");
    bool first = true;
    for (size_t i = 0; i < kSourceOrder.size(); ++i) {
      if (source_counts_[i] > 0) {
        if (!first) {
          out.push_back(',');
        }
        first = false;
        AppendJsonString(&out, kSourceOrder[i]);
        out.push_back(':');
        AppendJsonNumber(&out, static_cast<double>(source_counts_[i]));
      }
    }
    out.append("},\"sourceFirstSeenMs\":{");
    first = true;
    for (size_t i = 0; i < kSourceOrder.size(); ++i) {
      if (source_first_seen_[i].has_value()) {
        if (!first) {
          out.push_back(',');
        }
        first = false;
        AppendJsonString(&out, kSourceOrder[i]);
        out.push_back(':');
        AppendJsonNumber(&out, source_first_seen_[i]);
      }
    }
    out.append("},\"timings\":{\"evidenceMs\":");
    AppendJsonNumber(&out, elapsed_ms);
    out.append(
        ",\"exactMs\":null,\"correctionMs\":null,\"sentenceMs\":null,"
        "\"rankMs\":null,\"totalMs\":null},\"errorCount\":");
    AppendJsonNumber(&out, static_cast<double>(error_count_));
    out.push_back('}');
    EmitRecord(out);
  }

  void Advance() {
    while (translation_ && !translation_->exhausted()) {
      auto cand = translation_->Peek();
      if (!cand) {
        translation_->Next();
        continue;
      }
      ++candidate_count_;
      if (candidate_count_ <= request_.max_candidates) {
        RecordCandidate(cand, candidate_count_);
      }
      current_ = std::move(cand);
      set_exhausted(false);
      return;
    }
    current_.reset();
    set_exhausted(true);
    LogSummary();
  }

  an<Translation> translation_;
  EvidenceRequest request_;
  std::chrono::steady_clock::time_point started_at_;
  an<Candidate> current_;
  int candidate_count_ = 0;
  int evidence_count_ = 0;
  int error_count_ = 0;
  std::array<int, 7> source_counts_{};
  std::array<std::optional<double>, 7> source_first_seen_{};
  bool summary_logged_ = false;
};

}  // namespace

LiyuCorrectionEvidenceFilter::LiyuCorrectionEvidenceFilter(const Ticket& ticket)
    : Filter(ticket), TagMatching(ticket) {
  std::string seed = std::to_string(static_cast<long long>(std::time(nullptr)));
  seed.append(!name_space_.empty() ? name_space_ : "wanxiang");
  evidence_session_ = EvidenceFingerprint(seed);
}

LiyuCorrectionEvidenceFilter::~LiyuCorrectionEvidenceFilter() {
  evidence_sequence_ = 0;
}

an<Translation> LiyuCorrectionEvidenceFilter::Apply(
    an<Translation> translation,
    CandidateList* /*candidates*/) {
  if (!engine_ || !engine_->context() ||
      !engine_->context()->get_option("correction_diagnostics")) {
    return translation;
  }

  auto started_at = std::chrono::steady_clock::now();
  Context* ctx = engine_->context();
  const std::string& raw_input = ctx->input();
  const bool sensitive = ctx->get_option("smart_sensitive_input");
  const bool ascii_mode = ctx->get_option("ascii_mode");
  const bool smart_correction = ctx->get_option("smart_correction");
  const bool sentence_model =
      SchemaConfigBool(engine_, "sentence_model/enable_sentence");

  ++evidence_sequence_;
  char req_id_buf[64];
  std::snprintf(req_id_buf, sizeof(req_id_buf), "%s-%06llu",
                evidence_session_.c_str(),
                static_cast<unsigned long long>(evidence_sequence_));

  EvidenceRequest req;
  req.request_id = req_id_buf;
  req.schema_id = ResolveSchemaId(engine_, name_space_);
  req.raw_input = raw_input;
  req.normalized_input = NormalizeSpelling(raw_input);
  req.options.smart_correction = smart_correction;
  req.options.sensitive_input = sensitive;
  req.options.ascii_mode = ascii_mode;
  req.options.use_sentence_model = smart_correction && sentence_model;
  req.options.use_context = false;
  req.options.experimental_ranker =
      ctx->get_option("experimental_candidate_ranker");
  req.context_version = 0;
  req.max_candidates = kMaxDiagnosticCandidates;
  req.deadline_enforced = false;
  req.input_length = Utf8CharCount(raw_input);
  req.input_bytes = raw_input.size();
  req.input_fingerprint = EvidenceFingerprint(raw_input);
  req.is_protected = sensitive || ascii_mode || ProtectedShape(raw_input);

  return New<CorrectionEvidenceTranslation>(std::move(translation),
                                            std::move(req), started_at);
}

}  // namespace rime::liyu
