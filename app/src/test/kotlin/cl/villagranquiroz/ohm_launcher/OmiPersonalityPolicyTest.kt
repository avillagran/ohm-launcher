package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class OmiPersonalityPolicyTest {
    @Test
    fun attentionGlancesAtBadgeThenReturnsToNeutral() {
        assertEquals(
            OmiMood.NEUTRAL,
            OmiPersonalityPolicy.stateAt(4_999L, 0L, "balloon", 2),
        )
        assertEquals(
            OmiMood.GLANCE,
            OmiPersonalityPolicy.stateAt(5_000L, 0L, "balloon", 2),
        )
        assertEquals(
            OmiMood.NEUTRAL,
            OmiPersonalityPolicy.stateAt(5_600L, 0L, "balloon", 2),
        )
    }

    @Test
    fun persistentPendingAttentionBlushesForTwoSecondsNoMoreOftenThanEveryTwelve() {
        assertEquals(OmiMood.NEUTRAL, OmiPersonalityPolicy.stateAt(11_999L, 0L, "balloon", 1))
        assertEquals(OmiMood.BLUSH, OmiPersonalityPolicy.stateAt(12_000L, 0L, "balloon", 1))
        assertEquals(OmiMood.BLUSH, OmiPersonalityPolicy.stateAt(13_999L, 0L, "balloon", 1))
        assertEquals(OmiMood.NEUTRAL, OmiPersonalityPolicy.stateAt(14_000L, 0L, "balloon", 1))
        assertEquals(OmiMood.BLUSH, OmiPersonalityPolicy.stateAt(24_000L, 0L, "balloon", 1))
    }

    @Test
    fun hiddenZeroOrNegativeBadgeNeverInfersAnAttentionMood() {
        assertEquals(OmiMood.NEUTRAL, OmiPersonalityPolicy.stateAt(20_000L, 0L, "balloon", 0))
        assertEquals(OmiMood.NEUTRAL, OmiPersonalityPolicy.stateAt(20_000L, 0L, "balloon", -3))
        assertEquals(OmiMood.NEUTRAL, OmiPersonalityPolicy.stateAt(20_000L, 0L, "none", 3))
    }

    @Test
    fun nextTransitionIsSparseAndAbsentWhenBadgeIsNotVisible() {
        assertEquals(5_000L, OmiPersonalityPolicy.nextTransitionAt(0L, 0L, "balloon", 1))
        assertEquals(5_600L, OmiPersonalityPolicy.nextTransitionAt(5_000L, 0L, "balloon", 1))
        assertEquals(null, OmiPersonalityPolicy.nextTransitionAt(0L, 0L, "dot", 0))
    }
}
