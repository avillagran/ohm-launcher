package cl.villagranquiroz.ohm_launcher

import java.io.File

/**
 * Ohm's optional local Linux guest for OWL widgets: Arch Linux ARM under PRoot.
 * The process/launch boundary follows Omalauncher's linux/Proot.kt (Simon Schubert and
 * contributors, MIT); see docs/omalauncher-arch-integration.md for the adaptation limits.
 * PRoot (GPL-2.0), talloc (LGPL-3.0) and libandroid-shmem (BSD-3-Clause) keep their own
 * licenses; see third_party/arch-runtime/provenance.json.
 *
 * Nothing here downloads, installs or unpacks a rootfs: a guest is usable only when the APK
 * already carries the PRoot runtime and an explicit, separately reviewed installation
 * published the rootfs and its ready marker.
 */
internal interface LinuxGuest {
    val status: LinuxGuestStatus

    /** `sh -c [script]` inside the guest, stderr merged into stdout. The caller owns the process. */
    fun launch(script: String): LinuxGuestLaunch

    /**
     * The host file for absolute guest path [guestPath], following links as the guest would.
     * Null for a link loop or anything not visible to the guest.
     */
    fun hostFile(guestPath: String): File?

    /** Host directories the guest can see; anything read through [hostFile] must stay inside them. */
    val visibleRoots: List<File>

    /** Names of installed pacman packages, read from the local database without starting PRoot. */
    fun installedPackages(): Set<String>
}

/** An executable, its argv and a clean environment: for ProcessBuilder or a terminal session. */
internal data class LinuxGuestLaunch(
    val executable: String,
    val arguments: List<String>,
    val environment: Map<String, String>,
    val workingDirectory: File,
) {
    fun processBuilder(): ProcessBuilder = ProcessBuilder(listOf(executable) + arguments).apply {
        directory(workingDirectory)
        environment().apply {
            clear()
            putAll(this@LinuxGuestLaunch.environment)
        }
        redirectErrorStream(true)
    }
}

internal sealed interface LinuxGuestStatus {
    val usable: Boolean get() = false
    val message: String

    data object Ready : LinuxGuestStatus {
        override val usable get() = true
        override val message get() = "Linux listo"
    }

    /** The guest is AArch64 only, as are the pinned PRoot payloads. */
    data class UnsupportedDevice(val abis: List<String>) : LinuxGuestStatus {
        override val message get() = "Linux necesita un teléfono arm64-v8a"
    }

    /** This APK does not package the PRoot runtime (lib*.so in the native library dir). */
    data class RuntimeMissing(val files: List<String>) : LinuxGuestStatus {
        override val message get() = "Esta compilación no incluye el entorno Linux (${files.joinToString()})"
    }

    /** The runtime is there but no verified Arch rootfs has been installed. */
    data object RootfsMissing : LinuxGuestStatus {
        override val message get() = "Arch Linux no está instalado"
    }
}

/** Where the guest lives: everything under filesDir/linux, the PRoot runtime in the APK's native dir. */
internal class LinuxGuestLayout(
    val nativeLibraryDir: File,
    filesDir: File,
    private val abis: List<String>,
) {
    val root = File(filesDir, "linux")
    val rootfs = File(root, "arch")
    val tmpDir = File(root, "tmp")
    /** A listable stand-in for /sys (apps may only read /sys/devices/system/cpu). */
    val sysDir = File(root, "sys")
    /** Written last by a verified installation; outside the rootfs so the guest can't forge it. */
    val readyMarker = File(root, "rootfs.ready")

    fun native(name: String) = File(nativeLibraryDir, name)

    /** File checks only: cheap enough for validation time. */
    fun status(): LinuxGuestStatus = when {
        GUEST_ABI !in abis -> LinuxGuestStatus.UnsupportedDevice(abis)
        RUNTIME_FILES.any { !native(it).isFile } -> LinuxGuestStatus.RuntimeMissing(RUNTIME_FILES.filter { !native(it).isFile })
        !readyMarker.isFile || !File(rootfs, "usr/bin/bash").isFile -> LinuxGuestStatus.RootfsMissing
        else -> LinuxGuestStatus.Ready
    }

    companion object {
        const val GUEST_ABI = "arm64-v8a"

        /** What tools/prepare_arch_runtime.py produces for jniLibs/arm64-v8a. */
        val RUNTIME_FILES = listOf("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so")
    }
}

