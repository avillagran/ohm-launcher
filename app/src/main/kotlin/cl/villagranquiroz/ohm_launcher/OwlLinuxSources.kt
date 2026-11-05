package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import java.io.File
import java.io.InputStream

/** What the OWL Linux sources need from a guest; [OwlLinuxGuestBackend] on a phone, fakes in tests. */
internal interface OwlLinuxBackend {
    val ready: Boolean
    /** Runs a short command (blocking) in a shared shell; identical commands within a second run once. */
    fun command(command: String, timeoutSeconds: Int): LinuxGuestResult
    /** Starts a long-running command; its output is stdout and stderr merged. */
    fun spawn(command: String): OwlLinuxProcess
    /** The host file for an absolute guest path, or null when the guest can't see it. */
    fun hostFile(guestPath: String): File?
    val visibleRoots: List<File>
}

internal interface OwlLinuxProcess {
    val output: InputStream
    fun kill()
    fun waitFor(): Int
}

/**
 * Where source loops run: timers and argument evaluation on the owner (main) thread, guest work
 * on [background]. Callbacks posted back with [postDelayed] never overlap.
 */
internal interface OwlLinuxLoop {
    fun nowMillis(): Long
    fun postDelayed(delayMillis: Long, task: () -> Unit): Any
    fun cancel(token: Any)
    fun background(task: () -> Unit)
}

internal interface OwlLinuxSource {
    fun start()
    fun stop()
}

/** Turns guest output into OWL values as Omalauncher's WidgetInstance does (MIT). */
internal object OwlLinuxValues {
    fun output(text: String, json: Boolean): Value = if (json) Json.parseOrText(text) else Str(text)

    /** `cmd`: its output, or with `status` `{out, err, code, ok}` (ok: exit 0). */
    fun command(source: Global.Source, result: LinuxGuestResult): Value {
        val out = output(result.out, source.json)
        return if (!source.status) out else Obj(mapOf(
            "out" to out,
            "err" to Str(result.err),
            "code" to Num(result.code.toDouble()),
            "ok" to bool(result.code == 0),
        ))
    }

    /** What a non-status source would report; a quiet non-zero exit (grep found nothing) is normal. */
    fun failure(source: Global.Source, result: LinuxGuestResult): String? = when {
        source.status -> null
        result.timedOut -> "${source.name}: tiempo agotado tras ${source.timeout}s"
        result.code != 0 && result.err.isNotBlank() -> "${source.name}: exit ${result.code}: ${result.err.lines().take(3).joinToString(" / ")}"
        else -> null
    }

    /** `cmd` and `stream` polling interval: `every` seconds, default 60, at least one. */
    fun everyMillis(source: Global.Source): Long =
        (source.every.takeIf { it.isFinite() && it > 0 } ?: 60.0).times(1000).toLong().coerceAtLeast(1000)
}

/** Shared pieces of the three loops: one pending timer, waiting for Linux, the argument. */
internal abstract class OwlLinuxLoopSource(
    protected val source: Global.Source,
    private val arg: () -> Value,
    protected val update: (Value) -> Unit,
    protected val backend: () -> OwlLinuxBackend?,
    protected val loop: OwlLinuxLoop,
    protected val report: (String) -> Unit,
) : OwlLinuxSource {
    protected var stopped = false
    private var timer: Any? = null
    private var waitingForLinux = false
    protected val constantArg: Boolean get() = source.arg?.const != null

    override fun start() = tick()

    override fun stop() {
        stopped = true
        timer?.let(loop::cancel)
        timer = null
        onStop()
    }

    protected open fun onStop() = Unit

    protected fun schedule(delayMillis: Long) {
        timer?.let(loop::cancel)
        timer = loop.postDelayed(delayMillis.coerceAtLeast(0)) {
            timer = null
            if (!stopped) tick()
        }
    }

    /** Back on the owner thread, unless stopped meanwhile. */
    protected fun onOwner(task: () -> Unit) {
        loop.postDelayed(0) { if (!stopped) task() }
    }

    /** The ready backend, or null after arranging to wait for Linux (an optional source reads null meanwhile). */
    protected fun readyBackend(): OwlLinuxBackend? {
        val guest = backend()?.takeIf { it.ready }
        if (guest == null) {
            if (!waitingForLinux) {
                waitingForLinux = true
                if (source.optional) update(Null)
                onLinuxLost()
            }
            schedule(LINUX_RECHECK_MS)
            return null
        }
        waitingForLinux = false
        return guest
    }

    protected open fun onLinuxLost() = Unit

    /** The command or path, or null (a value still loading) after arranging to look again. */
    protected fun argument(): String? {
        val value = runCatching(arg).getOrDefault(Null)
        if (value == Null) {
            schedule(ARG_RECHECK_MS)
            return null
        }
        return value.toString()
    }

    protected abstract fun tick()

    companion object {
        const val LINUX_RECHECK_MS = 5_000L
        const val ARG_RECHECK_MS = 1_000L
    }
}

