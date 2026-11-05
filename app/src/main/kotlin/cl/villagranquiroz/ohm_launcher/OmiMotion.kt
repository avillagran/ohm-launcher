package cl.villagranquiroz.ohm_launcher

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Pure host-local pixel motion policy for the draggable Omi widget. */
internal object OmiMotionPolicy {
    const val MAX_SPEED_AVATAR_WIDTHS_PER_SECOND = 32.0
    const val DRAG_DAMPING_PER_SECOND = 0.5
    const val RESTITUTION = 0.72
    const val MAX_FRAME_SECONDS = 0.05
    const val SUBSTEP_SECONDS = 1.0 / 120.0
    const val REST_SPEED_AVATAR_WIDTHS_PER_SECOND = 0.12
    const val MAX_FLIGHT_SECONDS = 6.0

    fun bounds(parentWidth: Int, parentHeight: Int, viewWidth: Int, viewHeight: Int): OmiMotionBounds =
        OmiMotionBounds(
            axisBounds(parentWidth, viewWidth),
            axisBounds(parentHeight, viewHeight),
        )

    private fun axisBounds(parentSize: Int, viewSize: Int): OmiMotionAxisBounds {
        // Reflect at physical viewport edges; preserve fractional-center storage.
        val parent = parentSize.coerceAtLeast(0).toDouble()
        val view = viewSize.coerceAtLeast(0).toDouble()
        if (parent <= view || parent == 0.0) return OmiMotionAxisBounds(0.0, 0.0)
        val physicalMax = parent - view
        val minPosition = max(0.0, OmiDragPolicy.MIN * parent - view / 2.0)
        val maxPosition = min(physicalMax, OmiDragPolicy.MAX * parent - view / 2.0)
        if (maxPosition < minPosition) {
            val collapsed = (physicalMax / 2.0).coerceIn(0.0, physicalMax)
            return OmiMotionAxisBounds(collapsed, collapsed)
        }
        return OmiMotionAxisBounds(minPosition, maxPosition)
    }

    fun positionFromFraction(parentSize: Int, viewSize: Int, fraction: Double): Double {
        val axis = axisBounds(parentSize, viewSize)
        if (parentSize <= 0) return axis.min
        val center = OmiDragPolicy.run {
            if (fraction.isNaN() || fraction.isInfinite()) MIN else fraction.coerceIn(MIN, MAX)
        } * parentSize
        return (center - viewSize.coerceAtLeast(0) / 2.0).coerceIn(axis.min, axis.max)
    }

    fun fractionFromPosition(parentSize: Int, viewSize: Int, position: Double): Double {
        if (parentSize <= 0) return OmiDragPolicy.MIN
        val centerFraction = (position + viewSize.coerceAtLeast(0) / 2.0) / parentSize
        return OmiDragPolicy.clampX(centerFraction)
    }

    fun releaseVelocity(
        x: Double,
        y: Double,
        avatarWidthPx: Double,
        millisecondsSinceLastMovement: Long,
        animationsEnabled: Boolean,
    ): OmiMotionVelocity? {
        if (!animationsEnabled || millisecondsSinceLastMovement < 0L || millisecondsSinceLastMovement > 120L) return null
        val velocity = capVelocity(x, y, avatarWidthPx)
        val restSpeed = REST_SPEED_AVATAR_WIDTHS_PER_SECOND * avatarWidthPx.coerceAtLeast(0.0)
        return velocity.takeIf { hypot(it.x, it.y) >= restSpeed && hypot(it.x, it.y) > 0.0 }
    }

    fun capVelocity(x: Double, y: Double, avatarWidthPx: Double): OmiMotionVelocity {
        val safeX = x.takeIf(Double::isFinite) ?: 0.0
        val safeY = y.takeIf(Double::isFinite) ?: 0.0
        val width = avatarWidthPx.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val maxSpeed = MAX_SPEED_AVATAR_WIDTHS_PER_SECOND * width
        val speed = hypot(safeX, safeY)
        if (maxSpeed <= 0.0 || speed <= maxSpeed || speed == 0.0) return OmiMotionVelocity(safeX, safeY)
        val scale = maxSpeed / speed
        return OmiMotionVelocity(safeX * scale, safeY * scale)
    }

