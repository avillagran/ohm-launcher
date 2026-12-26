package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppCatalogTest {
    @Test
    fun sortsAppsCaseInsensitivelyAndDeduplicatesActivities() {
        val apps = listOf(
            InstalledApp("Zeta", "z.pkg", "z.Activity"),
            InstalledApp("alpha", "a.pkg", "a.Activity"),
            InstalledApp("Alpha duplicate", "a.pkg", "a.Activity"),
        )

        assertEquals(
            listOf("alpha", "Zeta"),
            AppCatalog.normalize(apps).map { it.label },
        )
    }

    @Test
    fun evictingAPackageDropsAllItsActivitiesAndNothingElse() {
        val cache = PackageIconCache<String>(8)
        listOf("a.pkg/Main", "a.pkg/Other", "a.pkg.extra/Main", "b.pkg/Main").forEach {
            cache.put(it, it, cache.loadToken())
        }

        cache.evictPackage("a.pkg")

        assertNull(cache.get("a.pkg/Main"))
        assertNull(cache.get("a.pkg/Other"))
        assertEquals("a.pkg.extra/Main", cache.get("a.pkg.extra/Main"))
        assertEquals("b.pkg/Main", cache.get("b.pkg/Main"))
    }

    @Test
    fun anIconLoadedBeforeAnUpdateIsNotCachedAfterIt() {
        val cache = PackageIconCache<String>(8)
        val beforeUpdate = cache.loadToken()
        cache.evictPackage("a.pkg")

        cache.put("a.pkg/Main", "old", beforeUpdate)
        assertNull(cache.get("a.pkg/Main"))

        cache.put("a.pkg/Main", "new", cache.loadToken())
        assertEquals("new", cache.get("a.pkg/Main"))
    }

    @Test
    fun iconCacheHoldsAFullAppListAndStaysBounded() {
        val cache = PackageIconCache<Int>(AppCatalog.ICON_CACHE_SIZE)
        repeat(257) { cache.put("p$it/Main", it, cache.loadToken()) }

        assertEquals(256, AppCatalog.ICON_CACHE_SIZE)
        assertNull(cache.get("p0/Main"))
        assertEquals(1, cache.get("p1/Main"))
        assertEquals(256, cache.get("p256/Main"))
    }
}
