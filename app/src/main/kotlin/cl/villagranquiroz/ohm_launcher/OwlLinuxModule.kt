package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.omalauncher.widgets.lang.*
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit

/** Opens an interactive guest terminal (the host's terminal view), for terminal(...). */
internal fun interface OwlLinuxTerminalHost {
    fun open(launch: LinuxGuestLaunch, title: String): Boolean
}

/** A widget's `requires`, against the installed guest. */
internal sealed interface OwlLinuxRequirements {
    data class NoGuest(val status: LinuxGuestStatus) : OwlLinuxRequirements
    data object Satisfied : OwlLinuxRequirements
    data class Missing(val packages: List<String>) : OwlLinuxRequirements
}

/**
 * Linux guest for OWL: cmd/file/stream sources, x = run(...), and the run/terminal actions,
 * following Omalauncher's widget services and linux/Proot.kt (MIT).
 *
 * [runsLinux] is a cached flag set by [attach]/[refresh] from file checks only; it stays false
 * (so needsLinux widgets are rejected) until an APK with the PRoot runtime has a verified rootfs.
 * `optional` sources still validate without a guest: they read null until Linux is ready.
 * app(...) needs a Wayland compositor, which Ohm doesn't have, so it is not handled here.
 */
internal object OwlLinuxModule : OwlModule {
    override val sources: Set<String> = setOf("cmd", "file", "stream")

    @Volatile private var usable = false
    override val runsLinux: Boolean get() = usable

    /** Last detected state; [LinuxGuestStatus.RootfsMissing] stands in before [attach]. */
    @Volatile var status: LinuxGuestStatus = LinuxGuestStatus.RootfsMissing
        private set

    /** Set by the activity that owns a terminal view; terminal(...) is unavailable without it. */
    @Volatile var terminalHost: OwlLinuxTerminalHost? = null

    @Volatile private var backend: OwlLinuxGuestBackend? = null
    private var layout: LinuxGuestLayout? = null

    private fun daemon(name: String) = ThreadFactory { task -> Thread(task, name).apply { isDaemon = true } }
    private val executor: Executor by lazy { Executors.newCachedThreadPool(daemon("ohm-linux")) }
    private val watchdog by lazy { Executors.newSingleThreadScheduledExecutor(daemon("ohm-linux-watchdog")) }
    private val streams by lazy {
        OwlLinuxStreams(later = { delay, task -> watchdog.schedule(Runnable(task), delay, TimeUnit.MILLISECONDS) })
    }
    private val pacmanLock = Any()

    /** Finds the guest for this app (idempotent; file checks only). Call early, e.g. in onCreate. */
    @Synchronized
    fun attach(context: Context): LinuxGuestStatus {
        if (layout == null) {
            val app = context.applicationContext ?: context
            layout = LinuxGuestLayout(File(app.applicationInfo.nativeLibraryDir), app.filesDir, Build.SUPPORTED_ABIS.toList())
        }
        return refresh()
    }

    /** Detects again, after an installation or removal changed the guest. */
    @Synchronized
    fun refresh(): LinuxGuestStatus {
        val current = layout?.status() ?: return status
        status = current
        if (current.usable && backend == null) {
            val guest = ProotLinuxGuest(layout!!)
            runCatching(guest::prepare)
            backend = OwlLinuxGuestBackend(guest, { usable }, watchdog)
        } else if (!current.usable) {
            shutdown()
        }
        usable = current.usable
        return current
    }

    /** Stops every guest process Ohm started for widgets (shells and streams). */
    @Synchronized
    fun shutdown() {
        usable = false
        val running = backend ?: return
        backend = null
        running.stop()
        streams.stopAll()
    }

    private fun ensureAttached(context: Context) {
        if (layout == null) runCatching { attach(context) }
    }

    private fun readyBackend(): OwlLinuxGuestBackend? = backend?.takeIf { usable }

    override fun startSource(context: Context, source: Global.Source, sourceArg: () -> Value, update: (Value) -> Unit): (() -> Unit)? {
        if (source.kind !in sources) return null
        ensureAttached(context)
        val loop = MainLoop(executor)
        val guest: () -> OwlLinuxBackend? = ::readyBackend
        val running: OwlLinuxSource = when (source.kind) {
            "cmd" -> OwlLinuxCmdSource(source, sourceArg, update, guest, loop, ::log)
            "stream" -> OwlLinuxStreamSource(source, sourceArg, update, guest, loop, streams, ::log)
            else -> OwlLinuxFileSource(source, sourceArg, update, guest, loop, ::log)
        }
        running.start()
        return running::stop
    }

