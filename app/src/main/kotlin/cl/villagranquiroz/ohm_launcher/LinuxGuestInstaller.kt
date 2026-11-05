package cl.villagranquiroz.ohm_launcher

import android.content.Context
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Explicit, user-confirmed installation of the Arch Linux ARM rootfs for the OWL Linux guest.
 *
 * The stages follow Omalauncher's linux/Bootstrap.kt (Simon Schubert and contributors, MIT):
 * download, unpack without boot, firmware, kernel modules or device nodes, configure the files
 * PRoot needs (resolv.conf, hosts, locale, mirrors, pacman.conf), check that the kernel lets a
 * traced process fork, initialise the pacman keyring and drop the unusable kernel packages.
 * Unlike upstream, the tarball is pinned by size and SHA-256 and fetched over HTTPS only, every
 * entry is confined to the rootfs, the system is unpacked into a staging directory, and
 * `filesDir/linux/rootfs.ready` is written last. Arch Linux ARM is its own project; nothing here
 * is affiliated with it.
 */
internal object ArchRootfsPin {
    /** HTTPS mirrors serving the same build; tried in order. */
    val URLS = listOf(
        "https://fl.us.mirror.archlinuxarm.org/os/ArchLinuxARM-aarch64-latest.tar.gz",
        "https://ca.us.mirror.archlinuxarm.org/os/ArchLinuxARM-aarch64-latest.tar.gz",
    )

    /**
     * The 2026-08-05 build (Last-Modified Wed, 05 Aug 2026 12:41:36 GMT). Its md5 matched the
     * published .md5 and its .sig verified against the Arch Linux ARM Build System key
     * 68B3537F39A313B3E574D06777193F152BDBE6A6 when pinned. "latest" moves: once the mirrors
     * publish a newer build, installation fails the hash check until this pin is updated.
     */
    const val BUILD = "2026-08-05"
    const val BYTES = 829_367_415L
    const val SHA256 = "42a4eeaa038994ffd31fa173256ef2f0ef511358eeb41b9ea1f8626391b9b319"

    /** The unpacked system (~730 MB without boot/firmware/modules) plus what pacman adds later. */
    const val SYSTEM_SPACE = 2_100_000_000L

    val downloadMegabytes: Long get() = BYTES / 1_000_000
}

/** One entry of a tar stream, after GNU long names and pax overrides. */
internal class LinuxGuestTarEntry(val name: String, val type: Char, val size: Long, val mode: Int, val linkName: String) {
    val isFile get() = type == '0' || type == '\u0000' || type == '7'
    val isDirectory get() = type == '5'
    val isSymlink get() = type == '2'
    val isHardLink get() = type == '1'
}

/**
 * A minimal streaming tar reader: ustar, GNU long names/links and pax extended headers, which is
 * what the Arch Linux ARM tarballs use. Header checksums are verified; sizes are bounded.
 */
internal class LinuxGuestTarReader(private val input: InputStream) {
    private val header = ByteArray(BLOCK)
    private var remaining = 0L
    private var padding = 0L

