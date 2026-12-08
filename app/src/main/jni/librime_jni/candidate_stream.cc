/*
 * SPDX-FileCopyrightText: 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
#include "candidate_stream.h"

#include <cstring>

namespace {

// 头部字段偏移，与规范表格逐行对应，改格式时可直接对照核对。
constexpr size_t kOffMagic = 0x00;
constexpr size_t kOffVersion = 0x04;
constexpr size_t kOffHeaderSize = 0x06;
constexpr size_t kOffRecordCount = 0x08;
constexpr size_t kOffTextBytes = 0x0C;
constexpr size_t kOffTotalCount = 0x10;
constexpr size_t kOffHighlighted = 0x14;
constexpr size_t kOffBucketCount = 0x18;
constexpr size_t kOffBucketBegin = 0x1C;  // 3 个 u32 连续，共 12 B

// 记录字段偏移。
constexpr size_t kRecTextOff = 0x00;
constexpr size_t kRecTextLen = 0x04;
constexpr size_t kRecCommentOff = 0x08;
constexpr size_t kRecCommentLen = 0x0C;
constexpr size_t kRecLabelOff = 0x10;
constexpr size_t kRecLabelLen = 0x14;
constexpr size_t kRecScore = 0x18;
constexpr size_t kRecFeatures = 0x1C;
constexpr size_t kRecOrdinal = 0x20;
constexpr size_t kRecBucket = 0x24;

// 特征位：只置 kFeatureScored，表示这条候选的分数已由上游过滤器算过。
// 直通路径不重新打分，也不把桶号塞进 16..31 —— 桶另有记录字段，重复
// 编码只会让读取方多一处可能不一致的真值来源。
constexpr uint32_t kFeatureScored = 1u << 9;

// 文本池预留：按每记录 96 B 估（文本 + 注释 + 标签）。估小了只会让
// std::string 自己扩一次容，不影响正确性。
constexpr size_t kTextReservePerRecord = 96;

// 主桶：普通词典词、整句、用户词组、码表词，以及简繁转换出来的变体。
// 简繁由 simplifier 以 ShadowCandidate 承载，类型名为 "simplified" /
// "traditional"，个别 schema 会带后缀，因此按前缀匹配。
bool IsPrimaryCandidateType(const char* type) {
  static const char* const kExactTypes[] = {
      "phrase", "sentence", "user_phrase", "local_sentence", "table",
      "user_table",
  };
  for (const char* name : kExactTypes) {
    if (strcmp(type, name) == 0) return true;
  }
  return strncmp(type, "simplified", 10) == 0 ||
         strncmp(type, "traditional", 11) == 0;
}

// 次桶：带纠错证据的候选。类型名由 liyu 的纠错翻译器与过滤器写入。
bool IsSecondaryCandidateType(const char* type) {
  return strcmp(type, "local_correction") == 0 ||
         strcmp(type, "neighbor_correction") == 0 ||
         strcmp(type, "correction") == 0;
}

}  // namespace

uint32_t streamBucketOf(const char* type, const char* comment) {
  // 注释里的 \x1f 是 diagnostic 模式下 ranker 追加的特征串，出现即说明
  // 这条候选经过纠错打分。必须先判它：ranker 用 ShadowCandidate 包裹时
  // 会继承原类型名，只看类型会漏掉这批候选。
  if (comment && strchr(comment, '\x1f') != nullptr) {
    return kStreamBucketSecondary;
  }
  if (type && IsSecondaryCandidateType(type)) {
    return kStreamBucketSecondary;
  }
  if (type && IsPrimaryCandidateType(type)) {
    return kStreamBucketPrimary;
  }
  // 兜底：echo、ascii 占位、补全、标点，以及无会话时的"类型未知"。
  return kStreamBucketFallback;
}

CandidateStreamPacker::Sink CandidateStreamPacker::MakeSink() {
  // 捕获裸指针而不是拷贝打包器：steady state 下不产生分配，也不延长打包器的
  // 生命周期。调用方必须保证 Sink 的存活期不超出打包器，这一点由"两者都在
  // 同一次按键调用栈上"天然满足。
  return [this](const StreamCandidate& candidate) { return Add(candidate); };
}

void CandidateStreamPacker::Begin(size_t capacity_hint) {
  if (capacity_hint > kCandidateStreamMaxRecords) {
    capacity_hint = kCandidateStreamMaxRecords;
  }
  // 关键：clear() 只清游标、不释放容量。steady state 下这段路径完全不碰
  // 分配器 —— 这正是每次按键都复用同一个打包器的全部意义。
  blob_.clear();
  text_.clear();
  record_count_ = 0;
  blob_.reserve(kCandidateStreamHeaderSize +
                capacity_hint * kCandidateStreamRecordSize);
  text_.reserve(capacity_hint * kTextReservePerRecord);
  // 先占住头部，Add() 从 0x28 开始写记录，头部字段留到 Finish() 补。
  blob_.resize(kCandidateStreamHeaderSize, 0);
  bucket_begin_[0] = bucket_begin_[1] = bucket_begin_[2] = 0;
}

bool CandidateStreamPacker::Add(const StreamCandidate& candidate) {
  if (record_count_ >= kCandidateStreamMaxRecords) {
    return false;
  }
  // 先写文本池，再落记录：文本扩容失败时不会在记录区留下孤儿记录，导致
  // 头部 record_count 与记录区实际字节数不一致。
  int32_t text_off = 0;
  int32_t text_len = 0;
  int32_t comment_off = 0;
  int32_t comment_len = 0;
  int32_t label_off = 0;
  int32_t label_len = 0;
  AppendString(&text_off, &text_len, candidate.text);
  AppendString(&comment_off, &comment_len, candidate.comment);
  AppendString(&label_off, &label_len, candidate.label);
  // 记录区按 40 B 步进，紧跟头部。
  const size_t base = blob_.size();
  blob_.resize(base + kCandidateStreamRecordSize, 0);
  PutI32(base + kRecTextOff, text_off);
  PutI32(base + kRecTextLen, text_len);
  PutI32(base + kRecCommentOff, comment_off);
  PutI32(base + kRecCommentLen, comment_len);
  PutI32(base + kRecLabelOff, label_off);
  PutI32(base + kRecLabelLen, label_len);
  PutF32(base + kRecScore, candidate.score);
  PutU32(base + kRecFeatures, kFeatureScored);
  PutU32(base + kRecOrdinal, candidate.ordinal);
  PutU32(base + kRecBucket, streamBucketOf(candidate.type, candidate.comment));
  ++record_count_;
  return true;
}

void CandidateStreamPacker::Finish(int total_count, int highlighted) {
  if (blob_.size() < kCandidateStreamHeaderSize) {
    // 没走 Begin 就被调用（防御路径）：补一个合法空头部，出口永远是合法
    // 缓冲，绝不返回空指针给 JNI。
    blob_.assign(kCandidateStreamHeaderSize, 0);
    record_count_ = 0;
  }
  // 文本区紧跟最后一条记录：记录已在 Add() 里按步进写好，这里只需一次
  // memcpy 把文本池接上。
  blob_.insert(blob_.end(), text_.begin(), text_.end());
  // 直通路径不分段：bucket_count 写 0，三个桶起点全部写 0。桶值仍逐条
  // 写在记录的 0x24 字段里，只作标注，不改输出顺序。
  bucket_begin_[0] = bucket_begin_[1] = bucket_begin_[2] = 0;
  PutU32(kOffMagic, kCandidateStreamMagic);
  PutU16(kOffVersion, kCandidateStreamVersion);
  PutU16(kOffHeaderSize, kCandidateStreamHeaderSize);
  PutU32(kOffRecordCount, static_cast<uint32_t>(record_count_));
  PutU32(kOffTextBytes, static_cast<uint32_t>(text_.size()));
  PutI32(kOffTotalCount, total_count);
  PutI32(kOffHighlighted, highlighted);
  PutU32(kOffBucketCount, 0);
  PutU32(kOffBucketBegin + 0, 0);
  PutU32(kOffBucketBegin + 4, 0);
  PutU32(kOffBucketBegin + 8, 0);
}

uint32_t CandidateStreamPacker::bucket_begin(int bucket) const {
  if (bucket < 0 || bucket >= 3) return 0;
  return bucket_begin_[static_cast<size_t>(bucket)];
}

void CandidateStreamPacker::AppendString(int32_t* offset,
                                         int32_t* length,
                                         const char* value) {
  if (!value || value[0] == '\0') {
    *offset = 0;
    *length = 0;
    return;
  }
  const auto size = static_cast<size_t>(strlen(value));
  *offset = static_cast<int32_t>(text_.size());
  *length = static_cast<int32_t>(size);
  text_.append(value, size);
}

void CandidateStreamPacker::PutU16(size_t offset, uint16_t value) {
  blob_[offset + 0] = static_cast<uint8_t>(value & 0xFFu);
  blob_[offset + 1] = static_cast<uint8_t>((value >> 8) & 0xFFu);
}

void CandidateStreamPacker::PutU32(size_t offset, uint32_t value) {
  // 逐字节写小端，不依赖宿主字节序，也不依赖结构体布局与对齐；规范里
  // "字段自然对齐、无填充"是读取方的假设，写出方显式保证更稳。
  blob_[offset + 0] = static_cast<uint8_t>(value & 0xFFu);
  blob_[offset + 1] = static_cast<uint8_t>((value >> 8) & 0xFFu);
  blob_[offset + 2] = static_cast<uint8_t>((value >> 16) & 0xFFu);
  blob_[offset + 3] = static_cast<uint8_t>((value >> 24) & 0xFFu);
}

void CandidateStreamPacker::PutI32(size_t offset, int32_t value) {
  PutU32(offset, static_cast<uint32_t>(value));
}

void CandidateStreamPacker::PutF32(size_t offset, float value) {
  uint32_t bits = 0;
  static_assert(sizeof(bits) == sizeof(value), "float must be 32-bit");
  memcpy(&bits, &value, sizeof(bits));
  PutU32(offset, bits);
}

CandidateStreamPacker& candidateStreamPacker() {
  // 进程级复用：所有调用共用一块 arena。写入只发生在处理按键的那条线程
  // 上（Rime 会话本身也不是多线程安全的），因此这里不加锁。
  static CandidateStreamPacker packer;
  return packer;
}
