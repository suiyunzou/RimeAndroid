// SPDX-License-Identifier: GPL-3.0-or-later
#include "grammar/beam_char_grammar.h"

#include <rime/common.h>
#include <rime/config.h>
#include <rime/resource.h>
#include <rime/service.h>

namespace rime::liyu {

namespace {

// Same resource type the re-rank filter uses, so one deployed file serves both.
const ResourceType kCharGrammarType = {"char_grammar", "", ".cpg"};

}  // namespace

LiyuBeamCharGrammar::LiyuBeamCharGrammar(Config* config) {
  if (config) {
    config->GetDouble("grammar/delta_weight", &delta_weight_);
    config->GetString("grammar/model", &model_id_);
  }
  // `grammar` is librime-octagram.  Requesting it by name keeps the collocation
  // penalties and their configuration exactly as the schema wrote them.
  if (auto* octagram = Grammar::Require("grammar")) {
    base_.reset(octagram->Create(config));
  } else {
    LOG(WARNING) << "liyu_beam_char_grammar: the 'grammar' component is not "
                    "registered; scoring on the character model alone";
  }
  LOG(INFO) << "liyu_beam_char_grammar: delta_weight=" << delta_weight_
            << " model=" << model_id_;
}

std::shared_ptr<const CharGrammarModel> LiyuBeamCharGrammar::Model() {
  if (load_attempted_) {
    return model_;
  }
  load_attempted_ = true;
  auto* resolver = Service::instance().CreateResourceResolver(kCharGrammarType);
  if (!resolver) {
    load_error_ = "no resource resolver for char_grammar";
    LOG(WARNING) << "liyu_beam_char_grammar: " << load_error_;
    return nullptr;
  }
  model_path_ = resolver->ResolvePath(model_id_).string();
  model_ = CharGrammarModel::LoadShared(model_path_, &load_error_);
  if (!model_) {
    LOG(WARNING) << "liyu_beam_char_grammar: cannot load '" << model_path_
                 << "': " << load_error_;
  } else {
    LOG(INFO) << "liyu_beam_char_grammar: loaded " << model_path_ << " ("
              << model_->char_count() << " chars)";
  }
  return model_;
}

double LiyuBeamCharGrammar::Query(const std::string& context,
                                  const std::string& word,
                                  bool is_rear) {
  const double base = base_ ? base_->Query(context, word, is_rear) : 0.0;
  // The default weight is 0: the composite then costs one virtual call and
  // returns exactly what octagram returned.
  if (delta_weight_ == 0.0) {
    return base;
  }
  auto model = Model();
  if (!model) {
    return base;
  }
  return base + delta_weight_ * model->DeltaLogProb(context, word);
}

}  // namespace rime::liyu
