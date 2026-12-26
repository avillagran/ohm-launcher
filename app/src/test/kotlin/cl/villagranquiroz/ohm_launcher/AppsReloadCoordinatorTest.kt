package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppsReloadCoordinatorTest {
    private val alpha = InstalledApp("Alpha", "a.pkg", "Main")
    private val beta = InstalledApp("Beta", "b.pkg", "Main")

    /** In-memory stand-ins for the main handler and the background executor. */
    private var installed: List<InstalledApp>? = listOf(alpha)
    private var scheduled: Pair<Runnable, Long>? = null
    private var scheduleCount = 0
    private val background = ArrayDeque<() -> Unit>()
    private val main = ArrayDeque<() -> Unit>()
    private val delivered = mutableListOf<Pair<List<InstalledApp>, Set<String>>>()

    private val coordinator = AppsReloadCoordinator(
        schedule = { task, delay ->
            scheduled = task to delay
            scheduleCount++
        },
        unschedule = { scheduled = null },
        background = { background.addLast(it) },
        main = { main.addLast(it) },
        query = { installed },
        onApps = { apps, changed -> delivered += apps to changed },
    )

    private fun fireTimer() {
        val task = requireNotNull(scheduled).first
        scheduled = null
        task.run()
    }

    private fun runNextQuery() = background.removeFirst()()

    private fun runMain() {
        while (main.isNotEmpty()) main.removeFirst()()
    }

    @Test
    fun aBurstOfPackageCallbacksRunsOneQueryAndReportsEveryPackage() {
        coordinator.request(listOf("a.pkg"))
        coordinator.request(listOf("b.pkg"))
        coordinator.request()
        assertEquals(1, scheduleCount)
        assertEquals(AppsReloadCoordinator.DEBOUNCE_MS, scheduled?.second)

        installed = listOf(alpha, beta)
        fireTimer()
        assertEquals(1, background.size)
        runNextQuery()
        runMain()

        assertEquals(listOf(listOf(alpha, beta) to setOf("a.pkg", "b.pkg")), delivered)
    }

    @Test
    fun anUrgentRequestShortensThePendingDelayAndALaterOneCannotExtendIt() {
        coordinator.request()
        coordinator.request(delayMs = 0L)
        assertEquals(0L, scheduled?.second)
        coordinator.request()
        assertEquals(0L, scheduled?.second)
    }

    @Test
    fun aSupersededResultNeverOverwritesTheLatestOne() {
        coordinator.request(listOf("a.pkg"))
        fireTimer()
        coordinator.request(listOf("b.pkg"))
        fireTimer()
        val older = background.removeFirst()
        val newer = background.removeFirst()

        installed = listOf(alpha, beta)
        newer()
        runMain()
        installed = listOf(alpha)
        older()
        runMain()

        assertEquals(listOf(listOf(alpha, beta) to setOf("a.pkg", "b.pkg")), delivered)
    }

    @Test
    fun aFailedQueryKeepsTheCurrentAppsAndReportsItsPackagesLater() {
        coordinator.request(listOf("b.pkg"))
        installed = null
        fireTimer()
        runNextQuery()
        runMain()
        assertTrue(delivered.isEmpty())

        installed = listOf(alpha, beta)
        coordinator.request()
        fireTimer()
        runNextQuery()
        runMain()
        assertEquals(listOf(listOf(alpha, beta) to setOf("b.pkg")), delivered)
    }

    @Test
    fun closingDropsPendingAndRunningReloads() {
        coordinator.request()
        fireTimer()
        coordinator.request()
        coordinator.close()
        assertNull(scheduled)
        runNextQuery()
        runMain()
        coordinator.request()

        assertNull(scheduled)
        assertTrue(delivered.isEmpty())
    }
}
