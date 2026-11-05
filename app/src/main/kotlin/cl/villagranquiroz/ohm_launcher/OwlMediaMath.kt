package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*

/**
 * Pure (JVM-testable) layout and drawing math for [OwlMediaModule]. Semantics follow Omalauncher's
 * render/Render.kt and runtime/WidgetImages.kt (Simon Schubert and contributors, MIT).
 */
internal object OwlMediaMath {
    const val MAX_IMAGE_BYTES = 8 shl 20

    /** Where an `Image.src` points. */
    sealed interface Source {
        data class Remote(val url: String) : Source
        data class Asset(val name: String) : Source
        data class App(val packageName: String) : Source
        /** A launcher icon key; Ohm maps it to an app icon when it names a package. */
        data class Icon(val key: String) : Source
        /** Album art, guest paths and anything else Ohm cannot show: nothing is drawn. */
        data object None : Source
    }

    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

    fun source(src: String?): Source {
        val s = src?.trim().orEmpty()
        return when {
            s.isEmpty() -> Source.None
            s.startsWith("https://", ignoreCase = true) || s.startsWith("http://", ignoreCase = true) ->
                if (s.length > 4096) Source.None else Source.Remote(s)
            s.startsWith("asset:") -> s.removePrefix("asset:").takeIf { it.isNotBlank() }?.let { Source.Asset(it) } ?: Source.None
            s.startsWith("app:") -> s.removePrefix("app:").takeIf { PACKAGE.matches(it) }?.let { Source.App(it) } ?: Source.None
            s.startsWith("icon:") -> s.removePrefix("icon:").takeIf { it.isNotBlank() }?.let { Source.Icon(it) } ?: Source.None
            else -> Source.None
        }
    }

    /** The package an `icon:` key names (`pkg` or `pkg/activity`), if any. */
    fun iconPackage(key: String): String? = key.substringBefore('/').takeIf { PACKAGE.matches(it) }

    /** Largest power-of-two sample that still keeps the decoded image at least [targetW]×[targetH]. */
    fun sampleSize(width: Int, height: Int, targetW: Int, targetH: Int, maxPixels: Long = 8_000_000L): Int {
        if (width <= 0 || height <= 0) return 1
        val tw = targetW.coerceAtLeast(1)
        val th = targetH.coerceAtLeast(1)
        var sample = 1
        while (width / (sample * 2) >= tw && height / (sample * 2) >= th) sample *= 2
        while ((width.toLong() / sample) * (height.toLong() / sample) > maxPixels) sample *= 2
        return sample
    }

    // ---- Grid ------------------------------------------------------------------------------------

    fun gridColumns(value: Value?): Int = (value?.num()?.takeIf { it.isFinite() } ?: 2.0).toInt().coerceIn(1, 12)

    /** Width of one cell: the row less its gaps, shared equally. */
    fun gridCell(width: Int, columns: Int, gap: Int): Int = ((width - gap * (columns - 1)) / columns).coerceAtLeast(0)

    /** Height of each row of [heights] laid out [columns] per row. */
    fun gridRows(heights: List<Int>, columns: Int): List<Int> = heights.chunked(columns).map { it.max() }

    fun gridHeight(rows: List<Int>, gap: Int): Int = rows.sum() + gap * (rows.size - 1).coerceAtLeast(0)

    // ---- Flow ------------------------------------------------------------------------------------

    /** Splits items of [widths] into lines no wider than [maxWidth]; each line holds at least one item. */
    fun flowLines(widths: List<Int>, maxWidth: Int, gap: Int): List<IntRange> {
        val lines = mutableListOf<IntRange>()
        var start = 0
        var used = 0
        widths.forEachIndexed { i, w ->
            if (i > start && used + gap + w > maxWidth) {
                lines += start until i
                start = i
                used = w
            } else {
                used = if (i == start) w else used + gap + w
            }
        }
        if (start < widths.size) lines += start until widths.size
        return lines
    }

    /** X offsets for one line's items in [available] width, by `justify` (start/center/end/space*). */
    fun justify(widths: List<Int>, available: Int, gap: Int, justify: String?): IntArray {
        val n = widths.size
        if (n == 0) return IntArray(0)
        val content = widths.sum() + gap * (n - 1)
        val free = (available - content).coerceAtLeast(0)
        var x: Float
        var step = gap.toFloat()
        when (justify) {
            "center" -> x = free / 2f
            "end" -> x = free.toFloat()
            "spaceBetween" -> { x = 0f; if (n > 1) step += free.toFloat() / (n - 1) }
            "spaceAround" -> { val s = free.toFloat() / n; x = s / 2; step += s }
            "spaceEvenly" -> { val s = free.toFloat() / (n + 1); x = s; step += s }
            else -> x = 0f
        }
        return IntArray(n) { i -> x.toInt().also { x += widths[i] + step } }
    }

    // ---- Sparkline ---------------------------------------------------------------------------------

    fun sparkValues(value: Value?): List<Double> = if (value == null || value == Null) emptyList()
    else runCatching { Builtins.iterable(value) }.getOrDefault(emptyList()).take(OwlWidgetRuntime.MAX_LIST)
        .mapNotNull { it.num()?.takeIf(Double::isFinite) }

    /** [lo, hi]: min defaults to 0; an automatic max leaves 15% headroom above the peak. */
    fun sparkRange(points: List<Double>, min: Double?, max: Double?): Pair<Double, Double> {
        val lo = min?.takeIf { it.isFinite() } ?: 0.0
        val peak = points.maxOrNull() ?: lo
        val hi = max?.takeIf { it.isFinite() } ?: (lo + (peak - lo) * 1.15).coerceAtLeast(lo + 1)
        return lo to hi
    }

    /** x,y pairs across [width]×[height]; values outside [lo, hi] are clamped to the edges. */
    fun sparkPoints(points: List<Double>, width: Float, height: Float, lo: Double, hi: Double): FloatArray {
        if (points.size < 2) return FloatArray(0)
        val span = (hi - lo).takeIf { it > 0 } ?: 1.0
        val out = FloatArray(points.size * 2)
        points.forEachIndexed { i, v ->
            out[i * 2] = width * i / (points.size - 1)
            out[i * 2 + 1] = (height * (1 - ((v - lo) / span).coerceIn(0.0, 1.0))).toFloat()
        }
        return out
    }
}
