package cl.villagranquiroz.ohm_launcher

/**
 * Flat "activity" list across connectors: Herdr agents and t3 threads merged
 * and sorted by last activity descending.
 *
 * Honest approximations, kept explicit:
 * - t3 threads carry `updatedAt` from the server (epoch; seconds or millis —
 *   normalized here). 0 means unknown.
 * - Herdr's catalog has no wall time (only a monotonic seq), so the panel
 *   stamps the local wall time of the last snapshot fetch per agent. That is
 *   "when we last saw it", not "when it last changed".
 */
internal object OmiFlatList {
    /** Epoch seconds (small values) are promoted to millis; 0/negative stay. */
    fun normalizeEpoch(value: Long): Long =
        if (value in 1..9_999_999_999L) value * 1000L else value

    /**
     * Merge Herdr and t3 entries as (payload, lastActivityMillis) pairs and
     * sort by activity descending. The sort is stable: on ties (e.g. both
     * unknown/0) Herdr entries keep their order before t3 ones.
     */
    fun <P> mergeByActivity(herdr: List<Pair<P, Long>>, t3: List<Pair<P, Long>>): List<Pair<P, Long>> =
        (herdr + t3).sortedByDescending { it.second }
}
