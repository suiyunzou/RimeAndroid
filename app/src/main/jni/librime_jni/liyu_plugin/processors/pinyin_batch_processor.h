// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef RIME_LIYU_PROCESSORS_PINYIN_BATCH_PROCESSOR_H_
#define RIME_LIYU_PROCESSORS_PINYIN_BATCH_PROCESSOR_H_

#include <string>
#include <vector>

#include <rime/common.h>
#include <rime/processor.h>

namespace rime {
class Context;
}  // namespace rime

namespace rime::liyu {

// Handles the Android layer's batched pinyin transaction keys and the
// neighbouring-key hint channel.  Both protocols are documented in
// docs/specs; this is a single processor because the Lua sources ran as one
// chain (liyu_pinyin_batch + strict_repair_input).
class LiyuPinyinBatchProcessor : public Processor {
 public:
  explicit LiyuPinyinBatchProcessor(const Ticket& ticket);
  ~LiyuPinyinBatchProcessor() override;

  ProcessResult ProcessKeyEvent(const KeyEvent& key_event) override;

 private:
  struct RepairHint {
    int pos = 0;
    char typed = 0;
    char alternate = 0;
    // Hundredths of one repair point, 0 when the client sent no cost.  A
    // non-zero cost is published on the separate `strict_repair_touch` property;
    // `strict_repair_hints` keeps its original three fields.
    int cost = 0;
  };

  struct RepairEdge {
    std::string raw;
    std::vector<RepairHint> hints;
    bool has_pending = false;
    std::string pending_raw;
    char pending_typed = 0;
    char pending_alternate = 0;
    int pending_cost = 0;
  };

  void InitializeRepairEdge(Context* context);
  void ConfigureFromSchema();
  bool RepairProcess(const KeyEvent& key_event);
  void ClearRepair(Context* context, bool* had_hints);
  void PublishHints(Context* context);
  bool BatchEligible(Context* context) const;
  bool RepairEligible(Context* context) const;
  ProcessResult Append(Context* context, const std::string& letters);

  RepairEdge repair_;
  bool repair_active_ = false;
  connection update_connection_;
  bool connected_ = false;

  bool batch_available_ = false;
  bool has_batch_letters_ = false;
  std::vector<char> batch_letters_;
  bool has_parked_suffix_ = false;
  std::string parked_suffix_;
};

}  // namespace rime::liyu

#endif  // RIME_LIYU_PROCESSORS_PINYIN_BATCH_PROCESSOR_H_
