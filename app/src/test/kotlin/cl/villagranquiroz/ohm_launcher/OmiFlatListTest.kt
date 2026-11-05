package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class OmiFlatListTest {
    @Test fun normalizeEpochPromotesSecondsOnly() {
        assertEquals(0L, OmiFlatList.normalizeEpoch(0L))
        assertEquals(-5L, OmiFlatList.normalizeEpoch(-5L))
        assertEquals(1_735_689_600_000L, OmiFlatList.normalizeEpoch(1_735_689_600L))
        assertEquals(1_735_689_600_000L, OmiFlatList.normalizeEpoch(1_735_689_600_000L))
        assertEquals(9_999_999_999_000L, OmiFlatList.normalizeEpoch(9_999_999_999L))
    }

    @Test fun mergeSortsByActivityDescendingWithStableTies() {
        val merged = OmiFlatList.mergeByActivity(
            herdr = listOf("h-old" to 100L, "h-new" to 300L, "h-zero" to 0L),
            t3 = listOf("t-new" to 500L, "t-zero" to 0L),
        )
        assertEquals(listOf("t-new", "h-new", "h-old", "h-zero", "t-zero"), merged.map { it.first })
    }
}