    /** The current entry's data; reading past its size returns EOF. */
    val data: InputStream = object : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val value = input.read()
            if (value < 0) throw IOException("Truncated tar entry")
            remaining--
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val count = input.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (count < 0) throw IOException("Truncated tar entry")
            remaining -= count
            return count
        }
    }

    fun next(): LinuxGuestTarEntry? {
        skip(remaining + padding)
        remaining = 0
        padding = 0
        var longName: String? = null
        var longLink: String? = null
        var pax: Map<String, String> = emptyMap()
        while (true) {
            if (!readBlock()) return null
            if (header.all { it == 0.toByte() }) return null
            checkHeader()
            val type = (header[156].toInt() and 0xff).toChar()
            val size = number(124, 12)
            if (size < 0) throw IOException("Invalid tar entry size")
            when (type) {
                'L' -> { longName = String(meta(size), Charsets.UTF_8).trimEnd('\u0000'); continue }
                'K' -> { longLink = String(meta(size), Charsets.UTF_8).trimEnd('\u0000'); continue }
                'x' -> { pax = paxRecords(meta(size)); continue }
                'g' -> { meta(size); continue }
            }
            val posix = String(header, 257, 6, Charsets.ISO_8859_1) == "ustar\u0000"
            val prefix = if (posix) string(345, 155) else ""
            val baseName = string(0, 100).let { if (prefix.isNotEmpty()) "$prefix/$it" else it }
            val realSize = pax["size"]?.toLongOrNull() ?: size
            if (realSize < 0) throw IOException("Invalid tar entry size")
            remaining = realSize
            padding = (BLOCK - realSize % BLOCK) % BLOCK
            return LinuxGuestTarEntry(
                name = pax["path"] ?: longName ?: baseName,
                type = type,
                size = realSize,
                mode = number(100, 8).toInt(),
                linkName = pax["linkpath"] ?: longLink ?: string(157, 100),
            )
        }
    }

    private fun readBlock(): Boolean {
        var read = 0
        while (read < BLOCK) {
            val count = input.read(header, read, BLOCK - read)
            if (count < 0) {
                if (read == 0) return false
                throw IOException("Truncated tar header")
            }
            read += count
        }
        return true
    }

    private fun checkHeader() {
        var sum = 0L
        for (i in 0 until BLOCK) sum += if (i in 148..155) 0x20 else header[i].toInt() and 0xff
        if (number(148, 8) != sum) throw IOException("Bad tar header checksum")
    }

    /** Octal, or GNU base-256 when the high bit of the first byte is set. */
    private fun number(offset: Int, length: Int): Long {
        if (header[offset].toInt() and 0x80 != 0) {
            var value = (header[offset].toLong() and 0x7f)
            for (i in offset + 1 until offset + length) {
                if (value > (Long.MAX_VALUE shr 8)) throw IOException("Tar number overflow")
                value = (value shl 8) or (header[i].toLong() and 0xff)
            }
            return value
        }
        val text = String(header, offset, length, Charsets.ISO_8859_1).trim(' ', '\u0000')
        if (text.isEmpty()) return 0
        return text.toLongOrNull(8) ?: throw IOException("Invalid tar number")
    }

    private fun string(offset: Int, length: Int): String {
        var end = offset
        while (end < offset + length && header[end] != 0.toByte()) end++
        return String(header, offset, end - offset, Charsets.UTF_8)
    }

    /** Data of a metadata entry (long name, pax header), at most [MAX_META] bytes. */
    private fun meta(size: Long): ByteArray {
        if (size > MAX_META) throw IOException("Tar metadata entry too large")
        val bytes = ByteArray(size.toInt())
        var read = 0
        while (read < bytes.size) {
            val count = input.read(bytes, read, bytes.size - read)
            if (count < 0) throw IOException("Truncated tar metadata")
            read += count
        }
        skip((BLOCK - size % BLOCK) % BLOCK)
        return bytes
    }

    private fun skip(count: Long) {
        var left = count
        val buffer = ByteArray(8192)
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) throw IOException("Truncated tar stream")
            left -= n
        }
    }

    companion object {
        private const val BLOCK = 512
        private const val MAX_META = 1L shl 20

        /**
         * "<length> <key>=<value>\n" records; the length counts bytes of the whole record. Values
         * may be binary (xattrs); only path, linkpath and size are used.
         */
        internal fun paxRecords(bytes: ByteArray): Map<String, String> {
            val out = HashMap<String, String>()
            var at = 0
            while (at < bytes.size) {
                var space = at
                while (space < bytes.size && bytes[space] != ' '.code.toByte()) space++
                val length = String(bytes, at, space - at, Charsets.ISO_8859_1).toIntOrNull()
                if (length == null || length <= space - at || at + length > bytes.size) throw IOException("Invalid pax header")
                val record = String(bytes, space + 1, at + length - space - 2, Charsets.UTF_8)
                val equals = record.indexOf('=')
                if (equals > 0) out[record.substring(0, equals)] = record.substring(equals + 1)
                at += length
            }
            return out
        }
    }
}

