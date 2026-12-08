// SPDX-License-Identifier: GPL-3.0-or-later
#include "core/linear_scorer.h"

#include <cstddef>

namespace rime::liyu {

namespace {

// 权重表用锚点常量书写，而不是抄一遍字面量：改锚点即自动改权重，绝不会出现
// "锚点改了、权重没跟着改"的脱节。另外 10 维沿用上一轮已调优的相对值，不做
// 重新标定（规范 3.2），所以这里只解释两个锚点行为什么这么写。
constexpr std::array<double, kFeatureIndexCount> kWeights = {
    0.00,               // bias：基线，留作日后整体平移的把手
    kExactMatchGrant,   // is_exact_match：精确命中一次性给分
    -kEditStepPenalty,  // edit_distance：特征值是步数，权重是每步代价
    0.35,               // is_transpose：换位比普通替换更可信，给正权重
    -0.20,              // is_neighbor_sub：邻键替换扣分较轻
    -0.65,              // is_fuzzy_pinyin：模糊音命中是弱证据，扣分但不重罚
    1.10,               // unigram_score_norm
    1.80,               // bigram_context_score
    1.40,               // cand_quality
    0.90,               // char_count_ratio：沿用旧实现的符号与量级
    3.20,               // has_invalid_raw_span：非法切分时的修复补偿
    -0.30,              // rank_index_penalty：按原始序位线性衰减
};

// 锚点与权重表必须在编译期一致，否则"单位"只是注释里的说法：任何人把
// exact_match 改回 2.50 或让锚点漂移，这里立即编译失败。
static_assert(kFeatureIndexCount == 12, "特征维度必须与规范 3.2 的 12 维一致");
static_assert(kWeights.size() == static_cast<size_t>(kFeatureIndexCount),
              "权重表元素个数必须等于特征维度");
static_assert(kWeights[kFeatureIndexBias] == 0.0, "bias 权重必须为 0");
static_assert(kWeights[kFeatureIndexExactMatch] == kExactMatchGrant,
              "exact_match 权重必须等于 kExactMatchGrant");
static_assert(kWeights[kFeatureIndexEditDistance] == -kEditStepPenalty,
              "edit_distance 权重必须等于 -kEditStepPenalty");

}  // namespace

const std::array<double, kFeatureIndexCount> kScoreWeights = kWeights;

std::array<double, kFeatureIndexCount> BuildFeatures(const ScoreInput& input) {
  std::array<double, kFeatureIndexCount> features{};
  // bias 恒为 1：它是唯一不依赖候选属性的维度，用来承载整体基线。
  features[kFeatureIndexBias] = 1.0;
  features[kFeatureIndexExactMatch] = input.exact ? 1.0 : 0.0;
  // 编辑距离保留原始步数（不是 0/1 标志）：扣分应当随错得越多而单调增加。
  features[kFeatureIndexEditDistance] =
      static_cast<double>(input.edit_distance);
  features[kFeatureIndexTranspose] = input.transpose ? 1.0 : 0.0;
  features[kFeatureIndexNeighborSub] = input.neighbor_sub ? 1.0 : 0.0;
  features[kFeatureIndexFuzzyPinyin] = input.fuzzy ? 1.0 : 0.0;
  // 下面四维由调用方归一化后直接透传，这里不做 clamp：重复 clamp 会掩盖上游
  // 的越界 bug，而权重表已经假定它们在标称区间内。
  features[kFeatureIndexUnigramScore] = input.unigram_score_norm;
  features[kFeatureIndexBigramContext] = input.bigram_context_score;
  features[kFeatureIndexCandidateQuality] = input.candidate_quality;
  features[kFeatureIndexCharCountRatio] = input.char_count_ratio;
  features[kFeatureIndexInvalidRawSpan] = input.invalid_raw_span ? 1.0 : 0.0;
  // 原始序位 0-based：第 1 名不罚分，每往后一个序位多扣 0.30。
  features[kFeatureIndexRankPenalty] = static_cast<double>(input.rank_index);
  return features;
}

float Score(const ScoreInput& input) {
  const std::array<double, kFeatureIndexCount> features =
      BuildFeatures(input);
  double total = 0.0;
  for (size_t i = 0; i < features.size(); ++i) {
    total += kScoreWeights[i] * features[i];
  }
  // 只在返回处收窄到 float：槽位与比较都用 float，保证"存下来的分数"与"参与
  // 排序的分数"是同一个值，不出现 double 计算、float 存储再回比的偏差。
  return static_cast<float>(total);
}

}  // namespace rime::liyu
