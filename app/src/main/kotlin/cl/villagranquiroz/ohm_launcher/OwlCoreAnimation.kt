package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * `animate prop: tween(…)` / `spring(…)` as a plain curve, free of Android so it can be tested on the JVM. Semantics
 * (defaults, easings, which props animate) follow Omalauncher's render/Props.kt (Simon Schubert and contributors, MIT);
 * OwlWidgetView drives the curve with a ValueAnimator.
 */
internal sealed class OwlAnimSpec {
    /** How long the animation runs, in ms. */
    abstract val durationMillis: Long

    /** Progress at [fraction] (0..1) of [durationMillis]: 0 at the start, exactly 1 at the end; a spring may overshoot. */
    abstract fun at(fraction: Float): Float

    data class Tween(override val durationMillis: Long, val easing: String) : OwlAnimSpec() {
        private val curve = when (easing) {
            "linear" -> null
            "in" -> CubicBezier(0.4, 0.0, 1.0, 1.0)
            "out" -> CubicBezier(0.0, 0.0, 0.2, 1.0)
            else -> CubicBezier(0.4, 0.0, 0.2, 1.0) // "ease": Material's fast-out-slow-in
        }

        override fun at(fraction: Float): Float {
            val f = fraction.coerceIn(0f, 1f)
            return curve?.y(f.toDouble())?.toFloat() ?: f
        }
    }

    /** A unit spring released at rest; mass 1, as Compose's spring(dampingRatio, stiffness). */
    data class Spring(val damping: Double, val stiffness: Double) : OwlAnimSpec() {
        private val omega = sqrt(stiffness)
        override val durationMillis: Long = settleMillis(damping, omega)

        override fun at(fraction: Float): Float {
            if (fraction >= 1f) return 1f
            if (fraction <= 0f) return 0f
            return position(fraction * durationMillis / 1000.0, damping, omega).toFloat()
        }
    }

    companion object {
        /** Props an `animate` may name (upstream ANIMATABLE). */
        val ANIMATABLE = setOf("opacity", "rotation", "scale", "offset", "value", "color", "background")

        private const val MAX_MILLIS = 60_000L
        private const val MAX_SPRING_MILLIS = 3_000L

        /** Upstream's spec(): an object whose type is "tween" is a tween; anything else is a spring with defaults. */
        fun parse(value: Value?): OwlAnimSpec {
            val fields = (value as? Obj)?.fields.orEmpty()
            return if (fields["type"]?.toString() == "tween") {
                val seconds = fields["duration"]?.num()?.takeIf { it.isFinite() } ?: 0.3
                Tween((seconds * 1000).roundToInt().toLong().coerceIn(0, MAX_MILLIS), fields["easing"]?.toString() ?: "ease")
            } else {
                Spring(
                    fields["damping"]?.num()?.takeIf { it >= 0 && it.isFinite() } ?: 0.6,
                    fields["stiffness"]?.num()?.takeIf { it > 0 && it.isFinite() } ?: 300.0,
                )
            }
        }

        /** Displacement towards 1 of a spring released at 0 with no speed, [t] seconds on. */
        fun position(t: Double, zeta: Double, omega: Double): Double = when {
            zeta < 1.0 -> {
                val wd = omega * sqrt(1 - zeta * zeta)
                1 - exp(-zeta * omega * t) * (cos(wd * t) + zeta * omega / wd * sin(wd * t))
            }
            zeta == 1.0 -> 1 - exp(-omega * t) * (1 + omega * t)
            else -> {
                val root = sqrt(zeta * zeta - 1)
                val r1 = -omega * (zeta - root)
                val r2 = -omega * (zeta + root)
                1 - (r2 * exp(r1 * t) - r1 * exp(r2 * t)) / (r2 - r1)
            }
        }

        /** When the spring stays within 0.1% of rest; an undamped one stops after [MAX_SPRING_MILLIS]. */
        private fun settleMillis(zeta: Double, omega: Double): Long {
            val decay = when {
                zeta < 1.0 -> zeta * omega
                else -> omega * (zeta - sqrt(zeta * zeta - 1)).coerceAtLeast(1e-9)
            }
            if (decay <= 1e-9) return MAX_SPRING_MILLIS
            val amplitude = if (zeta < 1.0) sqrt(1 + zeta * zeta / (1 - zeta * zeta)) else 2.0
            val seconds = ln(1000 * amplitude) / decay
            return (seconds * 1000).toLong().coerceIn(50L, MAX_SPRING_MILLIS)
        }

        /** ARGB between [from] and [to] at [f]; overshoot is clamped so a channel never wraps. */
        fun lerpColor(from: Int, to: Int, f: Float): Int {
            fun channel(shift: Int): Int {
                val a = (from ushr shift) and 0xFF
                val b = (to ushr shift) and 0xFF
                return (a + (b - a) * f).roundToInt().coerceIn(0, 255) shl shift
            }
            return channel(24) or channel(16) or channel(8) or channel(0)
        }

        fun lerp(from: Float, to: Float, f: Float): Float = from + (to - from) * f
    }

    /** CSS-style cubic Bézier easing from (0,0) to (1,1). */
    class CubicBezier(private val x1: Double, private val y1: Double, private val x2: Double, private val y2: Double) {
        private fun bez(t: Double, a: Double, b: Double): Double {
            val u = 1 - t
            return 3 * u * u * t * a + 3 * u * t * t * b + t * t * t
        }

        /** The curve's y where its x is [x], found by bisection (monotone in x for valid control points). */
        fun y(x: Double): Double {
            if (x <= 0) return 0.0
            if (x >= 1) return 1.0
            var lo = 0.0
            var hi = 1.0
            var t = x
            repeat(40) {
                val v = bez(t, x1, x2)
                if (abs(v - x) < 1e-6) return bez(t, y1, y2)
                if (v < x) lo = t else hi = t
                t = (lo + hi) / 2
            }
            return bez(t, y1, y2)
        }
    }
}
