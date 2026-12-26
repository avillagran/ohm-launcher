package cl.villagranquiroz.ohm_launcher

/** Feature switch to hide Omi UI without removing its underlying code. */
internal object OmiFeaturePolicy {
    const val ENABLED = false
}

/** Omi badge style resolution and count text. */
internal object OmiBadgePolicy {
    const val STYLE_BALLOON = "balloon"
    const val STYLE_DOT = "dot"
    const val STYLE_NONE = "none"
    private val styles = setOf(STYLE_BALLOON, STYLE_DOT, STYLE_NONE)

    fun normalize(raw: String?): String = raw?.takeIf { it in styles } ?: STYLE_BALLOON

    fun visible(style: String, pending: Int): Boolean =
        pending > 0 && normalize(style) != STYLE_NONE

    fun text(style: String, pending: Int): String =
        if (normalize(style) != STYLE_BALLOON || pending <= 0) "" else if (pending > 9) "9+" else pending.toString()
}

/** Omi widget fractional position (0..1 of the launcher surface) clamped on screen. */
internal object OmiDragPolicy {
    const val MIN = 0.0
    const val MAX = 1.0

    private fun clamp(value: Double): Double =
        if (value.isNaN() || value.isInfinite()) MIN else value.coerceIn(MIN, MAX)

    fun clampX(value: Double): Double = clamp(value)
    fun clampY(value: Double): Double = clamp(value)
}
