// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

object SpaceKeyLabel {
    const val SIMPLIFIED = "简"
    const val TRADITIONAL = "繁"
    const val ENGLISH = "EN"

    data class ScriptChange(val schemaId: String, val traditional: Boolean)

    // The Rime dispatcher publishes confirmed state. Pending changes belong to
    // the UI thread and give immediate feedback while ordered key jobs drain.
    @Volatile private var confirmed = ScriptChange(".default", false)
    private var pending: ScriptChange? = null

    fun confirm(schemaId: String, traditional: Boolean) {
        confirmed = ScriptChange(schemaId, traditional)
    }

    fun beginToggle(schemaId: String): ScriptChange? {
        if (SmartLanguageOptions.optionName(schemaId) == null) return null
        return ScriptChange(schemaId, !current().traditional).also { pending = it }
    }

    fun finish(change: ScriptChange) {
        if (pending === change) pending = null
    }

    private fun current(): ScriptChange {
        val snapshot = confirmed
        return pending?.takeIf { it.schemaId == snapshot.schemaId } ?: snapshot
    }

    fun script(): String = if (current().traditional) TRADITIONAL else SIMPLIFIED

    fun of(asciiMode: Boolean): String = if (asciiMode) ENGLISH else script()
}
