package cl.villagranquiroz.ohm_launcher

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.security.SecureRandom

/** Injectable syscall seam. Tests delegate to Android's Os shadow while recording real control flow. */
internal interface LinkQrCaptureSyscalls {
    fun lstat(path: String): StructStat
    fun open(path: String, flags: Int, mode: Int): FileDescriptor
    fun fstat(fd: FileDescriptor): StructStat
    fun fstat(fd: FileDescriptor, pathHint: String): StructStat
    fun fchmod(fd: FileDescriptor, mode: Int)
    fun close(fd: FileDescriptor)
    fun mkdir(path: String, mode: Int)
    fun remove(path: String)
    fun getuid(): Int
}

internal object PlatformLinkQrCaptureSyscalls : LinkQrCaptureSyscalls {
    override fun lstat(path: String) = Os.lstat(path)
    override fun open(path: String, flags: Int, mode: Int) = Os.open(path, flags, mode)
    override fun fstat(fd: FileDescriptor) = Os.fstat(fd)
    override fun fstat(fd: FileDescriptor, pathHint: String) = Os.fstat(fd)
    override fun fchmod(fd: FileDescriptor, mode: Int) = Os.fchmod(fd, mode)
    override fun close(fd: FileDescriptor) = Os.close(fd)
    override fun mkdir(path: String, mode: Int) = Os.mkdir(path, mode)
    override fun remove(path: String) = Os.remove(path)
    override fun getuid() = Os.getuid()
}

/** Exact private camera-photo leases under cacheDir/link-qr. */
internal object LinkQrCaptureFiles {
    const val MAX_SIDE = 1920
    const val MAX_PIXELS = 2_097_152L
    const val MAX_FILE_BYTES = 16L * 1024L * 1024L
    private const val DIRECTORY = "link-qr"
    private const val PREFIX = "capture-"
    private const val SUFFIX = ".jpg"
    private const val MODE_MASK = 0x0fff
    private const val TYPE_MASK = 0xf000
    private const val TYPE_DIRECTORY = 0x4000
    private const val TYPE_REGULAR = 0x8000
    private const val OWNER_ONLY_DIRECTORY = 0x1c0
    private const val OWNER_ONLY_FILE = 0x180
    private val noncePattern = Regex("[0-9a-f]{32}")
    private val random = SecureRandom()

    internal data class Lease(
        val nonce: String,
        val file: File,
        val fileDevice: Long,
        val fileInode: Long,
        val ownerUid: Int,
        val cacheDevice: Long,
        val cacheInode: Long,
        val directoryDevice: Long,
        val directoryInode: Long
    )

    private data class Identity(val device: Long, val inode: Long, val uid: Int)
    private data class Directories(val cache: Identity, val capture: Identity, val file: File)

    fun create(cacheDir: File): Lease? = create(cacheDir, PlatformLinkQrCaptureSyscalls)

    internal fun create(cacheDir: File, syscalls: LinkQrCaptureSyscalls): Lease? {
        val directories = privateDirectories(cacheDir, syscalls, createIfMissing = true) ?: return null
        repeat(8) {
            val nonce = ByteArray(16).also(random::nextBytes).joinToString("") { byte ->
                "%02x".format(byte.toInt() and 0xff)
            }
            val file = File(directories.file, fileName(nonce))
            val descriptor = try {
                syscalls.open(file.path,
                    OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW,
                    OWNER_ONLY_FILE)
            } catch (error: ErrnoException) {
                if (error.errno == OsConstants.EEXIST) return@repeat
                return null
            } catch (_: Exception) {
                return null
            }

            var createdIdentity: Identity? = null
            val fileIdentity = withDescriptor(syscalls, descriptor) { fd ->
                val before = syscalls.fstat(fd)
                val openedIdentity = before.identity()
                createdIdentity = openedIdentity
                if (!before.isRegularFile() || before.st_uid != syscalls.getuid()) return@withDescriptor null

                syscalls.fchmod(fd, OWNER_ONLY_FILE)
                val after = syscalls.fstat(fd)
                if (!after.isRegularFile() || after.identity() != openedIdentity ||
                    after.st_mode and MODE_MASK != OWNER_ONLY_FILE) return@withDescriptor null

                val pathStat = syscalls.lstat(file.path)
                if (!pathStat.isRegularFile() || pathStat.identity() != openedIdentity ||
                    pathStat.st_mode and MODE_MASK != OWNER_ONLY_FILE) return@withDescriptor null
                openedIdentity
            }
            if (fileIdentity == null) {
                createdIdentity?.let { unlinkIfSame(file, it, syscalls) }
                return null
            }

            val currentDirectories = privateDirectories(
                cacheDir, syscalls, createIfMissing = false,
                expectedCache = directories.cache, expectedCapture = directories.capture
            )
            if (currentDirectories == null || currentDirectories != directories) {
                unlinkIfSame(file, fileIdentity, syscalls)
                return null
            }
            val currentFile = inspectFile(file, fileIdentity, OWNER_ONLY_FILE, syscalls)
            if (currentFile == null) {
                unlinkIfSame(file, fileIdentity, syscalls)
                return null
            }
            val currentIdentity = currentFile.identity()
            return Lease(
                nonce, file, currentIdentity.device, currentIdentity.inode, currentIdentity.uid,
                directories.cache.device, directories.cache.inode,
                directories.capture.device, directories.capture.inode
            )
        }
        return null
    }