/** Archive member names and link targets, confined to the rootfs. Pure, so JVM-tested. */
internal object LinuxGuestArchivePaths {
    /**
     * [name] relative to the rootfs ("./usr/bin" → "usr/bin"), null for the root itself. Throws
     * for an absolute path, a `..` component or a NUL: a pinned archive never contains them.
     */
    fun relative(name: String): String? {
        if (name.startsWith("/")) throw SecurityException("Absolute archive path")
        if ('\u0000' in name) throw SecurityException("NUL in archive path")
        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) throw SecurityException("Parent reference in archive path")
        return parts.joinToString("/").ifEmpty { null }
    }

    /**
     * Whether a symlink at [entry] (relative, sanitized) pointing at [target] stays in the rootfs.
     * Absolute targets are guest paths: PRoot and [LinuxGuestPaths] resolve them against the
     * rootfs. A relative target may not climb above the rootfs.
     */
    fun linkStaysInside(entry: String, target: String): Boolean {
        if (target.isEmpty() || '\u0000' in target) return false
        if (target.startsWith("/")) return true
        val stack = ArrayList(entry.split('/').dropLast(1))
        for (part in target.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isEmpty()) return false else stack.removeAt(stack.lastIndex)
                else -> stack += part
            }
        }
        return true
    }

    /** Kernel, firmware and modules are useless under PRoot; /dev is bound from the host (Bootstrap.kt). */
    fun skipped(path: String): Boolean =
        path == "boot" || path.startsWith("boot/") || path == "dev" || path.startsWith("dev/") ||
            path.startsWith("usr/lib/firmware/") || path.startsWith("usr/lib/modules/")
}

/** File-type checks and link creation that never follow a link. */
internal interface LinuxGuestFs {
    /** 'd', 'f', 'l' or 'o'ther; null when nothing is there. */
    fun kind(file: File): Char?
    fun symlink(target: String, link: File)
    fun chmod(file: File, mode: Int)

    /**
     * Deletes [file] and, for a real directory, everything under it, without following links:
     * a guest may leave links to host paths (a link's target is a guest path, but File APIs
     * would follow it on the host), so File.deleteRecursively must never be used on guest trees.
     */
    fun deleteTree(file: File) {
        when (kind(file)) {
            null -> return
            'd' -> {
                chmod(file, 0x1c0)
                file.list()?.forEach { deleteTree(File(file, it)) }
            }
        }
        if (!file.delete() && kind(file) != null) throw IOException("Cannot delete ${file.name}")
    }

    companion object {
        fun platform(): LinuxGuestFs = try {
            android.system.Os.getpid()
            AndroidLinuxGuestFs
        } catch (_: Throwable) {
            NioLinuxGuestFs
        }
    }
}

internal object AndroidLinuxGuestFs : LinuxGuestFs {
    override fun kind(file: File): Char? {
        val mode = try {
            android.system.Os.lstat(file.path).st_mode
        } catch (e: android.system.ErrnoException) {
            if (e.errno == android.system.OsConstants.ENOENT) return null
            throw IOException("lstat ${file.name}: ${e.message}", e)
        }
        return when {
            android.system.OsConstants.S_ISLNK(mode) -> 'l'
            android.system.OsConstants.S_ISDIR(mode) -> 'd'
            android.system.OsConstants.S_ISREG(mode) -> 'f'
            else -> 'o'
        }
    }

    override fun symlink(target: String, link: File) = try {
        android.system.Os.symlink(target, link.path)
    } catch (e: android.system.ErrnoException) {
        throw IOException("symlink ${link.name}: ${e.message}", e)
    }

    override fun chmod(file: File, mode: Int) {
        runCatching { android.system.Os.chmod(file.path, mode) }
    }
}

/** java.nio (API 26+ on Android); used off Android, in JVM tests. */
internal object NioLinuxGuestFs : LinuxGuestFs {
    override fun kind(file: File): Char? {
        val attributes = try {
            java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java,
                java.nio.file.LinkOption.NOFOLLOW_LINKS)
        } catch (_: java.nio.file.NoSuchFileException) {
            return null
        }
        return when {
            attributes.isSymbolicLink -> 'l'
            attributes.isDirectory -> 'd'
            attributes.isRegularFile -> 'f'
            else -> 'o'
        }
    }

    override fun symlink(target: String, link: File) {
        java.nio.file.Files.createSymbolicLink(link.toPath(), java.nio.file.Paths.get(target))
    }

    override fun chmod(file: File, mode: Int) {
        runCatching {
            val permissions = HashSet<java.nio.file.attribute.PosixFilePermission>()
            java.nio.file.attribute.PosixFilePermission.values().forEachIndexed { index, permission ->
                if (mode and (0x100 shr index) != 0) permissions += permission
            }
            java.nio.file.Files.setPosixFilePermissions(file.toPath(), permissions)
        }
    }
}

