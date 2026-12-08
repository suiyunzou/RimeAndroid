# SPDX-FileCopyrightText: 2026 RimeAndroid contributors
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Idempotent source edit for the vendored librime tree.
#
# WHY
#   The character trigram model has to score inside `Poet`'s sentence search:
#   the failure mode being fixed is that the correct reading never reaches the
#   candidate menu because word-level collocation already ranked it away.  A
#   post-filter cannot repair that, so the model has to take part in the beam.
#   librime only ever asks the registry for the component named "grammar", and
#   `Poet` has no access to the schema name space, so the component name cannot
#   be chosen per preset without this edit.
#
# WHAT
#   `Poet` gains an optional name space and resolves the grammar component as
#   `<name_space>/grammar/component`, then `grammar/component`, then the
#   upstream default "grammar".  With neither key present the resolved name is
#   "grammar" and every existing schema behaves exactly as before.
#
# HOW
#   `librime/` is fetched by scripts/fetch-native-sources.ps1 and is not tracked
#   by git, so the edit can only live in the build.  Each replacement is
#   anchored on one exact upstream snippet and fails the configure when the
#   anchor is missing or ambiguous, so bumping the pinned commit surfaces the
#   divergence instead of silently dropping the patch.
#
# See docs/BUILD.md ("原生库构建") for the policy this follows.

function(liyu_apply_source_edit file marker old new)
  if(NOT EXISTS "${file}")
    message(FATAL_ERROR "liyu source edit: missing file ${file}")
  endif()
  file(READ "${file}" content)
  string(FIND "${content}" "${marker}" patched)
  if(NOT patched EQUAL -1)
    message(STATUS "liyu source edit: ${file} already patched")
    return()
  endif()
  string(FIND "${content}" "${old}" first)
  if(first EQUAL -1)
    message(FATAL_ERROR
      "liyu source edit: anchor missing in ${file}. The pinned librime revision "
      "no longer matches this edit; update ${CMAKE_CURRENT_LIST_FILE}.")
  endif()
  string(FIND "${content}" "${old}" last REVERSE)
  if(NOT last EQUAL first)
    message(FATAL_ERROR
      "liyu source edit: anchor is not unique in ${file} (${first} and ${last}).")
  endif()
  string(REPLACE "${old}" "${new}" updated "${content}")
  file(WRITE "${file}" "${updated}")
  message(STATUS "liyu source edit: ${file}")
endfunction()

set(_liyu_rime_src "${CMAKE_SOURCE_DIR}/librime/src/rime/gear")

liyu_apply_source_edit(
  "${_liyu_rime_src}/poet.h"
  "const string& name_space = string());"
  [==[  Poet(const Language* language,
       Config* config,
       Compare compare = CompareWeight);]==]
  [==[  Poet(const Language* language,
       Config* config,
       Compare compare = CompareWeight,
       const string& name_space = string());]==])

liyu_apply_source_edit(
  "${_liyu_rime_src}/poet.cc"
  "liyu: the grammar component is selectable"
  [==[inline static Grammar* create_grammar(Config* config) {
  if (auto* grammar = Grammar::Require("grammar")) {
    return grammar->Create(config);
  }
  return nullptr;
}

Poet::Poet(const Language* language, Config* config, Compare compare)
    : language_(language),
      grammar_(create_grammar(config)),
      compare_(compare) {}]==]
  [==[// liyu: the grammar component is selectable per translator name space, so one
// preset can opt into the character-trigram beam without touching every schema.
// `<name_space>/grammar/component` wins, then `grammar/component`, then the
// upstream default "grammar" (librime-octagram).
inline static Grammar* create_grammar(Config* config,
                                      const string& name_space) {
  string component = "grammar";
  if (config) {
    bool found = false;
    if (!name_space.empty()) {
      found = config->GetString(name_space + "/grammar/component", &component);
    }
    if (!found) {
      config->GetString("grammar/component", &component);
    }
  }
  if (auto* grammar = Grammar::Require(component)) {
    return grammar->Create(config);
  }
  LOG(WARNING) << "liyu: grammar component '" << component
               << "' is not registered";
  return nullptr;
}

Poet::Poet(const Language* language,
           Config* config,
           Compare compare,
           const string& name_space)
    : language_(language),
      grammar_(create_grammar(config, name_space)),
      compare_(compare) {}]==])

liyu_apply_source_edit(
  "${_liyu_rime_src}/script_translator.cc"
  "new Poet(language(), config, Poet::CompareWeight, name_space_)"
  [==[    poet_.reset(new Poet(language(), config));]==]
  [==[    poet_.reset(
        new Poet(language(), config, Poet::CompareWeight, name_space_));]==])
