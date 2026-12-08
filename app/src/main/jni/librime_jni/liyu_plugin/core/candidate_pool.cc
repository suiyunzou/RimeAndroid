// SPDX-License-Identifier: GPL-3.0-or-later
#include "core/candidate_pool.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <limits>
#include <utility>

namespace rime::liyu {

namespace {

// score 以 float 直比（规范 3.3），但 NaN 会让"分数降序"不满足严格弱序，而
// std::stable_sort 在非严格弱序下行为未定义；把 NaN 压到最低分，排序结果依然
// 确定，也不会引入 double 参与比较。
float ComparableScore(float score) {
  return std::isnan(score) ? -std::numeric_limits<float>::infinity() : score;
}

// arena 的 data() 在 C++17 保证指向一段长度 size()+1 的连续数组，因此
// data() + offset 对 offset == size() 也合法，空串可以安全地取 len == 0。
std::string_view Slice(const char* base, uint32_t offset, uint32_t length) {
  return std::string_view(base + offset, length);
}

}  // namespace

void CandidatePool::Reserve(size_t capacity) {
  slots_.reserve(capacity);
  meta_.reserve(capacity);
  bucket_.reserve(capacity);
  order_.reserve(capacity);
  // 文本池不按候选数预留：每条候选的文本长度与语言、词长都相关，按个数猜
  // 字节数只会要么浪费要么照样扩容，交给 append 的几何增长更稳。
}

void CandidatePool::Reset() {
  // 全部 clear() 保留 capacity，这样连续按键不会反复向堆申请同一批内存。
  arena_.clear();
  slots_.clear();
  meta_.clear();
  bucket_.clear();
  fold_index_.clear();
  order_.clear();
  bucket_begin_.fill(0);
  next_ordinal_ = 0;
}

uint32_t CandidatePool::AppendArena(std::string_view view) {
  const uint32_t offset = static_cast<uint32_t>(arena_.size());
  if (!view.empty()) {
    arena_.append(view.data(), view.size());
  }
  return offset;
}

uint32_t CandidatePool::Push(const CandidateInput& input, FoldPolicy policy) {
  // ordinal 是全局到达序：每接受一次 Push（含随后被折叠的那些）自增一次。
  // 因此"同分谁在前"严格等于调用顺序，与桶、文本都无关，也不需要额外的
  // 稳定标记——稳定排序本身管不住跨桶的先后。
  const uint32_t ordinal = next_ordinal_++;

  if (!input.text.empty()) {
    // 空文本永不折叠：它承载的是"无文本候选"（占位、纯注释行），两条空文本
    // 之间没有共同的折叠语义。
    std::string key(input.text);
    auto found = fold_index_.find(key);
    if (found != fold_index_.end()) {
      ApplyFold(found->second, input, policy, ordinal);
      return found->second;
    }
    // 先登记再落槽：序号即新槽位下标，两者必须一致。
    fold_index_.emplace(std::move(key), static_cast<uint32_t>(slots_.size()));
  }

  CandidateSlot slot;
  slot.text_off = AppendArena(input.text);
  slot.text_len = static_cast<uint32_t>(input.text.size());
  slot.comment_off = AppendArena(input.comment);
  slot.comment_len = static_cast<uint32_t>(input.comment.size());
  slot.label_off = AppendArena(input.label);
  slot.label_len = static_cast<uint32_t>(input.label.size());
  slot.score = input.score;
  slot.payload = input.payload;

  SlotMeta meta;
  meta.features = input.features;
  meta.ordinal = ordinal;

  slots_.push_back(slot);
  meta_.push_back(meta);
  bucket_.push_back(input.bucket);
  return static_cast<uint32_t>(slots_.size() - 1);
}

void CandidatePool::ApplyFold(uint32_t index,
                              const CandidateInput& input,
                              FoldPolicy policy,
                              uint32_t ordinal) {
  CandidateSlot& target_slot = slots_[index];
  SlotMeta& target_meta = meta_[index];

  // 策略只决定"谁接管载荷"；features 取并集与桶只升不降在三种策略下都成立
  // （规范 2.4：否则先到的精确命中会被后到的弱证据抹掉属性，从而被降级挪位）。
  bool take_incoming = false;
  switch (policy) {
    case FoldPolicy::kLastWins:
      take_incoming = true;
      break;
    case FoldPolicy::kKeepBest:
      // 平局保留先到者：分数相同说明两条证据等价，先到者已经占了位置，改成
      // 后来者只会让同分候选互相踩，收益为零。
      take_incoming = input.score > target_slot.score;
      break;
    case FoldPolicy::kFirstWins:
      take_incoming = false;
      break;
  }

  if (take_incoming) {
    // text 是折叠键，内容必然相同，所以 text_off/text_len 保持原值不重写
    // （即使重写也是同长度，徒增一次 arena 追加）。注释与标签来自后来者，
    // 追加后改写偏移。ordinal 一并换成本次到达序号：接管了载荷就等于接管了
    // 它在全局到达序里的位置，否则同分定序会指向一个已经不存在的先后关系。
    target_slot.comment_off = AppendArena(input.comment);
    target_slot.comment_len = static_cast<uint32_t>(input.comment.size());
    target_slot.label_off = AppendArena(input.label);
    target_slot.label_len = static_cast<uint32_t>(input.label.size());
    target_slot.score = input.score;
    target_slot.payload = input.payload;
    target_meta.ordinal = ordinal;
  }

  target_meta.features |= input.features;

  // 桶取更小值即升级；调用方即便把方向写反也只是停在更低的桶，永远不可能把
  // 主桶候选降级——这个不对称是规范要求的。
  if (static_cast<uint8_t>(input.bucket) <
      static_cast<uint8_t>(bucket_[index])) {
    bucket_[index] = input.bucket;
  }
}

void CandidatePool::Finalize() {
  order_.clear();
  order_.reserve(slots_.size());

  // 比较器显式写成"已打分优先 → 分数降序 → 到达序升序"三段，不用堆：候选量级
  // 十几条，std::stable_sort 在少量元素时退化为插入排序，常数比一次
  // sift_up/sift_down 还小，而且稳定（规范 2.5）。
  const auto ranked_before = [this](uint32_t lhs, uint32_t rhs) {
    const bool lhs_scored = (meta_[lhs].features & kFeatureScored) != 0;
    const bool rhs_scored = (meta_[rhs].features & kFeatureScored) != 0;
    if (lhs_scored != rhs_scored) {
      return lhs_scored;
    }
    if (lhs_scored) {
      const float lhs_score = ComparableScore(slots_[lhs].score);
      const float rhs_score = ComparableScore(slots_[rhs].score);
      if (lhs_score != rhs_score) {
        return lhs_score > rhs_score;
      }
    }
    return meta_[lhs].ordinal < meta_[rhs].ordinal;
  };

  for (int b = 0; b < kBucketCount; ++b) {
    bucket_begin_[static_cast<size_t>(b)] =
        static_cast<uint32_t>(order_.size());
    const size_t bucket_start = order_.size();
    const uint8_t target = static_cast<uint8_t>(b);
    // 收集顺序就是到达顺序，配合 stable_sort 保证同分项不会因为排序而换位。
    for (size_t i = 0; i < slots_.size(); ++i) {
      if (static_cast<uint8_t>(bucket_[i]) == target) {
        order_.push_back(static_cast<uint32_t>(i));
      }
    }
    std::stable_sort(order_.begin() + static_cast<std::ptrdiff_t>(bucket_start),
                     order_.end(), ranked_before);
  }
  bucket_begin_[kBucketCount] = static_cast<uint32_t>(order_.size());
}

void CandidatePool::Emit(const Sink& sink) const {
  if (!sink) {
    return;
  }
  const char* base = arena_.data();
  for (uint32_t index : order_) {
    // 局部名避开 slot()/meta() 两个访问器，读代码时不会误以为又在做一次查表。
    const CandidateSlot& source_slot = slots_[index];
    const SlotMeta& slot_meta = meta_[index];
    const EmittedCandidate candidate{
        Slice(base, source_slot.text_off, source_slot.text_len),
        Slice(base, source_slot.comment_off, source_slot.comment_len),
        Slice(base, source_slot.label_off, source_slot.label_len),
        source_slot.score,
        slot_meta.features,
        slot_meta.ordinal,
        source_slot.payload,
        bucket_[index],
    };
    if (!sink(candidate)) {
      return;
    }
  }
}

void CandidatePool::EmitInArrivalOrder(const Sink& sink) const {
  if (!sink) {
    return;
  }
  const char* base = arena_.data();
  // 槽位下标就是到达序：Push 只追加、ApplyFold 原地改写，从不移动槽位。
  // 因此这里连 order_ 都不用建，也就没有 Finalize 的排序开销。
  for (uint32_t index = 0; index < slots_.size(); ++index) {
    const CandidateSlot& source_slot = slots_[index];
    const SlotMeta& slot_meta = meta_[index];
    const EmittedCandidate candidate{
        Slice(base, source_slot.text_off, source_slot.text_len),
        Slice(base, source_slot.comment_off, source_slot.comment_len),
        Slice(base, source_slot.label_off, source_slot.label_len),
        source_slot.score,
        slot_meta.features,
        slot_meta.ordinal,
        source_slot.payload,
        bucket_[index],
    };
    if (!sink(candidate)) {
      return;
    }
  }
}

void CandidatePool::SetScore(uint32_t index, float score) {
  slots_[index].score = score;
  // 写分必置位：否则 Finalize 会把它当成未打分槽排到桶末，看起来像"分数
  // 没生效"。把两件事绑在一个函数里，调用点就没有漏置位的可能。
  meta_[index].features |= kFeatureScored;
}

void CandidatePool::OrFeatures(uint32_t index, uint32_t bits) {
  meta_[index].features |= bits;
}

uint32_t CandidatePool::BestInBucket(Bucket bucket, bool require_scored) const {
  uint32_t best = kNoSlot;
  float best_score = 0.0f;
  for (size_t i = 0; i < slots_.size(); ++i) {
    if (bucket_[i] != bucket) {
      continue;
    }
    if (require_scored && (meta_[i].features & kFeatureScored) == 0) {
      continue;
    }
    const float score = ComparableScore(slots_[i].score);
    // 严格大于：同分保留先到者，与排序里"同分按到达序"的口径一致。
    if (best == kNoSlot || score > best_score) {
      best = static_cast<uint32_t>(i);
      best_score = score;
    }
  }
  return best;
}

uint32_t CandidatePool::FirstInBucket(Bucket bucket) const {
  for (size_t i = 0; i < slots_.size(); ++i) {
    if (bucket_[i] == bucket) {
      return static_cast<uint32_t>(i);
    }
  }
  return kNoSlot;
}

}  // namespace rime::liyu