/**
 * Unpacks a tar stream into [root] without ever writing outside it: names are sanitized, every
 * parent is checked to be a real directory (not a link an earlier entry planted), files replace
 * links instead of writing through them, and hard links are copies of regular files already
 * unpacked. setuid/setgid bits are dropped; the owner keeps read/write access.
 */
internal class LinuxGuestRootfsExtractor(
    private val root: File,
    private val fs: LinuxGuestFs,
    private val maxBytes: Long = MAX_BYTES,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private val directories = HashSet<String>()
    var bytes = 0L
        private set
    var entries = 0
        private set

    fun extract(tar: LinuxGuestTarReader, cancelled: () -> Boolean = { false }, onEntry: (Int) -> Unit = {}) {
        check(fs.kind(root) == 'd') { "Rootfs staging directory missing" }
        val buffer = ByteArray(1 shl 16)
        while (true) {
            if (cancelled()) throw LinuxGuestInstallCancelled()
            val entry = tar.next() ?: break
            val path = LinuxGuestArchivePaths.relative(entry.name) ?: continue
            if (LinuxGuestArchivePaths.skipped(path)) continue
            if (++entries > maxEntries) throw IOException("Too many archive entries")
            val file = File(root, path)
            when {
                entry.isDirectory -> {
                    directory(path)
                    fs.chmod(file, entry.mode and 0x1ff or 0x1c0)
                }
                entry.isFile -> {
                    replaceable(path, file)
                    file.outputStream().use { out ->
                        while (true) {
                            val n = tar.data.read(buffer)
                            if (n < 0) break
                            bytes += n
                            if (bytes > maxBytes) throw IOException("Archive expands beyond ${maxBytes shr 20} MiB")
                            out.write(buffer, 0, n)
                        }
                    }
                    fs.chmod(file, entry.mode and 0x1ff or 0x180)
                }
                entry.isSymlink -> {
                    if (!LinuxGuestArchivePaths.linkStaysInside(path, entry.linkName)) {
                        throw SecurityException("Archive link leaves the rootfs: $path")
                    }
                    replaceable(path, file)
                    fs.symlink(entry.linkName, file)
                }
                entry.isHardLink -> {
                    // App storage refuses hard links; copy the (already unpacked) target, as upstream.
                    val targetPath = LinuxGuestArchivePaths.relative(entry.linkName)
                        ?: throw SecurityException("Hard link to the rootfs itself")
                    val target = File(root, targetPath)
                    verifyDirectories(targetPath)
                    if (fs.kind(target) != 'f') throw SecurityException("Hard link target is not a regular file: $path")
                    replaceable(path, file)
                    bytes += target.length()
                    if (bytes > maxBytes) throw IOException("Archive expands beyond ${maxBytes shr 20} MiB")
                    target.inputStream().use { input -> file.outputStream().use { input.copyTo(it, buffer.size) } }
                    fs.chmod(file, entry.mode and 0x1ff or 0x180)
                }
                else -> continue // devices and fifos: /dev is bound from the host
            }
            onEntry(entries)
        }
    }

    /** Makes [path] (and its parents) real directories inside the root. */
    fun directory(path: String) {
        if (path.isEmpty() || path in directories) return
        directory(path.substringBeforeLast('/', ""))
        val file = File(root, path)
        when (fs.kind(file)) {
            null -> if (!file.mkdir()) throw IOException("Cannot create $path")
            'd' -> Unit
            else -> throw SecurityException("Archive path crosses a non-directory: $path")
        }
        directories += path
    }

    /** Parents of [path] must already be real directories (no creation). */
    private fun verifyDirectories(path: String) {
        var parent = path.substringBeforeLast('/', "")
        while (parent.isNotEmpty() && parent !in directories) {
            if (fs.kind(File(root, parent)) != 'd') throw SecurityException("Archive path crosses a non-directory: $path")
            parent = parent.substringBeforeLast('/', "")
        }
    }

    /** Parents made real; whatever file or link is at [file] removed (never a directory). */
    fun replaceable(path: String, file: File) {
        directory(path.substringBeforeLast('/', ""))
        when (fs.kind(file)) {
            null -> Unit
            'd' -> throw SecurityException("Archive replaces a directory: $path")
            else -> if (!file.delete()) throw IOException("Cannot replace $path")
        }
        directories -= path
    }

    companion object {
        /** The pinned build unpacks to ~730 MB; anything far beyond it is not that build. */
        const val MAX_BYTES = 3L shl 30
        const val MAX_ENTRIES = 200_000
    }
}