    fun restore(cacheDir: File, nonce: String, fileName: String): Lease? =
        restore(cacheDir, nonce, fileName, expected = null, syscalls = PlatformLinkQrCaptureSyscalls)

    internal fun restore(cacheDir: File, nonce: String, fileName: String, expected: Lease?): Lease? =
        restore(cacheDir, nonce, fileName, expected, PlatformLinkQrCaptureSyscalls)

    internal fun restore(
        cacheDir: File,
        nonce: String,
        fileName: String,
        expected: Lease?,
        syscalls: LinkQrCaptureSyscalls
    ): Lease? {
        if (!noncePattern.matches(nonce) || fileName != fileName(nonce)) return null
        if (expected != null && (expected.nonce != nonce || expected.file.name != fileName)) return null
        val directories = privateDirectories(
            cacheDir, syscalls, createIfMissing = false,
            expectedCache = expected?.let { Identity(it.cacheDevice, it.cacheInode, it.ownerUid) },
            expectedCapture = expected?.let { Identity(it.directoryDevice, it.directoryInode, it.ownerUid) }
        ) ?: return null
        val file = File(directories.file, fileName)
        if (!isCanonicalChild(directories.file, file)) return null
        val expectedFile = expected?.let { Identity(it.fileDevice, it.fileInode, it.ownerUid) }
        val stat = inspectFile(file, expectedFile, OWNER_ONLY_FILE, syscalls) ?: return null
        val identity = stat.identity()
        return Lease(
            nonce, file, identity.device, identity.inode, identity.uid,
            directories.cache.device, directories.cache.inode,
            directories.capture.device, directories.capture.inode
        )
    }

    /** Removes only the exact owner/inode-bound lease; rmdir cannot remove a directory with other leases. */
    fun erase(cacheDir: File, lease: Lease): Boolean =
        erase(cacheDir, lease, PlatformLinkQrCaptureSyscalls)

