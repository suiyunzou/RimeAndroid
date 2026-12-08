// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.core

import com.osfans.trime.core.CompositionProto

/**
 * Monotonic response identity shared by the publisher ([Rime]) and the keyboard renderer.
 *
 * The publisher stores the id of the response whose composition is currently on screen;
 * every candidate page carries the id of the response it was built from. A page may be
 * painted only while the two agree.
 *
 * The id is a value, so it survives the publisher replacing its cached composition object
 * for the same response — which the inline preedit modes do on every response — while a
 * page from an older response is still rejected.
 */
class CandidateDisplayStamp {
    /** Response whose composition is on screen; [UNBOUND] while nothing is bound. */
    @Volatile
    internal var responseId: Long = UNBOUND

    companion object {
        /** No response is bound to the screen (mode tip, cleared lineage). */
        const val UNBOUND = 0L
    }
}

/**
 * A UI candidate page belongs to one emitted response, not just equal pinyin.
 *
 * [matches] keeps the original object identity check: it answers "is the exact composition
 * object I saw still the live one", which is what validates a tap or a long-press action.
 * The page gate for painting uses [isCurrentPage], because the cached composition object
 * changes on every response even when the response itself is unchanged.
 */
class CandidateContext(
    val composition: CompositionProto,
    val schemaId: String,
    internal val appendedInput: String? = null,
    internal val appendGeneration: Long = 0L,
    internal val stamp: CandidateDisplayStamp? = null,
    internal val responseId: Long = CandidateDisplayStamp.UNBOUND,
) {
    fun matches(composition: CompositionProto, schemaId: String): Boolean =
        this.composition === composition && this.schemaId == schemaId

    /**
     * True while the screen still shows the response this page was built from.
     *
     * A page is stale once the engine published a newer response (the user typed on, the
     * caret moved, the page flipped) and while no response is bound at all (ASCII mode tip,
     * invalidated candidate lineage).
     */
    fun isCurrentPage(): Boolean =
        stamp != null && responseId != CandidateDisplayStamp.UNBOUND && stamp.responseId == responseId
}