    fun clampPosition(state: OmiMotionState, bounds: OmiMotionBounds): OmiMotionState {
        val xIsFixed = bounds.x.max <= bounds.x.min
        val yIsFixed = bounds.y.max <= bounds.y.min
        return state.copy(
            x = state.x.coerceIn(bounds.x.min, bounds.x.max),
            y = state.y.coerceIn(bounds.y.min, bounds.y.max),
            velocityX = if (xIsFixed) 0.0 else state.velocityX,
            velocityY = if (yIsFixed) 0.0 else state.velocityY,
        )
    }

    /** Integrates a bounded frame in 1/120 s substeps, retaining wall overshoot. */
    fun advance(
        initial: OmiMotionState,
        bounds: OmiMotionBounds,
        dtSeconds: Double,
        avatarWidthPx: Double,
    ): OmiMotionSample {
        val state = clampPosition(initial, bounds)
        if (state.elapsedSeconds >= MAX_FLIGHT_SECONDS) return stopped(state)
        val frame = (dtSeconds.takeIf { it.isFinite() && it > 0.0 } ?: 0.0).coerceAtMost(MAX_FRAME_SECONDS)
        if (frame <= 0.0) return settledIfSlow(state, avatarWidthPx)
        val count = max(1, ceil(frame / SUBSTEP_SECONDS).toInt())
        val step = frame / count
        var x = state.x
        var y = state.y
        var vx = state.velocityX
        var vy = state.velocityY
        val damping = exp(-DRAG_DAMPING_PER_SECOND * step)
        repeat(count) {
            if (bounds.x.max <= bounds.x.min) {
                x = bounds.x.min
                vx = 0.0
            } else {
                vx *= damping
                val reflected = reflect(x + vx * step, vx, bounds.x)
                x = reflected.position
                vx = reflected.velocity
            }
            if (bounds.y.max <= bounds.y.min) {
                y = bounds.y.min
                vy = 0.0
            } else {
                vy *= damping
                val reflected = reflect(y + vy * step, vy, bounds.y)
                y = reflected.position
                vy = reflected.velocity
            }
        }
        val next = OmiMotionState(x, y, vx, vy, state.elapsedSeconds + frame)
        return if (next.elapsedSeconds >= MAX_FLIGHT_SECONDS) stopped(next) else settledIfSlow(next, avatarWidthPx)
    }

    private fun reflect(candidate: Double, incomingVelocity: Double, bounds: OmiMotionAxisBounds): OmiMotionAxisResult {
        var position = candidate
        var velocity = incomingVelocity
        var impacts = 0
        while (position < bounds.min || position > bounds.max) {
            if (position > bounds.max) {
                position = bounds.max - (position - bounds.max)
                velocity = -abs(velocity) * RESTITUTION
            } else {
                position = bounds.min + (bounds.min - position)
                velocity = abs(velocity) * RESTITUTION
            }
            impacts++
            if (impacts >= 256) return OmiMotionAxisResult(position.coerceIn(bounds.min, bounds.max), 0.0)
        }
        return OmiMotionAxisResult(position, velocity)
    }

    private fun settledIfSlow(state: OmiMotionState, avatarWidthPx: Double): OmiMotionSample {
        val restSpeed = REST_SPEED_AVATAR_WIDTHS_PER_SECOND * avatarWidthPx.coerceAtLeast(0.0)
        if (hypot(state.velocityX, state.velocityY) < restSpeed) return stopped(state)
        return OmiMotionSample(state, moving = true)
    }

    private fun stopped(state: OmiMotionState) =
        OmiMotionSample(state.copy(velocityX = 0.0, velocityY = 0.0), moving = false)
}

internal data class OmiMotionAxisBounds(val min: Double, val max: Double)
internal data class OmiMotionBounds(val x: OmiMotionAxisBounds, val y: OmiMotionAxisBounds) {
    val minX get() = x.min
    val maxX get() = x.max
    val minY get() = y.min
    val maxY get() = y.max

    constructor(minX: Double, maxX: Double, minY: Double, maxY: Double) : this(
        OmiMotionAxisBounds(minX, maxX), OmiMotionAxisBounds(minY, maxY),
    )
}
internal data class OmiMotionVelocity(val x: Double, val y: Double)
internal data class OmiMotionState(
    val x: Double,
    val y: Double,
    val velocityX: Double,
    val velocityY: Double,
    val elapsedSeconds: Double = 0.0,
)
internal data class OmiMotionSample(val state: OmiMotionState, val moving: Boolean)
private data class OmiMotionAxisResult(val position: Double, val velocity: Double)
