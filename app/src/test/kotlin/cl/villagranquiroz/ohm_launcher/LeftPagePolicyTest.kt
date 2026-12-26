package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeftPagePolicyTest {
    @Test
    fun rightSwipeOnTheFirstDesktopFollowsTheMode() {
        fun action(mode: LeftPageMode) = LeftPagePolicy.onSwipe(300f, 0, mode, blocked = false)
        assertEquals(LeftPageAction.OPEN_FEED, action(LeftPageMode.OHM_FEED))
        assertEquals(LeftPageAction.OPEN_GOOGLE_APP, action(LeftPageMode.GOOGLE_APP))
        assertEquals(LeftPageAction.NONE, action(LeftPageMode.DISABLED))
    }

    @Test
    fun otherDesktopsDirectionsAndBlockedStatesDoNothing() {
        for (mode in LeftPageMode.entries) {
            assertEquals(LeftPageAction.NONE, LeftPagePolicy.onSwipe(300f, 1, mode, blocked = false))
            assertEquals(LeftPageAction.NONE, LeftPagePolicy.onSwipe(-300f, 0, mode, blocked = false))
            assertEquals(LeftPageAction.NONE, LeftPagePolicy.onSwipe(300f, 0, mode, blocked = true))
        }
    }

    @Test
    fun onlyDominantLeftwardMovementStealsTheScroll() {
        assertTrue(LeftPagePolicy.startsClosingDrag(-60f, 40f, 24f))
        assertFalse(LeftPagePolicy.startsClosingDrag(-55f, 40f, 24f))
        assertFalse(LeftPagePolicy.startsClosingDrag(-24f, 0f, 24f))
        assertFalse(LeftPagePolicy.startsClosingDrag(90f, 0f, 24f))
        assertFalse(LeftPagePolicy.startsClosingDrag(-60f, -400f, 24f))
    }

    @Test
    fun releaseClosesByFlingOrDistance() {
        fun closes(dx: Float, velocity: Float) = LeftPagePolicy.closesOnRelease(dx, velocity, 1_000, 500f)
        assertTrue(closes(-60f, -900f))
        assertTrue(closes(-400f, 0f))
        assertFalse(closes(-200f, 0f))
        assertFalse(closes(-700f, 900f))
        assertFalse(closes(40f, -900f))
    }

    @Test
    fun searchUrlsEscapeTheQuery() {
        assertEquals(
            "https://www.google.com/search?q=caf%C3%A9+%26+t%C3%A9%23",
            LeftPageLauncher.searchUrl("café & té#"),
        )
    }
}
