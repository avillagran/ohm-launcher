package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.shQuote
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.Writer
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** What a guest command printed, kept apart, and how it exited (124: timed out). */
internal data class LinuxGuestResult(val out: String, val err: String, val code: Int) {
    val timedOut get() = code == TIMED_OUT

    companion object {
        const val TIMED_OUT = 124
    }
}

/**
 * The framing a long-lived guest bash uses to run many short commands, as Omalauncher's
 * linux/GuestShell.kt does (MIT): each under `timeout`, stdin from /dev/null, stdout capped,
 * stderr to a file read back after an exit-code marker line.
 */
internal object LinuxGuestShellProtocol {
    const val MAX_OUT = 4 shl 20
    const val MAX_ERR = 8192
    const val START = "exec bash --noprofile --norc"
    const val INIT = "__err=/tmp/.ohm-guest-shell-err-\$\$\n"

    fun marker(counter: Int) = "__ohm_done_${counter}__"

    fun frame(command: String, timeoutSeconds: Int, marker: String): String =
        "timeout ${timeoutSeconds.coerceIn(1, 300)} bash -c ${shQuote(command)} </dev/null 2>\"\$__err\" | head -c $MAX_OUT; " +
            "printf '\\n%s %d\\n' $marker \"\${PIPESTATUS[0]}\"; " +
            "head -c $MAX_ERR \"\$__err\"; printf '\\n%s\\n' $marker\n"

    /** Reads one framed reply; throws when the shell's output ends first. */
    fun read(marker: String, readLine: () -> String?): LinuxGuestResult {
        val out = StringBuilder()
        var code: Int
        while (true) {
            val line = readLine() ?: throw IOException("guest shell exited")
            if (line.startsWith("$marker ")) {
                code = line.substringAfter(' ').trim().toIntOrNull() ?: -1
                break
            }
            if (out.length <= MAX_OUT) out.append(line).append('\n')
        }
        val err = StringBuilder()
        while (true) {
            val line = readLine() ?: throw IOException("guest shell exited")
            if (line == marker) break
            if (err.length <= MAX_ERR) err.append(line).append('\n')
        }
        return LinuxGuestResult(out.toString().trimEnd(), err.toString().trim(), code)
    }
}

/**
 * One long-lived guest bash: starting PRoot per command costs far more than the command.
 * Commands run one at a time. A watchdog kills the shell if a reply never comes.
 */
internal class LinuxGuestShell(
    private val start: () -> Process,
    private val watchdog: ScheduledExecutorService,
) {
    private var process: Process? = null
    private var stdin: Writer? = null
    private var stdout: BufferedReader? = null
    private var counter = 0

    /** With [retry], a command whose shell died runs once more: only for commands without side effects. */
    @Synchronized
    fun run(command: String, timeoutSeconds: Int, retry: Boolean): LinuxGuestResult = try {
        exec(command, timeoutSeconds)
    } catch (error: IOException) {
        stop()
        if (!retry) throw error
        exec(command, timeoutSeconds)
    }

    private fun exec(command: String, timeoutSeconds: Int): LinuxGuestResult {
        ensureStarted()
        val running = process!!
        val marker = LinuxGuestShellProtocol.marker(counter++)
        val guard = watchdog.schedule(Runnable { LinuxGuestProcesses.killTree(running) }, timeoutSeconds.coerceIn(1, 300) + 15L, TimeUnit.SECONDS)
        try {
            stdin!!.apply {
                write(LinuxGuestShellProtocol.frame(command, timeoutSeconds, marker))
                flush()
            }
            return LinuxGuestShellProtocol.read(marker) { stdout!!.readLine() }
        } finally {
            guard.cancel(false)
        }
    }

    private fun ensureStarted() {
        if (process?.let(LinuxGuestProcesses::alive) == true) return
        stop()
        val started = start()
        process = started
        stdin = started.outputStream.bufferedWriter()
        stdout = started.inputStream.bufferedReader()
        stdin!!.apply {
            write(LinuxGuestShellProtocol.INIT)
            flush()
        }
    }

    @Synchronized
    fun stop() {
        process?.let(LinuxGuestProcesses::killTree)
        process = null
        stdin = null
        stdout = null
    }
}

/** A few shells, so one slow command (a curl timing out) doesn't hold up every other widget. */
internal class LinuxGuestShellPool(size: Int, start: () -> Process, watchdog: ScheduledExecutorService) {
    private val all = List(size) { LinuxGuestShell(start, watchdog) }
    private val idle = LinkedBlockingQueue(all)

    fun run(command: String, timeoutSeconds: Int, retry: Boolean = true): LinuxGuestResult {
        val shell = idle.take()
        try {
            return shell.run(command, timeoutSeconds, retry)
        } finally {
            idle.put(shell)
        }
    }

