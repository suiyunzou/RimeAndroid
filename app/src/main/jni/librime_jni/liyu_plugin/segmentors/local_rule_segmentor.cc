// SPDX-License-Identifier: GPL-3.0-or-later
#include "segmentors/local_rule_segmentor.h"

#include <string>

#include <rime/engine.h>
#include <rime/segmentation.h>

namespace rime::liyu {

namespace {

constexpr const char kTag[] = "liyu_email";
constexpr char kEmailLead = '@';
constexpr size_t kMaxEmailLength = 64;

bool IsEmailChar(char ch) {
  return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') ||
         (ch >= '0' && ch <= '9') || ch == '-' || ch == '.' || ch == '_';
}

}  // namespace

bool LiyuLocalRulesSegmentor::Proceed(Segmentation* segmentation) {
  if (!engine_ || !engine_->context() || !segmentation) {
    return true;
  }
  const size_t start = segmentation->GetCurrentStartPosition();
  const std::string& input = segmentation->input();
  if (start >= input.size() || input[start] != kEmailLead) {
    return true;
  }
  size_t end = start + 1;
  while (end < input.size() && IsEmailChar(input[end]) &&
         end - start < kMaxEmailLength) {
    ++end;
  }
  Segment segment(static_cast<int>(start), static_cast<int>(end));
  segment.tags.insert(kTag);
  if (!segmentation->AddSegment(std::move(segment))) {
    return true;
  }
  // End this round: `abc_segmentor` must not split the address that follows.
  return false;
}

}  // namespace rime::liyu