    internal fun erase(cacheDir: File, lease: Lease, syscalls: LinkQrCaptureSyscalls): Boolean {
        if (!noncePattern.matches(lease.nonce) || lease.file.name != fileName(lease.nonce)) return false
        val expectedCache = Identity(lease.cacheDevice, lease.cacheInode, lease.ownerUid)
        val expectedCapture = Identity(lease.directoryDevice, lease.directoryInode, lease.ownerUid)
        val directories = privateDirectories(
            cacheDir, syscalls, createIfMissing = false,
            expectedCache = expectedCache, expectedCapture = expectedCapture
        ) ?: return false
        if (lease.file.parentFile?.canonicalFile != directories.file.canonicalFile) return false

        val stat = try {
            syscalls.lstat(lease.file.path)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) {
                removeDirectoryIfEmpty(cacheDir, directories, syscalls)
                return true
            }
            return false
        } catch (_: Exception) {
            return false
        }
        val expectedFile = Identity(lease.fileDevice, lease.fileInode, lease.ownerUid)
        if (!stat.isRegularFile() || stat.identity() != expectedFile) return false
        if (!unlinkIfSame(lease.file, expectedFile, syscalls)) return false
        removeDirectoryIfEmpty(cacheDir, directories, syscalls)
        return true
    }

    /** Returns validated encoded size only after lstat/open(O_NOFOLLOW)/fstat identity checks. */
    internal fun validatedReadSize(cacheDir: File, lease: Lease): Long? =
        validatedReadSize(cacheDir, lease, PlatformLinkQrCaptureSyscalls)

    internal fun validatedReadSize(
        cacheDir: File,
        lease: Lease,
        syscalls: LinkQrCaptureSyscalls
    ): Long? {
        val directories = directoriesForLease(cacheDir, lease, syscalls) ?: return null
        if (lease.file.parentFile?.canonicalFile != directories.file.canonicalFile) return null
        val expected = Identity(lease.fileDevice, lease.fileInode, lease.ownerUid)
        val stat = inspectFile(lease.file, expected, OWNER_ONLY_FILE, syscalls) ?: return null
        return stat.takeIf { it.st_size in 1L..MAX_FILE_BYTES }?.st_size
    }

    /** Confirms the FileInputStream's actual opened inode before any bytes are read. */
    internal fun isExpectedOpenStream(
        cacheDir: File,
        lease: Lease,
        descriptor: FileDescriptor
    ): Boolean = isExpectedOpenStream(cacheDir, lease, descriptor, PlatformLinkQrCaptureSyscalls)

    internal fun isExpectedOpenStream(
        cacheDir: File,
        lease: Lease,
        descriptor: FileDescriptor,
        syscalls: LinkQrCaptureSyscalls
    ): Boolean {
        val directories = directoriesForLease(cacheDir, lease, syscalls) ?: return false
        if (lease.file.parentFile?.canonicalFile != directories.file.canonicalFile) return false
        return try {
            val opened = syscalls.fstat(descriptor, lease.file.path)
            val expected = Identity(lease.fileDevice, lease.fileInode, lease.ownerUid)
            val path = syscalls.lstat(lease.file.path)
            opened.isRegularFile() && opened.identity() == expected &&
                opened.st_mode and MODE_MASK == OWNER_ONLY_FILE &&
                opened.st_size in 1L..MAX_FILE_BYTES &&
                path.isRegularFile() && path.identity() == expected &&
                path.st_mode and MODE_MASK == OWNER_ONLY_FILE
        } catch (_: Exception) {
            false
        }
    }

    /** Smallest power-of-two sample keeping decoded bounds within both caps. */
    fun sampleSize(width: Int, height: Int): Int? {
        if (width <= 0 || height <= 0) return null
        var sample = 1L
        while (true) {
            val decodedWidth = (width.toLong() + sample - 1L) / sample
            val decodedHeight = (height.toLong() + sample - 1L) / sample
            if (decodedWidth <= MAX_SIDE && decodedHeight <= MAX_SIDE &&
                decodedWidth * decodedHeight <= MAX_PIXELS) return sample.toInt()
            if (sample >= (1L shl 30)) return null
            sample = sample shl 1
        }
    }

    private fun directoriesForLease(
        cacheDir: File,
        lease: Lease,
        syscalls: LinkQrCaptureSyscalls
    ): Directories? = privateDirectories(
        cacheDir, syscalls, createIfMissing = false,
        expectedCache = Identity(lease.cacheDevice, lease.cacheInode, lease.ownerUid),
        expectedCapture = Identity(lease.directoryDevice, lease.directoryInode, lease.ownerUid)
    )

    private fun privateDirectories(
        cacheDir: File,
        syscalls: LinkQrCaptureSyscalls,
        createIfMissing: Boolean,
        expectedCache: Identity? = null,
        expectedCapture: Identity? = null
    ): Directories? {
        val cacheIdentity = verifiedDirectory(cacheDir, expectedCache, mode = null, syscalls) ?: return null
        val directory = File(cacheDir, DIRECTORY)
        if (createIfMissing && lstatOrNull(directory, syscalls) == null) {
            try {
                syscalls.mkdir(directory.path, OWNER_ONLY_DIRECTORY)
            } catch (_: Exception) {
                // Another creator may have won; the subsequent no-follow open validates it.
            }
        }
        if (!isCanonicalChild(cacheDir, directory)) return null
        val captureIdentity = verifiedDirectory(
            directory, expectedCapture, OWNER_ONLY_DIRECTORY, syscalls
        ) ?: return null
        return Directories(cacheIdentity, captureIdentity, directory)
    }

    private fun verifiedDirectory(
        directory: File,
        expected: Identity?,
        mode: Int?,
        syscalls: LinkQrCaptureSyscalls
    ): Identity? {
        val before = lstatOrNull(directory, syscalls) ?: return null
        val uid = syscalls.getuid()
        if (!before.isDirectory() || before.st_uid != uid || (expected != null && before.identity() != expected)) {
            return null
        }
        val descriptor = try {
            syscalls.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        } catch (_: Exception) {
            return null
        }
        return withDescriptor(syscalls, descriptor) { fd ->
            val opened = syscalls.fstat(fd)
            val identity = opened.identity()
            if (!opened.isDirectory() || opened.st_uid != uid || identity != before.identity() ||
                (expected != null && identity != expected)) return@withDescriptor null
            if (mode != null) {
                syscalls.fchmod(fd, mode)
                val changed = syscalls.fstat(fd)
                if (!changed.isDirectory() || changed.identity() != identity ||
                    changed.st_mode and MODE_MASK != mode) return@withDescriptor null
            }
            val current = syscalls.lstat(directory.path)
            if (!current.isDirectory() || current.identity() != identity ||
                (mode != null && current.st_mode and MODE_MASK != mode)) return@withDescriptor null
            identity
        }
    }

    private fun inspectFile(
        file: File,
        expected: Identity?,
        requiredMode: Int?,
        syscalls: LinkQrCaptureSyscalls
    ): StructStat? {
        val before = lstatOrNull(file, syscalls) ?: return null
        val uid = syscalls.getuid()
        if (!before.isRegularFile() || before.st_uid != uid ||
            (expected != null && before.identity() != expected) ||
            (requiredMode != null && before.st_mode and MODE_MASK != requiredMode)) return null
        val descriptor = try {
            syscalls.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        } catch (_: Exception) {
            return null
        }
        return withDescriptor(syscalls, descriptor) { fd ->
            val opened = syscalls.fstat(fd)
            val identity = opened.identity()
            if (!opened.isRegularFile() || opened.st_uid != uid || identity != before.identity() ||
                (expected != null && identity != expected) ||
                (requiredMode != null && opened.st_mode and MODE_MASK != requiredMode)) return@withDescriptor null
            val current = syscalls.lstat(file.path)
            if (!current.isRegularFile() || current.identity() != identity ||
                (requiredMode != null && current.st_mode and MODE_MASK != requiredMode)) return@withDescriptor null
            opened
        }
    }

    private fun unlinkIfSame(file: File, expected: Identity, syscalls: LinkQrCaptureSyscalls): Boolean {
        return try {
            val current = syscalls.lstat(file.path)
            if (!current.isRegularFile() || current.identity() != expected) return false
            syscalls.remove(file.path)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun removeDirectoryIfEmpty(cacheDir: File, directories: Directories, syscalls: LinkQrCaptureSyscalls) {
        val current = privateDirectories(
            cacheDir, syscalls, createIfMissing = false,
            expectedCache = directories.cache, expectedCapture = directories.capture
        ) ?: return
        try {
            syscalls.remove(current.file.path)
        } catch (_: Exception) {
            // ENOTEMPTY is expected when another lease still exists.
        }
    }

    private fun isCanonicalChild(parent: File, child: File): Boolean = try {
        child.canonicalFile.parentFile == parent.canonicalFile
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun lstatOrNull(file: File, syscalls: LinkQrCaptureSyscalls): StructStat? = try {
        syscalls.lstat(file.path)
    } catch (_: Exception) {
        null
    }

    private fun <T> withDescriptor(
        syscalls: LinkQrCaptureSyscalls,
        descriptor: FileDescriptor,
        operation: (FileDescriptor) -> T?
    ): T? {
        var result: T? = null
        var successful = false
        try {
            result = operation(descriptor)
            successful = true
        } catch (_: Exception) {
            successful = false
        } finally {
            try {
                syscalls.close(descriptor)
            } catch (_: Exception) {
                successful = false
            }
        }
        return if (successful) result else null
    }

    private fun StructStat.identity() = Identity(st_dev, st_ino, st_uid)
    private fun StructStat.isDirectory() = st_mode and TYPE_MASK == TYPE_DIRECTORY
    private fun StructStat.isRegularFile() = st_mode and TYPE_MASK == TYPE_REGULAR
    private fun fileName(nonce: String) = "$PREFIX$nonce$SUFFIX"
}
