package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class OmiMotionPolicyTest {
    @Test
    fun velocityIsCappedByAvatarWidthAndRejectsNonFiniteComponents() {
        val capped = OmiMotionPolicy.capVelocity(600.0, 800.0, avatarWidthPx = 10.0)
        assertEquals(320.0, hypot(capped.x, capped.y), 1e-9)
        val invalid = OmiMotionPolicy.capVelocity(Double.NaN, Double.POSITIVE_INFINITY, 10.0)
        assertEquals(0.0, invalid.x, 0.0)
        assertEquals(0.0, invalid.y, 0.0)
    }

    @Test
    fun releaseFlingRejectsSlowMotionLongHoldsAndDisabledAnimations() {
        val fast = OmiMotionPolicy.releaseVelocity(10_000.0, 0.0, 52.0, 120L, animationsEnabled = true)
        assertNotNull(fast)
        assertEquals(32.0 * 52.0, fast!!.x, 1e-9)
        assertNull(OmiMotionPolicy.releaseVelocity(1.0, 0.0, 52.0, 0L, animationsEnabled = true))
        assertNull(OmiMotionPolicy.releaseVelocity(500.0, 0.0, 52.0, 121L, animationsEnabled = true))
        assertNull(OmiMotionPolicy.releaseVelocity(500.0, 0.0, 52.0, 0L, animationsEnabled = false))
    }

    @Test
    fun flightUsesActualViewportWallsRatherThanLegacyPercentageMargins() {
        val bounds = OmiMotionPolicy.bounds(1_000, 800, 76, 76)
        assertEquals(0.0, bounds.minX, 0.0)
        assertEquals((1_000 - 76).toDouble(), bounds.maxX, 0.0)
        assertEquals(0.0, bounds.minY, 0.0)
        assertEquals((800 - 76).toDouble(), bounds.maxY, 0.0)
        val fx = OmiMotionPolicy.fractionFromPosition(1_000, 76, bounds.minX)
        assertEquals(bounds.minX, OmiMotionPolicy.positionFromFraction(1_000, 76, fx), 1e-9)
    }

    @Test
    fun boundsKeepPersistedCenterFractionsRealizableAndNeverNegative() {
        val roomy = OmiMotionPolicy.bounds(1000, 800, 76, 76)
        assertEquals(0.0, roomy.minX, 0.0)
        assertEquals((1_000 - 76).toDouble(), roomy.maxX, 0.0)
        assertEquals(38.0 / 1_000.0, (roomy.minX + 38.0) / 1000.0, 1e-9)
        assertEquals((1_000.0 - 38.0) / 1_000.0, (roomy.maxX + 38.0) / 1000.0, 1e-9)

        val narrow = OmiMotionPolicy.bounds(20, 18, 76, 76)
        assertEquals(0.0, narrow.minX, 0.0)
        assertEquals(0.0, narrow.maxX, 0.0)
        assertEquals(0.0, narrow.minY, 0.0)
        assertEquals(0.0, narrow.maxY, 0.0)
    }

    @Test
    fun highSpeedCornerImpactReflectsBothAxesWithoutLeavingBounds() {
        val bounds = OmiMotionBounds(0.0, 100.0, 0.0, 100.0)
        val start = OmiMotionState(99.0, 99.0, 400.0, 400.0, elapsedSeconds = 0.0)
        val result = OmiMotionPolicy.advance(start, bounds, dtSeconds = 0.05, avatarWidthPx = 20.0)
        assertTrue(result.state.x in bounds.minX..bounds.maxX)
        assertTrue(result.state.y in bounds.minY..bounds.maxY)
        assertTrue("both axes must rebound", result.state.velocityX < 0.0 && result.state.velocityY < 0.0)
    }

    @Test
    fun zeroAreaAxisZerosItsVelocityAndCappedTimeCannotTunnel() {
        val bounds = OmiMotionBounds(12.0, 12.0, 0.0, 100.0)
        val result = OmiMotionPolicy.advance(
            OmiMotionState(12.0, 95.0, 500.0, 500.0), bounds, dtSeconds = 1.0, avatarWidthPx = 20.0,
        )
        assertEquals(12.0, result.state.x, 0.0)
        assertEquals(0.0, result.state.velocityX, 0.0)
        assertTrue(result.state.y in bounds.minY..bounds.maxY)
        assertTrue(result.state.velocityY < 0.0)
        assertTrue(result.state.elapsedSeconds <= OmiMotionPolicy.MAX_FLIGHT_SECONDS)
    }

    @Test
    fun dampingAndRestThresholdEventuallySettleFlight() {
        val bounds = OmiMotionBounds(0.0, 500.0, 0.0, 500.0)
        val start = OmiMotionState(250.0, 250.0, 200.0, 0.0)
        val first = OmiMotionPolicy.advance(start, bounds, 1.0 / 120.0, 76.0)
        assertTrue(first.state.velocityX < start.velocityX)
        var sample = first
        repeat(1200) {
            if (sample.moving) sample = OmiMotionPolicy.advance(sample.state, bounds, 1.0 / 120.0, 76.0)
        }
        assertTrue(!sample.moving)
        assertTrue(sample.state.elapsedSeconds <= OmiMotionPolicy.MAX_FLIGHT_SECONDS)
    }
}
