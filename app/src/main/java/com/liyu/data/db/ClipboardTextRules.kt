/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.data.db

import com.liyu.util.removeRegexSet

/** The existing rule language stays Kotlin/Java regular expressions, one expression per line. */
internal object ClipboardTextRules {
    fun parse(value: String): Set<Regex>? = runCatching {
        value.lineSequence().filter { it.isNotEmpty() }.map { Regex(it) }.toSet()
    }.getOrNull()

    fun findDuplicate(text: String, records: List<DatabaseBean>, rules: Set<Regex>): DatabaseBean? {
        val normalized = text.removeRegexSet(rules)
        return records.firstOrNull {
            it.type != DatabaseBean.BeanType.IMAGE && it.text?.removeRegexSet(rules) == normalized
        }
    }

    fun refreshed(existing: DatabaseBean, incoming: DatabaseBean): DatabaseBean = existing.copy(
        text = incoming.text, html = incoming.html, type = incoming.type, time = incoming.time,
    )
}
