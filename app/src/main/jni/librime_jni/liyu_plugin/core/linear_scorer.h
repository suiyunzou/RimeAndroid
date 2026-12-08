// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_CORE_LINEAR_SCORER_H_
#define RIME_LIYU_CORE_LINEAR_SCORER_H_

#include <array>

namespace rime::liyu {

// 打分的"单位"由两个锚点定义，其余 10 维都是相对这两个锚点的微调量：精确命中
// 一次性 +100，每走一个编辑步 -1.25。把单位写成具名常量（而不是散落在权重表
// 里的魔法数）是为了让"精确命中 vs 纠错候选"的差距可读、可复核：旧实现把
// exact_match 写成 2.50，精确相对纠错只是微弱优势；锚点抬到 100 后变成显式
// 强分离。错拼场景里所有候选的 exact 位恒为 0，故这些候选之间的相对次序不变
// （规范 3.2）。
constexpr double kExactMatchGrant = 100.0;
constexpr double kEditStepPenalty = 1.25;

// 12 维特征的下标。顺序即权重表顺序，也是历史 ranker 的特征顺序（旧
// correction_ranker_filter 里的 std::array<double, 12>），因此新旧分数可以逐位
// 对拍，不需要映射表。
enum FeatureIndex : int {
  kFeatureIndexBias = 0,
  kFeatureIndexExactMatch,
  kFeatureIndexEditDistance,
  kFeatureIndexTranspose,
  kFeatureIndexNeighborSub,
  kFeatureIndexFuzzyPinyin,
  kFeatureIndexUnigramScore,
  kFeatureIndexBigramContext,
  kFeatureIndexCandidateQuality,
  kFeatureIndexCharCountRatio,
  kFeatureIndexInvalidRawSpan,
  kFeatureIndexRankPenalty,
  kFeatureIndexCount
};

// 权重表在 .cc 里以 constexpr 固化，这里只做只读声明：运行期不可改，改权重必须
// 重新编译，避免线上行为随配置漂移（规范 3.3）。锚点与权重表的一致性由 .cc 中
// 的 static_assert 在编译期把关。
extern const std::array<double, kFeatureIndexCount> kScoreWeights;

// 打分输入。用 bool + 原始计数而不是提前展开成位掩码，是为了让过滤器在算分
// 之前就能判定"是否走了纠错路径"，不必先打一次分再回读特征。
struct ScoreInput {
  bool exact = false;
  int edit_distance = 0;  // 编辑步数，特征值承载步数，权重只取 -1.25
  bool transpose = false;
  bool neighbor_sub = false;
  bool fuzzy = false;
  double unigram_score_norm = 0.0;    // 0..1
  double bigram_context_score = 0.0;  // -1..1
  double candidate_quality = 0.0;     // 0..1
  double char_count_ratio = 0.0;      // 0..1
  bool invalid_raw_span = false;
  int rank_index = 0;  // 0-based 原始序
};

// 特征展开与点积分开：过滤器要把特征写进调试注释（沿用旧 RankerRecord 的
// note 格式），调用方也可能想用自己的权重复算，所以两步都对外。
std::array<double, kFeatureIndexCount> BuildFeatures(const ScoreInput& input);

// 返回 float：槽内只存 4 B，比较也在 float 上做，不引入 double/float 混比
// （规范 3.3）。内部累加仍用 double，最后一步才收窄，避免累加误差影响末位。
float Score(const ScoreInput& input);

}  // namespace rime::liyu

#endif  // RIME_LIYU_CORE_LINEAR_SCORER_H_
