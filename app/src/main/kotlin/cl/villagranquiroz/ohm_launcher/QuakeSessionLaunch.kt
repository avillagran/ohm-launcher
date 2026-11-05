package cl.villagranquiroz.ohm_launcher

import java.io.File
import java.net.InetAddress

/** A manually chosen SSH endpoint, not an Omi owner or a Link enrollment. No credentials. */
enum class QuakeSshMode { SHELL, HERDR }

data class QuakeSshHost(val host: String, val user: String, val port: Int, val mode: QuakeSshMode) {
    init {
        require(host.length in 1..253 && !host.startsWith('-')) { "Invalid SSH host" }
        if (':' in host) {
            require(host.all { it in "0123456789abcdefABCDEF:" || it == '.' } &&
                runCatching { InetAddress.getByName(host).address.size == 16 }.getOrDefault(false)) { "Invalid SSH host" }
        } else {
            require(host.split('.').all { it.length in 1..63 &&
                Regex("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?").matches(it) }) { "Invalid SSH host" }
        }
        require(Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}").matches(user)) { "Invalid SSH user" }
        require(port in 1..65535) { "Invalid SSH port" }
    }
}

sealed interface QuakeSessionTarget {
    data object LocalShell : QuakeSessionTarget
    data object LocalHerdr : QuakeSessionTarget
    data class Ssh(val host: QuakeSshHost) : QuakeSessionTarget

    /**
     * An interactive shell in Ohm's optional Linux guest (PRoot), opened by an OWL widget's
     * terminal(...) on a user tap. Its environment is the guest's clean one, not Ohm's.
     */
    class LinuxGuest internal constructor(internal val launch: LinuxGuestLaunch, val title: String) : QuakeSessionTarget
}

/** [environment]/[workingDirectory] replace the phone shell's when set (the Linux guest's). */
internal data class QuakeProcessSpec(
    val executable: String,
    val arguments: List<String>,
    val requiredTool: String?,
    val environment: Map<String, String>? = null,
    val workingDirectory: File? = null,
)

/**
 * Original Ohm launch adapter for third-party runtimes: Herdr (herdrdev/herdr),
 * Dropbear's dbclient and the Termux-packaged Android tools. These runtimes are not ours.
 * Direct argv only: no injected shell command, fallback, downloads or automatic host trust.
 * Remote "exec herdr" is fixed and explicitly selected, never derived from an Omi agent.
 */
internal object QuakeSessionLaunch {
    fun plan(target: QuakeSessionTarget, policy: DistributionPolicy, bin: File, home: File,
        shell: String, linker: String): QuakeProcessSpec = when (target) {
        QuakeSessionTarget.LocalShell -> QuakeProcessSpec(shell, listOf(shell, "-i"), null)
        QuakeSessionTarget.LocalHerdr -> {
            check(policy.allowLocalHerdrRuntime) { "Local Herdr is unavailable in Play" }
            QuakeProcessSpec(linker, listOf(linker, bin.resolve("herdr").absolutePath), "herdr")
        }
        is QuakeSessionTarget.Ssh -> {
            check(policy.allowDirectHostTerminal) { "Direct host terminals are unavailable in Play" }
            val host = target.host
            QuakeProcessSpec(linker, listOf(linker, bin.resolve("dbclient").absolutePath,
                "-t", "-p", host.port.toString(), "-l", host.user, host.host) +
                if (host.mode == QuakeSshMode.HERDR) listOf("exec herdr") else emptyList(), "dbclient")
        }
        // Both distributions: a local guest the user installed, not a remote host.
        is QuakeSessionTarget.LinuxGuest -> QuakeProcessSpec(target.launch.executable,
            listOf(target.launch.executable) + target.launch.arguments, null,
            target.launch.environment, target.launch.workingDirectory)
    }
}
