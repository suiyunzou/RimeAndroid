package com.liyu.ime.smart

/** Letter geometry in dp; colors, bindings and the action/footer rows belong to our theme. */
object ReferenceQwertyGeometry {
    const val GAP_X = 4f

    /** Row gap; [ROW_GAP_DELTA] must move with it because stored heights encode it. */
    const val GAP_Y = 7f
    const val EDGE = 6.5f
    const val RADIUS = 8.5f
    const val ACTION_HEIGHT = 53f
    const val FOOTER_HEIGHT = 36f
    // The first reference build was 17 dp too tall across the three letter rows
    // on the target phone (162 px faces versus 146 px in the reference capture).
    const val HEIGHT_CALIBRATION = 17
    // A keycap is one row gap shorter than its pitch, so tightening the gap from
    // 11 dp to 7 dp makes a stored letter block render 12 dp taller: three rows
    // times the 4 dp each row gained. Heights saved before the change subtract it.
    const val ROW_GAP_DELTA = 12
    const val DEFAULT_BODY_HEIGHT = 212
    const val LEGACY_HEIGHT_DELTA = 25

    data class Cap(val left: Float, val width: Float)

    /** Row pitch: one letter row plus the shared action row, both ACTION_HEIGHT tall. */
    fun rowHeight(bodyHeight: Float) = (bodyHeight - ACTION_HEIGHT) / 3f

    /** Visible keycap face: the pitch minus the row gap the key view pads away. */
    fun capHeight(bodyHeight: Float) = rowHeight(bodyHeight) - GAP_Y

    // Interpret old values without overwriting preferences. Values saved from the
    // calibrated height page are already corrected and must not shrink again, but
    // every stored value predates the 7 dp row gap and loses ROW_GAP_DELTA.
    fun bodyHeight(calibrated: Int?, previousQwerty: Int?, legacy: Int?): Int =
        (calibrated?.minus(ROW_GAP_DELTA)
            ?: previousQwerty?.minus(HEIGHT_CALIBRATION + ROW_GAP_DELTA)
            ?: legacy?.plus(LEGACY_HEIGHT_DELTA - ROW_GAP_DELTA)
            ?: DEFAULT_BODY_HEIGHT).coerceIn(144, 320)

    // Spacers participate in the gap count, as in the reference layout. Row two
    // therefore has slightly narrower caps than row one, not just a half-key indent.
    fun row(width: Float, row: Int): List<Cap> {
        val inner = width - 2 * EDGE
        val unit = (inner - (if (row == 0) 9 else 10) * GAP_X - if (row == 2) 4 else 0) / 10f
        val weights = if (row == 2) listOf(1.5f) + List(7) { 1f } + 1.5f else List(if (row == 0) 10 else 9) { 1f }
        var x = EDGE + if (row == 1) unit / 2f + GAP_X else 0f
        return weights.mapIndexed { index, weight ->
            Cap(x, unit * weight).also {
                x += it.width + GAP_X
                if (row == 2 && index in listOf(0, 7)) x += 2f + GAP_X
            }
        }
    }
}
