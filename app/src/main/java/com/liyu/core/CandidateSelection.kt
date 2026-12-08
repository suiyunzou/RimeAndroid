// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.core

import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.Candidates
import com.osfans.trime.core.CompositionProto

/** The exact candidate bound to the view the user tapped. */
data class CandidateSelection(
    val index: Int,
    val text: String,
    val context: CandidateContext,
    /** Non-null means [index] is local to this exact native page, not the bulk list. */
    val page: Candidates.Paged? = null,
    val comment: String? = null,
) {
    fun matches(composition: CompositionProto, schemaId: String, candidate: CandidateProto?): Boolean =
        index >= 0 && context.matches(composition, schemaId) && matchesCandidate(candidate)

    internal fun matchesCandidate(candidate: CandidateProto?): Boolean =
        candidate != null && candidate.text == text && (comment == null || candidate.comment == comment)

    fun matchesPage(composition: CompositionProto, schemaId: String, current: Candidates.Paged?): Boolean =
        page != null && current != null && page == current &&
            matches(composition, schemaId, current.candidates.getOrNull(index))
}
