package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.shQuote
import java.io.File
import java.io.InputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledExecutorService

/**
 * Widget access to a [LinuxGuest]: shared shells for sources (as Omalauncher's
 * widgets/WidgetServices.kt, MIT), a separate shell for actions so a long run(...) never
 * delays updates, and one process per stream. Ohm keeps every process it starts.
 */
internal class OwlLinuxGuestBackend(
    val guest: LinuxGuest,
    private val isReady: () -> Boolean,
    private val watchdog: ScheduledExecutorService,
    private val nanoTime: () -> Long = System::nanoTime,
) : OwlLinuxBackend {
    private val start: () -> Process = { guest.launch(LinuxGuestShellProtocol.START).processBuilder().start() }
    private val shells = LinuxGuestShellPool(SHELLS, start, watchdog)
    private val actionShell = LinuxGuestShell(start, watchdog)
    private val recent = HashMap<String, Pair<Long, FutureTask<LinuxGuestResult>>>()

    override val ready: Boolean get() = isReady()
    override val visibleRoots: List<File> get() = guest.visibleRoots

    /** Identical commands from several widgets within a second run once. */
    override fun command(command: String, timeoutSeconds: Int): LinuxGuestResult {
        val now = nanoTime()
        var owner = false
        val task = synchronized(recent) {
            if (recent.size > 64) recent.entries.removeAll { now - it.value.first > DEDUP_NANOS }
            recent[command]?.takeIf { now - it.first < DEDUP_NANOS }?.second
                ?: FutureTask { shells.run(command, timeoutSeconds) }.also {
                    recent[command] = now to it
                    owner = true
                }
        }
        if (owner) task.run()
        return try {
            task.get()
        } catch (error: java.util.concurrent.ExecutionException) {
            throw error.cause ?: error
        }
    }

    /** run(...) and x = run(...): never retried, so a shell dying mid-command can't repeat a side effect. */
    fun action(command: String): LinuxGuestResult = actionShell.run(command, ACTION_TIMEOUT, retry = false)

    override fun spawn(command: String): OwlLinuxProcess = processOf(guest.launch("exec bash -c " + shQuote(command)))

    fun processOf(launch: LinuxGuestLaunch): OwlLinuxProcess {
        val process = launch.processBuilder().start()
        // A command reading stdin gets end-of-file, not a pipe nobody writes.
        runCatching { process.outputStream.close() }
        return object : OwlLinuxProcess {
            override val output: InputStream = process.inputStream
            override fun kill() = LinuxGuestProcesses.killTree(process)
            override fun waitFor() = process.waitFor()
        }
    }

    override fun hostFile(guestPath: String): File? = guest.hostFile(guestPath)

    fun stop() {
        shells.stop()
        actionShell.stop()
    }

    companion object {
        const val SHELLS = 3
        const val ACTION_TIMEOUT = 30
        private const val DEDUP_NANOS = 1_000_000_000L
    }
}