/** `source x = cmd("…") every N timeout T [json] [status] [optional]`. */
internal class OwlLinuxCmdSource(
    source: Global.Source,
    arg: () -> Value,
    update: (Value) -> Unit,
    backend: () -> OwlLinuxBackend?,
    loop: OwlLinuxLoop,
    report: (String) -> Unit = {},
) : OwlLinuxLoopSource(source, arg, update, backend, loop, report) {
    private var running = false
    private var lastCommand: String? = null
    private var lastAt = 0L
    private val every = OwlLinuxValues.everyMillis(source)

    override fun tick() {
        if (stopped || running) return
        val guest = readyBackend() ?: return
        val command = argument() ?: return
        val now = loop.nowMillis()
        if (command == lastCommand && now < lastAt + every) {
            // A command built from state runs again as soon as it changes.
            val left = lastAt + every - now
            return schedule(if (constantArg) left else minOf(left, ARG_RECHECK_MS))
        }
        lastCommand = command
        lastAt = now
        running = true
        val timeout = source.timeout.coerceIn(1, 300)
        loop.background {
            val result = runCatching { guest.command(command, timeout) }
            loop.postDelayed(0) {
                running = false
                if (stopped) return@postDelayed
                result.onSuccess { r ->
                    OwlLinuxValues.failure(source, r)?.let(report)
                    update(OwlLinuxValues.command(source, r))
                }.onFailure { report("${source.name}: ${it.message ?: it.javaClass.simpleName}") }
                tick()
            }
        }
    }
}

/** `source x = stream("…") [json] [optional]`: each output line is the new value. */
internal class OwlLinuxStreamSource(
    source: Global.Source,
    arg: () -> Value,
    update: (Value) -> Unit,
    backend: () -> OwlLinuxBackend?,
    loop: OwlLinuxLoop,
    private val streams: OwlLinuxStreams,
    report: (String) -> Unit = {},
) : OwlLinuxLoopSource(source, arg, update, backend, loop, report) {
    private var subscription: OwlLinuxStreams.Subscription? = null
    private var command: String? = null
    private var restartAt = 0L

    override fun onStop() = unsubscribe()
    override fun onLinuxLost() = unsubscribe()

    private fun unsubscribe() {
        subscription?.cancel()
        subscription = null
        command = null
    }

    override fun tick() {
        if (stopped) return
        val guest = readyBackend() ?: return
        val next = argument()
        if (next == null) {
            unsubscribe()
            return
        }
        if (subscription != null && next == command) return schedule(if (constantArg) LINUX_RECHECK_MS else ARG_RECHECK_MS)
        unsubscribe()
        val now = loop.nowMillis()
        if (now < restartAt) return schedule(restartAt - now)
        var mine: OwlLinuxStreams.Subscription? = null
        mine = runCatching { streams.subscribe(guest, next,
            onLine = { line -> onOwner { if (subscription === mine) update(OwlLinuxValues.output(line, source.json)) } },
            onEnd = {
                onOwner {
                    if (subscription !== mine) return@onOwner
                    // The command exited: restart it, but not in a tight loop.
                    subscription = null
                    command = null
                    restartAt = loop.nowMillis() + RESTART_MS
                    schedule(RESTART_MS)
                }
            },
        ) }.getOrElse { error ->
            report("${source.name}: ${error.message ?: error.javaClass.simpleName}")
            restartAt = now + RESTART_MS
            return schedule(RESTART_MS)
        }
        if (mine == null) {
            report("${source.name}: como máximo ${OwlLinuxStreams.MAX} streams distintos a la vez")
            return schedule(RESTART_MS)
        }
        subscription = mine
        command = next
        schedule(if (constantArg) LINUX_RECHECK_MS else ARG_RECHECK_MS)
    }

    companion object {
        const val RESTART_MS = 5_000L
    }
}

