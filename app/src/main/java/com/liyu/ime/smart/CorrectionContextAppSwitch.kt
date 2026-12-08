// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.smart

/**
 * Remembers the last valid editor package observed by the IME.
 *
 * The first valid binding only establishes a baseline. A later, different
 * package returns true so the caller can request one correction-context reset.
 * Repeated callbacks for the same package, nulls, blanks, and malformed
 * package names never request a reset or erase the last valid baseline.
 */
class CorrectionContextAppSwitch {
    private var lastPackageName: String? = null

    fun observe(packageName: CharSequence?): Boolean {
        val next = runCatching { packageName?.toString()?.trim().orEmpty() }
            .getOrElse { "" }
        if (next.isEmpty()) return false
        val previous = lastPackageName
        lastPackageName = next
        return previous != null && previous != next
    }
}
