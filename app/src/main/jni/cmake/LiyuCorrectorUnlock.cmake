# SPDX-FileCopyrightText: 2026 RimeAndroid contributors
# SPDX-License-Identifier: GPL-3.0-or-later
#
# One idempotent source edit for the vendored librime tree.
#
# WHY
#   `EditDistanceCorrector::ToleranceSearch` reads `jump_pos[max_match]` with
#   `max_match == key_len` while `jump_pos` holds `key_len` entries, so that read
#   is one past the end of a `vector<size_t>`.  The code sits inside upstream's
#   `#if 0` around `EditDistanceCorrector`, so today it is unreachable; the fix is
#   kept as insurance for a real upstream bug, not as a feature switch.  This is
#   the only difference between the built tree and the pinned upstream revision.
#
# WHAT
#   `vector<size_t> jump_pos(key_len);` becomes
#   `vector<size_t> jump_pos(key_len + 1, 0);`.
#
# HOW
#   `librime/` is fetched by scripts/fetch-native-sources.ps1 and is not tracked
#   by git, so the edit can only live in the build.  It is anchored on one exact
#   upstream snippet and fails the configure when the anchor is missing or
#   ambiguous, so bumping the pinned commit surfaces the divergence instead of
#   silently dropping the fix.  A marker makes a repeated configure a no-op.
#
# See docs/BUILD.md ("原生库构建") for the policy this follows.

# Replace exactly one upstream line. `marker` is a string that only exists after
# the edit; its presence means this step already ran.
function(liyu_edit file marker old new)
  if(NOT EXISTS "${file}")
    message(FATAL_ERROR "liyu corrector: missing file ${file}")
  endif()
  file(READ "${file}" content)
  string(FIND "${content}" "${marker}" patched)
  if(NOT patched EQUAL -1)
    message(STATUS "liyu corrector: ${file} already edited")
    return()
  endif()
  string(FIND "${content}" "${old}" first)
  if(first EQUAL -1)
    message(FATAL_ERROR
      "liyu corrector: anchor missing in ${file}. The pinned librime revision "
      "no longer matches this edit; update ${CMAKE_CURRENT_LIST_FILE}.\n"
      "anchor: ${old}")
  endif()
  string(FIND "${content}" "${old}" last REVERSE)
  if(NOT last EQUAL first)
    message(FATAL_ERROR
      "liyu corrector: anchor is not unique in ${file} (${first} and ${last}).")
  endif()
  string(REPLACE "${old}" "${new}" updated "${content}")
  file(WRITE "${file}" "${updated}")
  message(STATUS "liyu corrector: ${file}")
endfunction()

set(_liyu_dict_src "${CMAKE_SOURCE_DIR}/librime/src/rime/dict")

# `EditDistanceCorrector::ToleranceSearch`: `jump_pos[max_match]` is read with
# `max_match == key_len` while the vector has `key_len` entries.
liyu_edit(
  "${_liyu_dict_src}/corrector.cc"
  "liyu: del_pos runs up to max_match"
  "  vector<size_t> jump_pos(key_len);"
  "  vector<size_t> jump_pos(key_len + 1, 0);  // liyu: del_pos runs up to max_match == key_len.")
