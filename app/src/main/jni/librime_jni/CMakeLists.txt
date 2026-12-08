# SPDX-FileCopyrightText: 2015 - 2024 Rime community
#
# SPDX-License-Identifier: GPL-3.0-or-later

find_package(Opencc REQUIRED)

# 原生目标的源文件按目录收集。aux_source_directory 不带 CONFIGURE_DEPENDS，新增
# 源文件后必须让 CMake 重新 configure 一次（改本文件的任何内容即可触发），否则
# 新文件不进编译单元、链接期才以未定义符号暴露。candidate_pool.cc 与
# linear_scorer.cc 是纯 C++17（不依赖 librime），因此也可以单独拿到宿主上编译
# 做语义回归。
# 2026-12-03: number_memory_{processor,translator}.cc 与 core/number_memory.cc
# 就是这样进来的；本次改动顺带触发一次 reconfigure。
# 2026-12-08: local_rules 三件套（core/local_rules.cc、
# processors/local_rule_processor.cc、segmentors/local_rule_segmentor.cc、
# translators/local_rule_translator.cc）同样靠上面这行目录收集进来；改本文件
# 是为了让 CMake 重新 configure，否则新源文件不会进编译单元。
aux_source_directory(. RIME_JNI_SOURCES)
aux_source_directory(liyu_plugin LIYU_PLUGIN_ROOT_SOURCES)
aux_source_directory(liyu_plugin/core LIYU_PLUGIN_CORE_SOURCES)
aux_source_directory(liyu_plugin/filters LIYU_PLUGIN_FILTER_SOURCES)
aux_source_directory(liyu_plugin/grammar LIYU_PLUGIN_GRAMMAR_SOURCES)
aux_source_directory(liyu_plugin/translators LIYU_PLUGIN_TRANSLATOR_SOURCES)
aux_source_directory(liyu_plugin/processors LIYU_PLUGIN_PROCESSOR_SOURCES)
aux_source_directory(liyu_plugin/segmentors LIYU_PLUGIN_SEGMENTOR_SOURCES)
add_library(rime_jni SHARED
  ${RIME_JNI_SOURCES}
  ${LIYU_PLUGIN_ROOT_SOURCES}
  ${LIYU_PLUGIN_CORE_SOURCES}
  ${LIYU_PLUGIN_FILTER_SOURCES}
  ${LIYU_PLUGIN_GRAMMAR_SOURCES}
  ${LIYU_PLUGIN_TRANSLATOR_SOURCES}
  ${LIYU_PLUGIN_PROCESSOR_SOURCES}
  ${LIYU_PLUGIN_SEGMENTOR_SOURCES}
)
target_link_libraries(rime_jni rime-static ${Opencc_LIBRARY})
# Keep the shipped library reproducible: no absolute build paths in .rodata.
target_compile_options(
  rime_jni PRIVATE
  "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=.")
target_include_directories(rime_jni PRIVATE
  "${CMAKE_CURRENT_SOURCE_DIR}/liyu_plugin"
  "${CMAKE_BINARY_DIR}/librime/src"
  "${CMAKE_SOURCE_DIR}/librime/src"
  "${Opencc_INCLUDE_PATH}"
)