    fun stop() = all.forEach(LinuxGuestShell::stop)
}

/** Exactly the processes Ohm started and their descendants: never others matched by name. */
internal object LinuxGuestProcesses {
    private val PID = Regex("""pid=(\d+)""")

    /** Process.isAlive needs API 26; Ohm's minSdk is 24. */
    fun alive(process: Process): Boolean = try {
        process.exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    fun pidOf(process: Process): Int? = PID.find(process.toString())?.groupValues?.get(1)?.toIntOrNull()

    /**
     * SIGKILLs every process under [process] (children first), then the process itself. PRoot
     * ignores SIGTERM, and a SIGKILLed PRoot leaves its tracees running untraced.
     */
    fun killTree(process: Process) {
        val root = pidOf(process)
        if (root != null && alive(process)) {
            repeat(3) {
                val tree = descendants(root)
                if (tree.isEmpty()) return@repeat
                tree.forEach(::kill)
            }
            kill(root)
        }
        runCatching { process.destroy() }
        runCatching { process.inputStream.close() }
        runCatching { process.outputStream.close() }
    }

    private fun kill(pid: Int) {
        try {
            android.system.Os.kill(pid, android.system.OsConstants.SIGKILL)
        } catch (_: android.system.ErrnoException) {
        } catch (_: Throwable) {
            // Off Android (JVM tests).
            runCatching { ProcessBuilder("kill", "-9", pid.toString()).start().waitFor(2, TimeUnit.SECONDS) }
        }
    }

    /** /proc/<pid>/stat fields after the name: state, ppid, … ("pid (comm) state ppid"). */
    internal fun parentOf(stat: String): Int? = stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull()

    private fun descendants(root: Int): List<Int> {
        val children = HashMap<Int, MutableList<Int>>()
        for (dir in File("/proc").listFiles().orEmpty()) {
            val pid = dir.name.toIntOrNull() ?: continue
            val ppid = runCatching { parentOf(File(dir, "stat").readText()) }.getOrNull() ?: continue
            children.getOrPut(ppid) { ArrayList() }.add(pid)
        }
        val out = ArrayList<Int>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            for (child in children[queue.removeFirst()].orEmpty()) {
                out += child
                queue += child
            }
        }
        return out.asReversed()
    }
}

/** Bounded reads of guest files and output. */
internal object LinuxGuestFiles {
    const val MAX_FILE_BYTES = 1 shl 20
    const val MAX_LINE_CHARS = 64 * 1024

    /**
     * [file]'s text (at most [maxBytes], trailing whitespace dropped), "" when missing, null when
     * the opened file turns out to live outside [roots] (a link swapped in after resolution).
     */
    fun readConfined(file: File, roots: List<File>, maxBytes: Int = MAX_FILE_BYTES): String? {
        if (!file.isFile) return ""
        val opened = openConfined(file) ?: return ""
        opened.second.use { input ->
            val real = opened.first ?: runCatching { file.canonicalPath }.getOrNull() ?: return null
            if (roots.none { root -> runCatching { root.canonicalPath }.getOrNull()?.let { real == it || real.startsWith("$it/") } == true }) return null
            return String(readUpTo(input, maxBytes), Charsets.UTF_8).trimEnd()
        }
    }

    /** Opens [file] and names what was really opened, through /proc/self/fd on Android. */
    private fun openConfined(file: File): Pair<String?, InputStream>? {
        try {
            val descriptor = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            val real = runCatching { android.system.Os.readlink("/proc/self/fd/${descriptor.fd}") }.getOrNull()
            return real to android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)
        } catch (_: IOException) {
            return null
        } catch (_: Throwable) {
            // Off Android (JVM tests): canonical path check instead.
        }
        return runCatching { null as String? to (file.inputStream() as InputStream) }.getOrNull()
    }

    fun readUpTo(input: InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < max) {
            val count = input.read(buffer, 0, minOf(buffer.size, max - out.size()))
            if (count < 0) break
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    /** Splits [input] into lines as they come; a line longer than [maxChars] is cut there. */
    fun forEachLine(input: InputStream, maxChars: Int = MAX_LINE_CHARS, onLine: (String) -> Unit) {
        val reader = input.bufferedReader()
        val line = StringBuilder()
        var skipping = false
        while (true) {
            val c = reader.read()
            if (c < 0) break
            when (c.toChar()) {
                '\n' -> {
                    onLine(line.toString().trimEnd('\r'))
                    line.clear()
                    skipping = false
                }
                else -> if (!skipping) {
                    line.append(c.toChar())
                    if (line.length >= maxChars) skipping = true
                }
            }
        }
        if (line.isNotEmpty()) onLine(line.toString().trimEnd('\r'))
    }
}
