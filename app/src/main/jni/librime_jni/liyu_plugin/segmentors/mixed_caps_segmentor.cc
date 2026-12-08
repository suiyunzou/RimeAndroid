// SPDX-License-Identifier: GPL-3.0-or-later
#include "segmentors/mixed_caps_segmentor.h"

#include <string>

#include <rime/context.h>
#include <rime/engine.h>
#include <rime/segmentation.h>

namespace rime::liyu {

namespace {

constexpr const char kTag[] = "liyu_mixed_caps";

bool HasUpperAscii(std::string_view text) {
  for (char ch : text) {
    if (ch >= 'A' && ch <= 'Z') {
      return true;
    }
  }
  return false;
}

}  // namespace

bool LiyuMixedCapsSegmentor::Proceed(Segmentation* segmentation) {
  if (!engine_ || !engine_->context() || !segmentation) {
    return true;
  }
  Context* ctx = engine_->context();
  if (ctx->get_property(kTag) != "1") {
    return true;
  }
  const size_t start = segmentation->GetCurrentStartPosition();
  const std::string& input = segmentation->input();
  if (start >= input.size() ||
      !HasUpperAscii(std::string_view(input).substr(start))) {
    return true;
  }
  Segment segment(static_cast<int>(start), static_cast<int>(input.size()));
  segment.tags.insert(kTag);
  if (!segmentation->AddSegment(std::move(segment))) {
    return true;
  }
  return false;
}

}  // namespace rime::liyu
