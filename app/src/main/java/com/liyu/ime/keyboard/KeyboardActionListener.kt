/*
 * SPDX-FileCopyrightText: 2015 - 2024 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.ime.keyboard

interface KeyboardActionListener {
    /** Native keyboard tools, independent from theme scripting. */
    fun onSmartAction(action: String) {}
    fun showGlideCandidates(candidates: List<com.liyu.ime.smart.GlideDecoder.Candidate>, onChoose: (com.liyu.ime.smart.GlideDecoder.Candidate) -> Unit) {}
    fun clearGlideCandidates() {}
    /**
     * Called when the user presses a key. This is sent before the [.onKey] is called. For
     * keys that repeat, this is only called once.
     *
     * @param keyEventCode the unicode of the key being pressed. If the touch is not on a valid key,
     * the value will be zero.
     */
    fun onPress(keyEventCode: Int)

    fun onAction(action: KeyAction)

    /**
     * A plain touchscreen tap with one possible adjacent letter.
     *
     * [alternateKeyCode] is the adjacent letter key the touch point was nearest to.
     * [substitute] is true only when the touch layer has already decided that the
     * adjacent key owns this tap (the finger landed on the shared key boundary), so
     * the adjacent letter must be the letter that is actually typed and the original
     * key becomes its correction hint.
     * [edgeCost] is how suspicious that letter is, in hundredths of one repair
     * point (1..100); 0 means no evidence. It travels with [alternateKeyCode] and
     * never changes which letter is typed.
     */
    fun onEdgeTap(
        action: KeyAction,
        alternateKeyCode: Int,
        substitute: Boolean = false,
        edgeCost: Int = 0,
    ) = onAction(action)

    /**
     * Send a key press to the listener.
     *
     * @param keyEventCode this is the key that was pressed
     * @param metaState the Android modifier flags for the key event.
     */
    fun onKey(
        keyEventCode: Int,
        metaState: Int,
    )

    /**
     * Sends a sequence of characters to the listener.
     *
     * @param input the sequence of characters to be displayed.
     */
    fun onText(input: String)
}
