// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.core

/** A schema's Return key must explicitly retain the native raw-commit contract. */
internal object RawInputCommitBinding {
    fun resolve(processors: List<String>, returnBinding: String?, boundKeys: List<String>): Int? {
        if ("express_editor" !in processors || "fluid_editor" in processors) return null
        if (returnBinding != null && returnBinding != "commit_raw_input") return null
        if (boundKeys.any { it.trim() == "Return" }) return null
        return 0xff0d
    }
}