/** The PRoot guest. Binds nothing of Ohm's own: no identity, pairing, settings or credential stores. */
internal class ProotLinuxGuest(
    private val layout: LinuxGuestLayout,
    private val timeZone: () -> String = { java.util.TimeZone.getDefault().id },
    private val readLink: (File) -> String? = LinuxGuestPaths::readLink,
) : LinuxGuest {
    override val status: LinuxGuestStatus get() = layout.status()

    /** Guest path prefix → host directory; "/" is the rootfs. */
    private val mounts = listOf("/tmp" to layout.tmpDir, "/dev/shm" to layout.tmpDir, "/" to layout.rootfs)

    override val visibleRoots: List<File> get() = listOf(layout.rootfs, layout.tmpDir)

    /**
     * Resets what only lives as long as our process: guest /tmp and a stale pacman lock, and
     * writes the /sys stand-ins. Call once, before any guest process runs.
     */
    fun prepare() {
        // Never deleteRecursively: guest-made links in /tmp name host paths that File would follow.
        LinuxGuestFs.platform().deleteTree(layout.tmpDir)
        layout.tmpDir.mkdirs()
        for (sub in listOf("devices/system/cpu", "class", "block", "bus", "dev", "fs", "kernel")) File(layout.sysDir, sub).mkdirs()
        File(layout.rootfs, "var/lib/pacman/db.lck").delete()
    }

    override fun launch(script: String): LinuxGuestLaunch = LinuxGuestLaunch(
        executable = layout.native("libproot.so").path,
        arguments = prootArguments(script),
        environment = mapOf(
            "PROOT_LOADER" to layout.native("libproot-loader.so").path,
            "PROOT_TMP_DIR" to layout.tmpDir.path,
            "LD_LIBRARY_PATH" to layout.nativeLibraryDir.path,
        ),
        workingDirectory = layout.root,
    )

    internal fun prootArguments(script: String): List<String> = listOf(
        "--kill-on-exit",
        "--link2symlink",
        "-0",
        "-r", layout.rootfs.path,
        "-b", "/dev",
        "-b", "/proc",
        "-b", "${layout.sysDir.path}:/sys",
        "-b", "/sys/devices/system/cpu",
        "-b", "${layout.tmpDir.path}:/tmp",
        "-b", "${layout.tmpDir.path}:/dev/shm",
        "-w", GUEST_HOME,
        "/usr/bin/env", "-i",
        "HOME=$GUEST_HOME",
        "USER=root",
        "LANG=C.UTF-8",
        "TZ=${timeZone()}",
        "TERM=xterm-256color",
        "PATH=/usr/local/sbin:/usr/local/bin:/usr/bin:/usr/sbin:/root/.local/bin",
        // GNU tar as fake root restores modes with fchmodat(AT_SYMLINK_NOFOLLOW), which fails under PRoot.
        "TAR_OPTIONS=--no-same-permissions",
        "/bin/sh", "-c", script,
    )

    override fun hostFile(guestPath: String): File? = LinuxGuestPaths.resolve(guestPath, mounts, readLink)

    override fun installedPackages(): Set<String> =
        LinuxGuestPackages.installedNames(File(layout.rootfs, "var/lib/pacman/local").list()?.toList().orEmpty())

    companion object {
        const val GUEST_HOME = "/root"
    }
}

/** Guest paths seen from the host, confined to the guest's mounts. */
internal object LinuxGuestPaths {
    private const val MAX_LINKS = 40

    /** `~/x` → `/root/x`; null for a relative path. */
    fun expandHome(path: String): String? = when {
        path == "~" -> ProotLinuxGuest.GUEST_HOME
        path.startsWith("~/") -> ProotLinuxGuest.GUEST_HOME + "/" + path.removePrefix("~/")
        path.startsWith("/") -> path
        else -> null
    }

    /**
     * Walks [guestPath] component by component as the guest kernel would under PRoot: `..` stops
     * at /, a link is read on the host and its target is taken as a guest path (absolute targets
     * restart at the guest root). Each host file is built from a mount's directory plus plain
     * components, so nothing outside [mounts] can be named; loops give null.
     */
    fun resolve(guestPath: String, mounts: List<Pair<String, File>>, readLink: (File) -> String?): File? {
        if (!guestPath.startsWith("/") || '\u0000' in guestPath) return null
        val pending = ArrayDeque(guestPath.split('/'))
        val resolved = ArrayList<String>()
        var links = 0
        while (pending.isNotEmpty()) {
            when (val part = pending.removeFirst()) {
                "", "." -> Unit
                ".." -> resolved.removeLastOrNull()
                else -> {
                    resolved += part
                    val target = readLink(host(resolved, mounts) ?: return null) ?: continue
                    if (++links > MAX_LINKS || target.isEmpty() || '\u0000' in target) return null
                    resolved.removeAt(resolved.lastIndex)
                    if (target.startsWith("/")) resolved.clear()
                    target.split('/').asReversed().forEach(pending::addFirst)
                }
            }
        }
        return host(resolved, mounts)
    }

    private fun host(parts: List<String>, mounts: List<Pair<String, File>>): File? {
        val path = "/" + parts.joinToString("/")
        val (prefix, dir) = mounts.sortedByDescending { it.first.length }
            .firstOrNull { (prefix, _) -> prefix == "/" || path == prefix || path.startsWith("$prefix/") } ?: return null
        val rest = if (prefix == "/") path.removePrefix("/") else path.removePrefix(prefix).removePrefix("/")
        return if (rest.isEmpty()) dir else File(dir, rest)
    }

    /** The target of symlink [file], or null if it isn't one (or doesn't exist). */
    fun readLink(file: File): String? {
        try {
            return android.system.Os.readlink(file.path)
        } catch (_: android.system.ErrnoException) {
            return null
        } catch (_: Throwable) {
            // Off Android (JVM tests): fall through to java.nio.
        }
        return runCatching {
            val path = file.toPath()
            if (java.nio.file.Files.isSymbolicLink(path)) java.nio.file.Files.readSymbolicLink(path).toString() else null
        }.getOrNull()
    }
}