internal class LinuxGuestInstallCancelled : IOException("cancelled")

/** Host-side first-boot configuration, as Omalauncher's Bootstrap.configure (MIT). */
internal object LinuxGuestFirstBoot {
    /** Arch Linux ARM mirrors; HTTPS first. pacman checks package signatures either way. */
    val MIRRORS = listOf(
        "https://fl.us.mirror.archlinuxarm.org",
        "https://ca.us.mirror.archlinuxarm.org",
        "http://de.mirror.archlinuxarm.org",
        "http://eu.mirror.archlinuxarm.org",
        "http://dk.mirror.archlinuxarm.org",
        "http://mirror.archlinuxarm.org",
    )

    /** Firmware and kernel modules are useless under PRoot; pacman never unpacks them. */
    private const val NO_EXTRACT = "NoExtract = usr/lib/firmware/* usr/lib/modules/*"

    /** pacman drops privileges and sandboxes downloads, which PRoot can't; its low-speed timeout kills slow phones. */
    fun pacmanConf(original: String): String = original
        .replace(Regex("(?m)^(DownloadUser|CheckSpace|DisableSandbox|DisableDownloadTimeout|NoExtract)\\b.*\n"), "")
        .replaceFirst("[options]", "[options]\nDisableSandbox\nDisableDownloadTimeout\n$NO_EXTRACT")

    fun mirrorlist(): String = MIRRORS.joinToString("") { "Server = $it/\$arch/\$repo\n" }

    /** Writes the files PRoot needs into [rootfs]; links in the image (resolv.conf) are replaced, never followed. */
    fun configure(rootfs: File, fs: LinuxGuestFs) {
        val files = LinuxGuestRootfsExtractor(rootfs, fs)
        files.directory("etc/pacman.d")
        fun write(path: String, text: String) {
            files.replaceable(path, File(rootfs, path))
            File(rootfs, path).writeText(text)
            fs.chmod(File(rootfs, path), 0x1a4)
        }
        write("etc/resolv.conf", "nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
        write("etc/hosts", "127.0.0.1 localhost\n::1 localhost\n")
        write("etc/locale.conf", "LANG=C.UTF-8\n")
        write("etc/pacman.d/mirrorlist", mirrorlist())
        val conf = File(rootfs, "etc/pacman.conf")
        check(fs.kind(conf) == 'f') { "pacman.conf missing from the image" }
        write("etc/pacman.conf", pacmanConf(conf.readText()))
        files.directory("root")
    }
}

/** Installation progress for the UI. [fraction] is null when unknown. */
internal data class LinuxGuestInstallProgress(val stage: Stage, val fraction: Float?, val detail: String = "") {
    enum class Stage { Download, Verify, Extract, Configure }
}

internal sealed interface LinuxGuestInstallState {
    data object Idle : LinuxGuestInstallState
    data class Running(val progress: LinuxGuestInstallProgress) : LinuxGuestInstallState
    data object Succeeded : LinuxGuestInstallState
    data object Cancelled : LinuxGuestInstallState
    data class Failed(val reason: Reason, val detail: String) : LinuxGuestInstallState

