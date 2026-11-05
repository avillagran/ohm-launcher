package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmiBadgePolicyTest {
    @Test
    fun badgeVisibilityDependsOnStyleAndPendingCount() {
        assertFalse(OmiBadgePolicy.visible("none", 0))
        assertFalse(OmiBadgePolicy.visible("none", 5))
        assertFalse(OmiBadgePolicy.visible("balloon", 0))
        assertTrue(OmiBadgePolicy.visible("balloon", 1))
        assertFalse(OmiBadgePolicy.visible("dot", 0))
        assertTrue(OmiBadgePolicy.visible("dot", 3))
    }

    @Test
    fun balloonTextCapsAtNinePlus() {
        assertEquals("", OmiBadgePolicy.text("balloon", 0))
        assertEquals("1", OmiBadgePolicy.text("balloon", 1))
        assertEquals("9", OmiBadgePolicy.text("balloon", 9))
        assertEquals("9+", OmiBadgePolicy.text("balloon", 10))
        assertEquals("9+", OmiBadgePolicy.text("balloon", 42))
        assertEquals("", OmiBadgePolicy.text("dot", 4))
        assertEquals("", OmiBadgePolicy.text("none", 4))
    }

    @Test
    fun fractionalPositionClampsIntoScreen() {
        assertEquals(0.0, OmiDragPolicy.clampX(-1.0), 0.0)
        assertEquals(1.0, OmiDragPolicy.clampX(9.0), 0.0)
        assertEquals(0.5, OmiDragPolicy.clampX(0.5), 0.0)
        assertEquals(0.0, OmiDragPolicy.clampY(-0.2), 0.0)
        assertEquals(1.0, OmiDragPolicy.clampY(3.0), 0.0)
    }
}
