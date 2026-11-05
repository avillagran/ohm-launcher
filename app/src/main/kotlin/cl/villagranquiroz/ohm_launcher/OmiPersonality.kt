package cl.villagranquiroz.ohm_launcher

/** Deliberately small, count-only Omi attention behavior; it reads no Herdr state. */
internal object OmiPersonalityPolicy {
    const val GLANCE_PERIOD_MS = 5_000L
    const val GLANCE_DURATION_MS = 600L
    const val BLUSH_PERIOD_MS = 12_000L
    const val BLUSH_DURATION_MS = 2_000L

    fun stateAt(nowMs: Long, pendingSinceMs: Long, badgeStyle: String, pendingCount: Int): OmiMood {
        if (!OmiBadgePolicy.visible(OmiBadgePolicy.normalize(badgeStyle), pendingCount)) return OmiMood.NEUTRAL
        val elapsed = (nowMs - pendingSinceMs).coerceAtLeast(0L)
        val blush = elapsed >= BLUSH_PERIOD_MS && elapsed % BLUSH_PERIOD_MS < BLUSH_DURATION_MS
        if (blush) return OmiMood.BLUSH
        val glance = elapsed >= GLANCE_PERIOD_MS && elapsed % GLANCE_PERIOD_MS < GLANCE_DURATION_MS
        return if (glance) OmiMood.GLANCE else OmiMood.NEUTRAL
    }

    /** Returns the next state boundary so the view can use a sparse timer. */
    fun nextTransitionAt(
        nowMs: Long,
        pendingSinceMs: Long,
        badgeStyle: String,
        pendingCount: Int,
    ): Long? {
        if (!OmiBadgePolicy.visible(OmiBadgePolicy.normalize(badgeStyle), pendingCount)) return null
        val elapsed = (nowMs - pendingSinceMs).coerceAtLeast(0L)
        val candidates = ArrayList<Long>(8)
        addNextCycleBoundaries(candidates, elapsed, GLANCE_PERIOD_MS, GLANCE_DURATION_MS, includeInitial = false)
        addNextCycleBoundaries(candidates, elapsed, BLUSH_PERIOD_MS, BLUSH_DURATION_MS, includeInitial = false)
        val nextElapsed = candidates.minOrNull() ?: return null
        return if (pendingSinceMs > Long.MAX_VALUE - nextElapsed) Long.MAX_VALUE else pendingSinceMs + nextElapsed
    }

    private fun addNextCycleBoundaries(
        result: MutableList<Long>,
        elapsed: Long,
        period: Long,
        duration: Long,
        includeInitial: Boolean,
    ) {
        val cycle = elapsed / period
        for (n in cycle..(cycle + 1)) {
            if (n == 0L && !includeInitial) continue
            val start = n * period
            val end = start + duration
            if (start > elapsed) result += start
            if (end > elapsed) result += end
        }
    }
}

internal enum class OmiMood { NEUTRAL, GLANCE, BLUSH }
