// SPDX-License-Identifier: GPL-3.0-or-later
package com.liyu.ime.keyboard

import com.liyu.ime.smart.NumberPageLayout

internal object KeyboardLanguagePolicy {
    /** 普通页：切进切出都保持用户当前语言；数字页的两种形态都算在内。 */
    private val ordinaryPages = setOf("default", "qwerty") + NumberPageLayout.numericKeyboardIds

    fun preservePageLanguage(referenceTheme: Boolean, forcedAsciiEditor: Boolean,
        previous: String, target: String, resetAsciiMode: Boolean, sameEditor: Boolean): Boolean {
        if (!referenceTheme || forcedAsciiEditor) return false
        // Preserve the established reference-number-page behavior, for both number-page shapes.
        if (NumberPageLayout.isNumericKeyboardId(target)) return true
        return sameEditor && !resetAsciiMode && previous in ordinaryPages &&
            target in ordinaryPages
    }
}
