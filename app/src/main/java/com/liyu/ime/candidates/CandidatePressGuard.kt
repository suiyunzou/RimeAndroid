// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.candidates

/** A touch may select only its original binding; non-touch actions use the current binding. */
internal class CandidatePressGuard<T> {
    private var tracking = false
    private var rejected = false
    private var original: T? = null

    fun begin(binding: T?) {
        tracking = true
        original = binding
        rejected = binding == null
    }

    fun rebind(binding: T?) {
        if (tracking && binding != original) rejected = true
    }

    fun cancel() {
        if (tracking) rejected = true
    }

    fun resolve(current: T?): T? =
        if (!tracking) current else original.takeIf { !rejected && it == current }

    fun finish() {
        tracking = false
        rejected = false
        original = null
    }
}
