// SPDX-FileCopyrightText: 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.liyu.ime.candidates

import androidx.recyclerview.widget.RecyclerView
import com.liyu.core.CandidateSelection

class CandidateViewHolder(
    val ui: CandidateItemUi,
) : RecyclerView.ViewHolder(ui.root) {
    var idx = -1
    var text = ""
    var comment = ""
    var candidateContext: com.liyu.core.CandidateContext? = null

    /** Non-null for locally produced candidates (symbol / current time / number association). */
    var directCommit: String? = null
        private set

    /** Memory key of an association row; the long-press menu deletes by this key. */
    var forgetKey: String? = null
        private set

    /** Which store [forgetKey] belongs to (number memory / word association). */
    var forgetFamily: CandidateForgetting.Family = CandidateForgetting.Family.NumberMemory
        private set
    var selection: CandidateSelection? = null
        private set

    val actionSelection: CandidateSelection? get() = ui.selectionForAction()

    /**
     * Guarded read of [directCommit] for the tap handler.
     *
     * Like [actionSelection], it resolves the binding of the row the finger
     * went down on, so a list update mid-press cannot commit a symbol the user
     * never saw.
     */
    val actionCommit: LocalCommit? get() = ui.directCommitForAction()

    fun bind(item: IndexedCandidate) {
        text = item.candidate.text
        comment = item.candidate.comment
        idx = item.index
        candidateContext = item.context
        directCommit = item.directCommit
        forgetKey = item.forgetKey
        forgetFamily = item.forgetFamily
        // A synthetic row has no engine index/context, so it must not build a
        // CandidateSelection: the tap goes through commitPanelText instead.
        selection = if (item.directCommit == null) {
            item.context?.let { CandidateSelection(item.index, text, it, comment = comment) }
        } else {
            null
        }
        ui.bindSelection(selection)
        ui.bindDirectCommit(LocalCommit.of(item))
    }
}
