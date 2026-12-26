package cl.villagranquiroz.ohm_launcher

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import kotlin.math.roundToInt

/** Persist a palette role rather than a color, so changing themes keeps the selection. */
object OmarchyWidgetTextColorPolicy {
    fun normalize(value: String?, palette: OmarchyThemePalette?): String? =
        value?.takeIf { it in palette?.colors.orEmpty() }
}

/** Shared color source for launcher chrome, floating tools, OWL widgets, and dialog windows. */
object OmarchyUiTheme {
    private var palette: OmarchyThemePalette? = null
    private var widgetTextRole: String? = null

    val currentPalette: OmarchyThemePalette? get() = palette

    fun apply(settings: LauncherSettings) {
        palette = OmarchyThemePalette.fromSettings(settings.raw)
        widgetTextRole = OmarchyWidgetTextColorPolicy.normalize(settings.widgetTextColorRole, palette)
    }

    fun widgetTextColor(fallback: Int): Int =
        widgetTextRole?.let { role -> palette?.color(role)?.let { runCatching { it.toColorInt() }.getOrNull() } }
            ?: fallback

    fun color(role: String, fallback: Int): Int =
        palette?.color(role)?.let { runCatching { it.toColorInt() }.getOrNull() } ?: fallback

    fun surfaceColor(fallback: Int = 0xFF24283B.toInt()): Int {
        val bg = color("background", 0xFF1A1B26.toInt())
        val raw = palette?.color("lighter_background")?.let { runCatching { it.toColorInt() }.getOrNull() }
        if (raw != null && raw != bg) return raw
        val fg = color("foreground", 0xFFC0CAF5.toInt())
        return if (palette != null) lerpColor(bg, fg, 0.08f) else fallback
    }

    /**
     * Readable secondary text color over [background]. In Omarchy themes `muted` is often a dark
     * border tone while `dark_foreground` is subtitle text; if neither has sufficient contrast we
     * blend [foreground] toward [background] so labels never vanish.
     */
    fun readableMuted(
        background: Int = color("background", 0xFF1A1B26.toInt()),
        foreground: Int = color("foreground", 0xFFC0CAF5.toInt()),
    ): Int {
        val opaqueBg = opaque(background)
        val opaqueFg = opaque(foreground)
        val candidates = listOfNotNull(
            palette?.color("dark_foreground")?.let { runCatching { it.toColorInt() }.getOrNull() },
            palette?.color("muted")?.let { runCatching { it.toColorInt() }.getOrNull() },
        )
        candidates.firstOrNull { contrastRatio(opaque(it), opaqueBg) >= 3.0 }?.let { return opaque(it) }
        return lerpColor(opaqueFg, opaqueBg, 0.35f)
    }

    fun borderColor(
        background: Int = color("background", 0xFF1A1B26.toInt()),
        foreground: Int = color("foreground", 0xFFC0CAF5.toInt()),
    ): Int {
        val opaqueBg = opaque(background)
        val opaqueFg = opaque(foreground)
        val raw = palette?.color("muted")?.let { runCatching { it.toColorInt() }.getOrNull() }
        if (raw != null && contrastRatio(opaque(raw), opaqueBg) >= 1.25) return opaque(raw)
        return lerpColor(opaqueFg, opaqueBg, 0.72f)
    }

    /** Resolves Omalauncher OWL palette roles against the active Omarchy theme with contrast guards. */
    fun owlColor(role: String): Int {
        val bg = color("background", 0xFF1A1B26.toInt())
        val fg = color("foreground", 0xFFC0CAF5.toInt())
        return when (role.lowercase()) {
            "background" -> bg
            "surface" -> surfaceColor(0xFF24283B.toInt())
            "foreground" -> fg
            "muted" -> readableMuted(bg, fg)
            "border" -> borderColor(bg, fg)
            "accent" -> color("accent", 0xFF7AA2F7.toInt())
            "red" -> color("red", color("urgent", 0xFFF7768E.toInt()))
            "green" -> color("green", 0xFF9ECE6A.toInt())
            "yellow" -> color("yellow", 0xFFE0AF68.toInt())
            "blue" -> color("blue", color("accent", 0xFF7AA2F7.toInt()))
            "cyan" -> color("cyan", 0xFF7DCFFF.toInt())
            "magenta", "purple" -> color("magenta", color("purple", 0xFFBB9AF7.toInt()))
            "orange" -> color("orange", color("yellow", 0xFFFF9E64.toInt()))
            else -> color(role, fg)
        }
    }

    fun contrastRatio(a: Int, b: Int): Double = ColorUtils.calculateContrast(opaque(a), opaque(b))

    fun lerpColor(from: Int, to: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t).roundToInt().coerceIn(0, 255)
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * t).roundToInt().coerceIn(0, 255)
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * t).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).roundToInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    private fun opaque(color: Int): Int = color or (0xFF shl 24)
}