/** `source x = file("~/path") [json] [optional]`: the file's text now and after each change. */
internal class OwlLinuxFileSource(
    source: Global.Source,
    arg: () -> Value,
    update: (Value) -> Unit,
    backend: () -> OwlLinuxBackend?,
    loop: OwlLinuxLoop,
    report: (String) -> Unit = {},
) : OwlLinuxLoopSource(source, arg, update, backend, loop, report) {
    private var reading = false
    private var lastStamp: Triple<String, Long, Long>? = null
    private var lastText: String? = null

    override fun tick() {
        if (stopped || reading) return
        val guest = readyBackend() ?: return
        val path = argument() ?: return
        reading = true
        val previous = lastStamp
        loop.background {
            val guestPath = LinuxGuestPaths.expandHome(path)
            val file = guestPath?.let { runCatching { guest.hostFile(it) }.getOrNull() }
            val stamp = Triple(file?.path ?: "", file?.lastModified() ?: 0L, file?.length() ?: -1L)
            val text = if (stamp == previous) null
            else file?.let { LinuxGuestFiles.readConfined(it, guest.visibleRoots) }.orEmpty()
            loop.postDelayed(0) {
                reading = false
                if (stopped) return@postDelayed
                lastStamp = stamp
                if (text != null && text != lastText) {
                    lastText = text
                    update(OwlLinuxValues.output(text, source.json))
                }
                schedule(POLL_MS)
            }
        }
    }

    companion object {
        /** A stat of one file; upstream's inotify fallback polls too. */
        const val POLL_MS = 2_000L
    }
}

/**
 * Long-running guest commands, one process per distinct command however many widgets listen,
 * stopped [lingerMillis] after the last listener goes, as Omalauncher's runtime/Streams.kt (MIT).
 */
internal class OwlLinuxStreams(
    private val startThread: (String, () -> Unit) -> Unit = { name, task -> Thread(task, name).apply { isDaemon = true }.start() },
    private val later: (Long, () -> Unit) -> Unit,
    private val lingerMillis: Long = 5_000L,
) {
    internal inner class Entry(val command: String, val process: OwlLinuxProcess) {
        val listeners = LinkedHashSet<Subscription>()
        var last: String? = null
        var ended = false
    }

    inner class Subscription internal constructor(
        internal val onLine: (String) -> Unit,
        internal val onEnd: () -> Unit,
    ) {
        internal var entry: Entry? = null

        fun cancel() {
            val owner = entry ?: return
            entry = null
            val idle = synchronized(entries) {
                owner.listeners.remove(this)
                owner.listeners.isEmpty() && !owner.ended
            }
            if (idle) later(lingerMillis) {
                val gone = synchronized(entries) {
                    (owner.listeners.isEmpty() && entries[owner.command] === owner).also { if (it) entries.remove(owner.command) }
                }
                if (gone) owner.process.kill()
            }
        }
    }

    private val entries = HashMap<String, Entry>()

    val running: Int get() = synchronized(entries) { entries.size }

    /** Null when [MAX] different commands already run; throws if the process can't start. */
    fun subscribe(backend: OwlLinuxBackend, command: String, onLine: (String) -> Unit, onEnd: () -> Unit): Subscription? {
        val subscription = Subscription(onLine, onEnd)
        val replay = synchronized(entries) {
            val entry = entries[command]?.takeIf { !it.ended } ?: run {
                if (entries.size >= MAX) return null
                Entry(command, backend.spawn(command)).also {
                    entries[command] = it
                    read(it)
                }
            }
            entry.listeners += subscription
            subscription.entry = entry
            entry.last
        }
        replay?.let(onLine)
        return subscription
    }

    private fun read(entry: Entry) = startThread("ohm-linux-stream") {
        runCatching {
            LinuxGuestFiles.forEachLine(entry.process.output) { line ->
                val listeners = synchronized(entries) {
                    entry.last = line
                    entry.listeners.toList()
                }
                listeners.forEach { runCatching { it.onLine(line) } }
            }
        }
        val listeners = synchronized(entries) {
            entry.ended = true
            if (entries[entry.command] === entry) entries.remove(entry.command)
            entry.listeners.toList()
        }
        entry.process.kill()
        listeners.forEach { runCatching { it.onEnd() } }
    }

    fun stopAll() {
        val all = synchronized(entries) { entries.values.toList().also { entries.clear() } }
        all.forEach { it.process.kill() }
    }

    companion object {
        const val MAX = 4
    }
}