    override fun perform(context: Context, name: String, args: List<Value>, fromTrigger: Boolean): Boolean {
        if (name != "run" && name != "terminal") return false
        ensureAttached(context)
        val guest = readyBackend() ?: return false
        val arg = args.firstOrNull()?.toString() ?: return false
        return when (name) {
            "run" -> {
                executor.execute {
                    runCatching { guest.action(arg) }
                        .onSuccess { r -> if (r.code != 0 && r.err.isNotBlank()) log("run: exit ${r.code}: ${r.err.take(200)}") }
                        .onFailure { log("run: ${it.message}") }
                }
                true
            }
            else -> {
                // Named after the command (btop, dua…) unless the widget passes a name.
                if (fromTrigger) return false
                val title = args.getOrNull(1)?.takeIf { it != Null }?.toString() ?: arg.substringBefore(' ')
                terminalHost?.open(guest.guest.launch(OwlLinuxCommands.terminalScript(arg)), title) ?: false
            }
        }
    }

    override fun runInto(context: Context, command: String, deliver: (Value) -> Unit): Boolean {
        ensureAttached(context)
        val guest = readyBackend() ?: return false
        executor.execute {
            val result = runCatching { guest.action(command) }.onFailure { log("run: ${it.message}") }.getOrNull()
                ?: return@execute
            if (result.code != 0 && result.err.isNotBlank()) log("run: exit ${result.code}: ${result.err.take(200)}")
            deliver(Str(result.out))
        }
        return true
    }

    /** What [program]'s `requires` still needs in the guest (reads pacman's local database only). */
    fun requirements(program: Program): OwlLinuxRequirements {
        val packages = LinuxGuestPackages.pacmanPackages(program.requires)
        if (packages.isEmpty()) return OwlLinuxRequirements.Satisfied
        val guest = readyBackend() ?: return OwlLinuxRequirements.NoGuest(status)
        val missing = LinuxGuestPackages.missing(packages, guest.guest.installedPackages())
        return if (missing.isEmpty()) OwlLinuxRequirements.Satisfied else OwlLinuxRequirements.Missing(missing)
    }

    /**
     * Installs the missing `requires` packages with pacman, streaming its output to [onLine] and
     * then calling [done] (both off the main thread). Only from an explicit user confirmation that
     * showed the package list, never from a widget trigger. False when there is nothing to start.
     */
    fun installRequirements(program: Program, onLine: (String) -> Unit, done: (Boolean) -> Unit): Boolean {
        val missing = (requirements(program) as? OwlLinuxRequirements.Missing)?.packages ?: return false
        val guest = readyBackend() ?: return false
        executor.execute {
            val ok = synchronized(pacmanLock) {
                runCatching {
                    val process = guest.processOf(guest.guest.launch(LinuxGuestPackages.installScript(missing)))
                    val guard = watchdog.schedule(Runnable { process.kill() }, INSTALL_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                    try {
                        LinuxGuestFiles.forEachLine(process.output) { line -> runCatching { onLine(line) } }
                        process.waitFor() == 0
                    } finally {
                        guard.cancel(false)
                    }
                }.onFailure { onLine(it.message ?: it.javaClass.simpleName) }.getOrDefault(false)
            }
            done(ok)
        }
        return true
    }

    private const val INSTALL_TIMEOUT_MINUTES = 30L

    private fun log(message: String) {
        runCatching { android.util.Log.w("OhmOwlLinux", message.take(300)) }
    }

    /** Timers and argument evaluation on the main thread, guest work on [executor]. */
    private class MainLoop(private val executor: Executor) : OwlLinuxLoop {
        private val handler = Handler(Looper.getMainLooper())
        override fun nowMillis() = SystemClock.uptimeMillis()
        override fun postDelayed(delayMillis: Long, task: () -> Unit): Any =
            Runnable(task).also { handler.postDelayed(it, delayMillis) }
        override fun cancel(token: Any) = handler.removeCallbacks(token as Runnable)
        override fun background(task: () -> Unit) = executor.execute(task)
    }
}

/** Guest command lines built from widget text. */
internal object OwlLinuxCommands {
    /** terminal(cmd): the command, then an interactive shell, as Omalauncher's Runtime.terminal (MIT). */
    fun terminalScript(command: String): String = "exec bash -c " + shQuote("$command; exec bash")
}
