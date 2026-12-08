/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.liyu.data.theme

/**
 * The color-scheme rows a picker shows, and which of them is currently checked.
 *
 * A theme may declare more than one scheme under the same display name. The
 * shipped theme does: `default` is the entry carrying the day/night links and
 * `reference_light` is its light variant, and both are named 「ios风格·浅色」.
 * Laying `preset_color_schemes` out directly therefore lists that name twice, so
 * the duplicate is in the list construction — not in the resource — and it is
 * resolved here once instead of in every picker.
 */
object ColorSchemeChoices {
    /**
     * Visible schemes as `id to display name`, keeping the first scheme that
     * declares a name. A scheme without a name falls back to its id, which is
     * unique, so unnamed schemes are never merged.
     */
    fun of(schemes: PresetColorSchemes): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(schemes.size)
        val seenNames = HashSet<String>(schemes.size)
        schemes.forEach { (id, scheme) ->
            val name = scheme["name"]?.takeIf { it.isNotBlank() } ?: id
            if (seenNames.add(name)) out.add(id to name)
        }
        return out
    }

    /**
     * Index of [selectedId] in [choices].
     *
     * The id wins when it is still listed. When that id was merged into a
     * same-named scheme, the row carrying the same name is checked instead, so
     * a light variant deduplicated in favour of `default` still shows a tick.
     * Returns 0 when nothing matches: an empty selection would hide which
     * scheme is in effect, and every theme declares at least one.
     */
    fun indexOf(
        choices: List<Pair<String, String>>,
        schemes: PresetColorSchemes,
        selectedId: String,
    ): Int {
        choices.indexOfFirst { it.first == selectedId }.takeIf { it >= 0 }?.let { return it }
        val selectedName = schemes[selectedId]?.get("name")?.takeIf { it.isNotBlank() }
        if (selectedName != null) {
            choices.indexOfFirst { it.second == selectedName }.takeIf { it >= 0 }?.let { return it }
        }
        return 0
    }
}
