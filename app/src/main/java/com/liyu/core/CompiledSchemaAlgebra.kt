// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.core

/** Reads librime's emitted format. Unexpected structures are rejected rather than partly compared. */
internal object CompiledSchemaAlgebra {
    fun read(yaml: String): List<String> {
        val all = yaml.lineSequence().toList()
        val root = all.indices.filter { all[it] == "speller:" }.singleOrNull()
        check(root != null) { "已部署方案缺少唯一 speller 段" }
        val section = all.drop(root + 1).takeWhile { it.isBlank() || it.first().isWhitespace() }
        val listed = section.indices.filter { section[it] == "  algebra:" || section[it] == "  algebra: []" }
        check(listed.size <= 1) { "已部署方案的拼写列表不唯一" }
        if (listed.isEmpty()) {
            check(section.none { it.startsWith("  algebra:") }) { "无法核验已部署方案的拼写列表" }
            return emptyList()
        }
        val index = listed.single()
        val entries = section.drop(index + 1).takeWhile { line ->
            line.isBlank() || line.indexOfFirst { !it.isWhitespace() } > 2
        }.filterNot(String::isBlank)
        check(section[index] != "  algebra: []" || entries.isEmpty()) { "已部署方案的空拼写列表有附项" }
        return entries.map { line ->
            check(line.startsWith("    - ")) { "无法核验已部署方案的拼写列表" }
            val value = line.substring(6)
            val raw = when {
                value.startsWith('"') && value.endsWith('"') -> value.substring(1, value.lastIndex)
                value.startsWith('\'') && value.endsWith('\'') -> value.substring(1, value.lastIndex)
                else -> value
            }
            check(raw.matches(Regex("[a-z]+/.+"))) { "无法核验已部署方案的拼写规则" }
            raw
        }
    }

    fun replacing(observed: List<String>, before: List<String>, after: List<String>): List<String> {
        val ordinary = observed.dropLast(before.size)
        check(observed.size >= before.size && observed.takeLast(before.size) == before) {
            "当前已部署方案与模糊音配置不一致，请先重新部署"
        }
        return ordinary + after
    }
}

internal fun requireLocalSchemaStorage(externalSync: Boolean, restoringOwnedWrite: Boolean = false) {
    check(!externalSync || restoringOwnedWrite) { "外部目录模式下只能查看模糊音设置" }
}
