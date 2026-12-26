package cl.villagranquiroz.ohm_launcher

/**
 * Coalesces installed-app reloads and guarantees that only the newest query reaches the UI.
 *
 * Every method and [onApps] run on the main thread; only [query] runs on the background executor.
 * The first request opens a fixed window and later ones join it, so a steady stream of package
 * callbacks can neither trigger one query each nor postpone the reload forever.
 */
internal class AppsReloadCoordinator(
    private val schedule: (task: Runnable, delayMs: Long) -> Unit,
    private val unschedule: (task: Runnable) -> Unit,
    private val background: (task: () -> Unit) -> Unit,
    private val main: (task: () -> Unit) -> Unit,
    /** Returns null when the query failed; the current list is then kept. */
    private val query: () -> List<InstalledApp>?,
    private val onApps: (apps: List<InstalledApp>, changedPackages: Set<String>) -> Unit,
) {
    private val fire = Runnable(::startQuery)
    private val changedPackages = mutableSetOf<String>()
    private var scheduledDelayMs: Long? = null
    private var generation = 0L
    private var closed = false

    fun request(changed: Collection<String> = emptyList(), delayMs: Long = DEBOUNCE_MS) {
        if (closed) return
        changedPackages += changed
        val scheduled = scheduledDelayMs
        if (scheduled != null) {
            if (delayMs >= scheduled) return
            unschedule(fire)
        }
        scheduledDelayMs = delayMs
        schedule(fire, delayMs)
    }

    fun close() {
        closed = true
        generation++
        scheduledDelayMs = null
        unschedule(fire)
        changedPackages.clear()
    }

    private fun startQuery() {
        if (closed) return
        scheduledDelayMs = null
        val current = ++generation
        background {
            val apps = query()
            main { deliver(current, apps) }
        }
    }

    private fun deliver(queryGeneration: Long, apps: List<InstalledApp>?) {
        // Superseded or failed queries leave changedPackages pending for the next delivery.
        if (closed || queryGeneration != generation || apps == null) return
        // This may include a package reported while the query ran. Its cached icons are already
        // evicted, so rebinding now is correct, and its own scheduled reload updates the list.
        val changed = changedPackages.toSet()
        changedPackages.clear()
        onApps(apps, changed)
    }

    companion object {
        const val DEBOUNCE_MS = 200L
    }
}