    enum class Reason { Unsupported, NoSpace, Network, Integrity, Archive, Setup, Kernel }
}

internal class LinuxGuestInstallFailure(val reason: LinuxGuestInstallState.Reason, message: String, cause: Throwable? = null) :
    IOException(message, cause)

/**
 * Downloads, verifies, unpacks and sets up the pinned rootfs. Blocking: run it off the main
 * thread. Nothing happens unless the user confirmed the installation in the UI.
 */
internal class LinuxGuestInstaller(
    private val layout: LinuxGuestLayout,
    private val fs: LinuxGuestFs = LinuxGuestFs.platform(),
    private val open: (URL) -> HttpURLConnection = { url -> url.openConnection() as HttpURLConnection },
    private val urls: List<String> = ArchRootfsPin.URLS,
    private val expectedBytes: Long = ArchRootfsPin.BYTES,
    private val expectedSha256: String = ArchRootfsPin.SHA256,
    private val runGuestSetup: Boolean = true,
) {
    @Volatile private var cancelled = false
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var process: Process? = null

    private val downloads = File(layout.root, "download")
    val partial = File(downloads, "arch-rootfs.tar.gz.part")
    val verified = File(downloads, "arch-rootfs.tar.gz")
    val staging = File(layout.root, "arch.staging")

    fun cancel() {
        cancelled = true
        runCatching { connection?.disconnect() }
        process?.let { runCatching { LinuxGuestProcesses.killTree(it) } }
    }

    private fun checkCancelled() {
        if (cancelled) throw LinuxGuestInstallCancelled()
    }

    fun install(progress: (LinuxGuestInstallProgress) -> Unit) {
        when (val status = layout.status()) {
            LinuxGuestStatus.Ready -> return
            LinuxGuestStatus.RootfsMissing -> Unit
            else -> throw LinuxGuestInstallFailure(LinuxGuestInstallState.Reason.Unsupported, status.message)
        }
        layout.root.mkdirs()
        // A rootfs without the marker is a half-finished earlier attempt; the marker goes last.
        layout.readyMarker.delete()
        tarball(progress)
        checkCancelled()
        unpack(progress)
        checkCancelled()
        if (runGuestSetup) guestSetup(progress)
        checkCancelled()
        val marker = File(layout.root, "rootfs.ready.tmp")
        marker.writeText("${ArchRootfsPin.BUILD} $expectedSha256\n")
        if (!marker.renameTo(layout.readyMarker)) throw IOException("Cannot publish the ready marker")
        verified.delete()
        downloads.delete()
    }

    /** Removes what a cancelled install left: download, staging and an unpublished rootfs. */
    fun discard() {
        partial.delete()
        verified.delete()
        downloads.delete()
        fs.deleteTree(staging)
        if (!layout.readyMarker.isFile) fs.deleteTree(layout.rootfs)
    }

    private fun requireSpace(bytes: Long) {
        val free = layout.root.usableSpace
        if (free in 1 until bytes) {
            throw LinuxGuestInstallFailure(LinuxGuestInstallState.Reason.NoSpace,
                "%.1f GB".format(bytes / 1e9) + " / " + "%.1f GB".format(free / 1e9))
        }
    }

    /** A verified tarball: kept from an earlier attempt or downloaded (resuming a partial one). */
    private fun tarball(progress: (LinuxGuestInstallProgress) -> Unit) {
        downloads.mkdirs()
        if (verified.isFile) {
            progress(LinuxGuestInstallProgress(LinuxGuestInstallProgress.Stage.Verify, null))
            if (verified.length() == expectedBytes && sha256(verified) == expectedSha256) return
            verified.delete()
        }
        requireSpace(expectedBytes - partial.length().coerceAtMost(expectedBytes) + ArchRootfsPin.SYSTEM_SPACE)
        var failure: Exception? = null
        for (url in urls) {
            checkCancelled()
            try {
                download(URL(url), progress)
                failure = null
                break
            } catch (e: LinuxGuestInstallCancelled) {
                throw e
            } catch (e: LinuxGuestInstallFailure) {
                throw e
            } catch (e: IOException) {
                if (cancelled) throw LinuxGuestInstallCancelled()
                failure = e
            }
        }
        failure?.let { throw LinuxGuestInstallFailure(LinuxGuestInstallState.Reason.Network, it.message ?: it.javaClass.simpleName, it) }
        progress(LinuxGuestInstallProgress(LinuxGuestInstallProgress.Stage.Verify, null))
        val size = partial.length()
        val hash = sha256(partial)
        if (size != expectedBytes || hash != expectedSha256) {
            partial.delete()
            throw LinuxGuestInstallFailure(LinuxGuestInstallState.Reason.Integrity, "size $size, sha256 $hash")
        }
        if (!partial.renameTo(verified)) throw IOException("Cannot keep the verified download")
    }

    private fun download(url: URL, progress: (LinuxGuestInstallProgress) -> Unit) {
        require(url.protocol == "https") { "Rootfs downloads use HTTPS only" }
        val have = if (partial.isFile) partial.length() else 0L
        if (have >= expectedBytes) {
            partial.delete()
            return download(url, progress)
        }
        val conn = open(url)
        connection = conn
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
            checkCancelled()
            val code = conn.responseCode
            // HttpURLConnection never follows a redirect to another protocol; check anyway.
            if (conn.url.protocol != "https") throw IOException("Rootfs transport is not HTTPS")
            val resumed = code == HttpURLConnection.HTTP_PARTIAL && have > 0
            if (code != HttpURLConnection.HTTP_OK && !resumed) throw IOException("HTTP $code")
            val start = if (resumed) have else 0L
            val length = conn.contentLengthLong
            if (length > 0 && start + length != expectedBytes) throw IOException("Unexpected size ${start + length}")
            var done = start
            var reported = -1
            conn.inputStream.use { input ->
                java.io.FileOutputStream(partial, resumed).use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        checkCancelled()
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > expectedBytes) throw IOException("Download larger than the pinned rootfs")
                        out.write(buffer, 0, n)
                        val percent = (done * 1000 / expectedBytes).toInt()
                        if (percent != reported) {
                            reported = percent
                            progress(LinuxGuestInstallProgress(LinuxGuestInstallProgress.Stage.Download,
                                done.toFloat() / expectedBytes, "${done / 1_000_000} / ${expectedBytes / 1_000_000} MB"))
                        }
                    }
                    out.fd.sync()
                }
            }
            if (partial.length() != expectedBytes) throw IOException("Download cut short at ${partial.length()} bytes")
        } finally {
            connection = null
            conn.disconnect()
        }
    }

    private fun unpack(progress: (LinuxGuestInstallProgress) -> Unit) {
        fs.deleteTree(staging)
        fs.deleteTree(layout.rootfs)
        requireSpace(ArchRootfsPin.SYSTEM_SPACE)
        if (!staging.mkdirs()) throw IOException("Cannot create the staging directory")
        fs.chmod(staging, 0x1ed)
        progress(LinuxGuestInstallProgress(LinuxGuestInstallProgress.Stage.Extract, 0f))
        val total = verified.length().coerceAtLeast(1)
        try {
            CountingInputStream(verified.inputStream()).use { counted ->
                val tar = LinuxGuestTarReader(GZIPInputStream(counted.buffered(1 shl 16), 1 shl 16))
                LinuxGuestRootfsExtractor(staging, fs).extract(tar, { cancelled }) { count ->
                    if (count % 500 == 0) {
                        progress(LinuxGuestInstallProgress(LinuxGuestInstallProgress.Stage.Extract,
                            counted.count.toFloat() / total, count.toString()))
                    }
                }
            }
            progress(LinuxGuestInstallProgress(LinuxGuestInstallProgress.Stage.Configure, null))
            LinuxGuestFirstBoot.configure(staging, fs)
        } catch (e: LinuxGuestInstallCancelled) {
            throw e
        } catch (e: IOException) {
            runCatching { fs.deleteTree(staging) }
            if (e.message?.contains("ENOSPC") == true) throw LinuxGuestInstallFailure(LinuxGuestInstallState.Reason.NoSpace, e.message.orEmpty(), e)
            throw LinuxGuestInstallFailure(LinuxGuestInstallState.Reason.Archive, e.message ?: e.javaClass.simpleName, e)
        } catch (e: SecurityException) {
            runCatching { fs.deleteTree(staging) }
            throw LinuxGuestInstallFailure(LinuxGuestInstallState.Reason.Archive, e.message ?: "unsafe entry", e)
        }
        if (!staging.renameTo(layout.rootfs)) throw IOException("Cannot publish the rootfs")
    }

    /**
     * Bootstrap.kt's offline setup steps inside the guest: a fork check (some kernels restart
     * every fork of a traced process forever), the pacman keyring, and removal of the kernel
     * and firmware packages whose files were never unpacked.
     */
    private fun guestSetup(progress: (LinuxGuestInstallProgress) -> Unit) {
        val guest = ProotLinuxGuest(layout)
        guest.prepare()
        fun step(script: String, minutes: Long, reason: LinuxGuestInstallState.Reason): String {
            checkCancelled()
            progress(LinuxGuestInstallProgress(LinuxGuestInstallProgress.Stage.Configure, null, script))
            val started = guest.launch(script).processBuilder().start()
            process = started
            val output = StringBuilder()
            val timer = Thread {
                try {
                    Thread.sleep(TimeUnit.MINUTES.toMillis(minutes))
                    LinuxGuestProcesses.killTree(started)
                } catch (_: InterruptedException) {
                }
            }.apply { isDaemon = true; start() }
            try {
                LinuxGuestFiles.forEachLine(started.inputStream) { line ->
                    if (output.length < 16_384) output.appendLine(line)
                    progress(LinuxGuestInstallProgress(LinuxGuestInstallProgress.Stage.Configure, null, line.take(160)))
                }
                val code = started.waitFor()
                checkCancelled()
                if (code != 0) throw LinuxGuestInstallFailure(reason, "exit $code: ${output.toString().trim().takeLast(300)}")
                return output.toString()
            } finally {
                timer.interrupt()
                process = null
                LinuxGuestProcesses.killTree(started)
            }
        }
        val forks = step("echo forks | cat", 1, LinuxGuestInstallState.Reason.Kernel)
        if ("forks" !in forks) throw LinuxGuestInstallFailure(LinuxGuestInstallState.Reason.Kernel, forks.take(300))
        step("pacman-key --init && pacman-key --populate archlinuxarm", 15, LinuxGuestInstallState.Reason.Setup)
        step("pacman -Rdd --noconfirm linux-aarch64 \$(pacman -Qq | grep ^linux-firmware); true", 10,
            LinuxGuestInstallState.Reason.Setup)
    }

    private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
        var count = 0L
            private set

        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
        override fun skip(n: Long): Long = super.skip(n).also { count += it }
    }

    companion object {
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * The one installation of this process, so it outlives the dialog (and the activity) that
 * started it. Listeners are called on the installing thread.
 */
internal object LinuxGuestInstall {
    @Volatile var state: LinuxGuestInstallState = LinuxGuestInstallState.Idle
        private set
    private val listeners = CopyOnWriteArraySet<(LinuxGuestInstallState) -> Unit>()
    @Volatile private var running: LinuxGuestInstaller? = null

    val active: Boolean get() = state is LinuxGuestInstallState.Running

    fun observe(listener: (LinuxGuestInstallState) -> Unit): () -> Unit {
        listeners += listener
        listener(state)
        return { listeners -= listener }
    }

    private fun publish(next: LinuxGuestInstallState) {
        state = next
        listeners.forEach { runCatching { it(next) } }
    }

    /** Starts the installation the user just confirmed; false when one is already running. */
    @Synchronized
    fun start(context: Context): Boolean {
        if (active) return false
        val app = context.applicationContext ?: context
        OwlLinuxModule.attach(app)
        val layout = LinuxGuestLayout(File(app.applicationInfo.nativeLibraryDir), app.filesDir, android.os.Build.SUPPORTED_ABIS.toList())
        val installer = LinuxGuestInstaller(layout)
        running = installer
        publish(LinuxGuestInstallState.Running(LinuxGuestInstallProgress(LinuxGuestInstallProgress.Stage.Download, 0f)))
        Thread({
            var last = 0L
            val result = try {
                installer.install { progress ->
                    val now = System.nanoTime()
                    if (now - last > 250_000_000L || progress.stage != (state as? LinuxGuestInstallState.Running)?.progress?.stage) {
                        last = now
                        publish(LinuxGuestInstallState.Running(progress))
                    }
                }
                OwlLinuxModule.refresh()
                if (OwlLinuxModule.runsLinux) LinuxGuestInstallState.Succeeded
                else LinuxGuestInstallState.Failed(LinuxGuestInstallState.Reason.Setup, OwlLinuxModule.status.message)
            } catch (_: LinuxGuestInstallCancelled) {
                runCatching { installer.discard() }
                LinuxGuestInstallState.Cancelled
            } catch (e: LinuxGuestInstallFailure) {
                LinuxGuestInstallState.Failed(e.reason, e.message.orEmpty())
            } catch (e: Throwable) {
                LinuxGuestInstallState.Failed(LinuxGuestInstallState.Reason.Setup, e.message ?: e.javaClass.simpleName)
            }
            if (result is LinuxGuestInstallState.Failed) {
                runCatching { android.util.Log.w("OhmLinuxInstall", "${result.reason}: ${result.detail.take(300)}") }
            }
            running = null
            publish(result)
        }, "ohm-linux-install").apply { isDaemon = true }.start()
        return true
    }

    fun cancel() {
        running?.cancel()
    }
}
