package cl.villagranquiroz.ohm_launcher

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.locks.ReentrantLock

internal data class LinkQrFileMetadata(val mode: Int, val uid: Int, val size: Long)
internal object LinkQrFileModes {
    const val TYPE_MASK = 0xf000
    const val DIRECTORY = 0x4000
    const val REGULAR = 0x8000
}

/** Android/Linux UAPI flag, independent of the OsConstants public-API level. */
internal object LinkQrFileOpenFlags {
    // NDK 28.2 asm-generic/fcntl.h defines O_CLOEXEC as octal 02000000.
    // Verified for all four shipped Android ABIs at API 24. Keep this in open(),
    // never a subsequent fcntl call that permits descriptor inheritance races.
    const val CLOSE_ON_EXEC = 0x80000
}

/** Injectable Android syscalls; tests exercise the same ownership/control flow as production. */
internal interface LinkQrAndroidStorageSyscalls {
    @Throws(ErrnoException::class) fun open(path: String, flags: Int, mode: Int): FileDescriptor
    fun fstat(fd: FileDescriptor): LinkQrFileMetadata
    fun lstat(path: String): LinkQrFileMetadata
    fun exists(path: String): Boolean
    fun read(fd: FileDescriptor, buffer: ByteArray, offset: Int, byteCount: Int): Int
    fun write(fd: FileDescriptor, buffer: ByteArray, offset: Int, byteCount: Int): Int
    fun fsync(fd: FileDescriptor)
    fun close(fd: FileDescriptor)
    fun mkdir(path: String, mode: Int)
    fun chmod(path: String, mode: Int)
    fun rename(oldPath: String, newPath: String)
    fun remove(path: String)
    fun list(path: String): List<String>
    /** Takes ownership of fd once called, including lock-acquisition failure paths. */
    fun lockExclusive(fd: FileDescriptor): AutoCloseable
    fun currentUid(): Int
}

internal object AndroidLinkQrStorageSyscalls : LinkQrAndroidStorageSyscalls {
    override fun open(path: String, flags: Int, mode: Int): FileDescriptor = Os.open(path, flags, mode)
    override fun fstat(fd: FileDescriptor): LinkQrFileMetadata = Os.fstat(fd).let { LinkQrFileMetadata(it.st_mode, it.st_uid, it.st_size) }
    override fun lstat(path: String): LinkQrFileMetadata = Os.lstat(path).let { LinkQrFileMetadata(it.st_mode, it.st_uid, it.st_size) }
    override fun exists(path: String): Boolean = try { Os.lstat(path); true } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) false else throw error
    }
    override fun read(fd: FileDescriptor, buffer: ByteArray, offset: Int, byteCount: Int): Int = Os.read(fd, buffer, offset, byteCount)
    override fun write(fd: FileDescriptor, buffer: ByteArray, offset: Int, byteCount: Int): Int = Os.write(fd, buffer, offset, byteCount)
    override fun fsync(fd: FileDescriptor) = Os.fsync(fd)
    override fun close(fd: FileDescriptor) = Os.close(fd)
    override fun mkdir(path: String, mode: Int) = Os.mkdir(path, mode)
    override fun chmod(path: String, mode: Int) = Os.chmod(path, mode)
    override fun rename(oldPath: String, newPath: String) = Os.rename(oldPath, newPath)
    override fun remove(path: String) = Os.remove(path)
    override fun list(path: String): List<String> = File(path).list()?.toList() ?: throw IOException("Secure peer directory read failed")
    override fun lockExclusive(fd: FileDescriptor): AutoCloseable {
        val stream = try { FileOutputStream(fd) } catch (error: Throwable) {
            try { Os.close(fd) } catch (closeError: Throwable) { error.addSuppressed(closeError) }
            throw error
        }
        var lock: java.nio.channels.FileLock? = null
        try {
            lock = stream.channel.lock()
            return AutoCloseable {
                closeLockResources(fd, stream, lock)?.let { throw it }
            }
        } catch (error: Throwable) {
            closeLockResources(fd, stream, lock)?.let(error::addSuppressed)
            throw error
        }
    }

    private fun closeLockResources(
        fd: FileDescriptor,
        stream: FileOutputStream,
        lock: java.nio.channels.FileLock?
    ): Throwable? {
        var failure: Throwable? = null
        try { lock?.release() } catch (error: Throwable) { failure = error }
        try { stream.close() } catch (error: Throwable) {
            if (failure == null) failure = error else failure.addSuppressed(error)
        }
        try { Os.close(fd) } catch (error: Throwable) {
            if (failure == null) failure = error else failure.addSuppressed(error)
        }
        return failure
    }
    override fun currentUid(): Int = android.os.Process.myUid()
}

/** Private app-files storage with no-follow opens, exclusive temp files and directory fsync. */
internal class AndroidPrivateLinkQrBlobStorage(
    private val filesDir: File,
    private val syscalls: LinkQrAndroidStorageSyscalls = AndroidLinkQrStorageSyscalls,
    namespace: String = "secure-link"
) : LinkQrAtomicBlobStorage {
    // Public routes never share a target or transaction fences with the sealed trust record.
    private val directory = File(filesDir, namespace.also {
        require(it == "secure-link" || it == "secure-link-endpoints") { "Invalid Link storage namespace" }
    })
    private val target = File(directory, if (namespace == "secure-link") "peer-v1.bin" else "endpoints-v1.json")

    override fun read(): ByteArray? {
        ensureDirectory()
        val present = try { syscalls.exists(target.path) } catch (error: Exception) {
            throw IllegalStateException("Secure peer read failed", error)
        }
        if (!present) return null
        val fd = try { syscalls.open(target.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or LinkQrFileOpenFlags.CLOSE_ON_EXEC, 0) }
        catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return null
            throw IllegalStateException("Secure peer read failed", error)
        } catch (error: Exception) {
            throw IllegalStateException("Secure peer read failed", error)
        }
        return try {
            withOwnedFd(fd) { owned ->
                val stat = syscalls.fstat(owned)
                requirePrivateFile(stat)
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(1024)
                try {
                    while (true) {
                        val count = syscalls.read(owned, buffer, 0, buffer.size)
                        if (count == 0) break
                        if (count < 0) throw IOException("Secure peer read returned an invalid count")
                        require(output.size() + count <= 8192) { "Stored secure peer is unreadable" }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                } finally { buffer.fill(0) }
            }
        } catch (error: Exception) {
            throw IllegalStateException("Secure peer read failed", error)
        }
    }

    override fun writeAtomically(
        bytes: ByteArray,
        commitIfCurrent: (() -> LinkQrCommitOutcome) -> LinkQrCommitOutcome
    ): LinkQrCommitOutcome {
        require(bytes.size in 28..8192) { "Secure peer storage failed" }
        ensureDirectory()
        val temp = File(directory, ".peer-${randomSuffix()}.tmp")
        var renamed = false
        try {
            val fd = syscalls.open(temp.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW or LinkQrFileOpenFlags.CLOSE_ON_EXEC, 0x180)
            withOwnedFd(fd) { owned ->
                var offset = 0
                while (offset < bytes.size) {
                    val count = syscalls.write(owned, bytes, offset, bytes.size - offset)
                    if (count <= 0) throw IOException("Secure peer write made no progress")
                    offset += count
                }
                syscalls.fsync(owned)
            }
            val outcome = commitIfCurrent {
                try {
                    syscalls.rename(temp.path, target.path)
                    renamed = true
                    syncDirectory()
                    LinkQrCommitOutcome.COMMITTED
                } catch (_: Exception) {
                    if (renamed) LinkQrCommitOutcome.INDETERMINATE else LinkQrCommitOutcome.NOT_COMMITTED
                }
            }
            if (!renamed) try { syscalls.remove(temp.path) } catch (_: Exception) { }
            return outcome
        } catch (_: Exception) {
            if (!renamed) try { syscalls.remove(temp.path) } catch (_: Exception) { }
            return if (renamed) LinkQrCommitOutcome.INDETERMINATE else LinkQrCommitOutcome.NOT_COMMITTED
        }
    }

    override fun delete(): Boolean {
        ensureDirectory()
        return try {
            try { syscalls.remove(target.path) } catch (error: ErrnoException) { if (error.errno != OsConstants.ENOENT) throw error }
            syncDirectory()
            true
        } catch (_: Exception) { false }
    }

    /** The lock file provides cross-process serialization; persistent fences carry trust state. */
    override fun acquireExclusiveMutationLock(): AutoCloseable {
        ensureDirectory()
        val processLock = AndroidLinkQrStorageTransactions.acquire()
        var fd: FileDescriptor? = null
        var ownershipTransferred = false
        try {
            // Persist both directory entries before any peer operation relies on the lock file.
            syncDirectory(filesDir.path)
            val lockPath = File(directory, ".peer-v1.lock").path
            fd = syscalls.open(lockPath,
                OsConstants.O_RDWR or OsConstants.O_CREAT or OsConstants.O_NOFOLLOW or LinkQrFileOpenFlags.CLOSE_ON_EXEC, 0x180)
            val stat = syscalls.fstat(fd)
            require(stat.mode and LinkQrFileModes.TYPE_MASK == LinkQrFileModes.REGULAR &&
                stat.uid == syscalls.currentUid() && stat.mode and 0x3f == 0 && stat.size == 0L) {
                "Secure peer storage lock unavailable"
            }
            syncDirectory()
            ownershipTransferred = true
            val fileLock = syscalls.lockExclusive(fd)
            val lockOnce = java.util.concurrent.atomic.AtomicBoolean(false)
            return AutoCloseable {
                if (lockOnce.compareAndSet(false, true)) {
                    try { fileLock.close() } finally { processLock.close() }
                }
            }
        } catch (error: Throwable) {
            if (!ownershipTransferred) try { fd?.let(syscalls::close) } catch (closeError: Throwable) {
                error.addSuppressed(closeError)
            }
            try { processLock.close() } catch (unlockError: Throwable) { error.addSuppressed(unlockError) }
            throw IllegalStateException("Secure peer storage lock unavailable", error)
        }
    }

    /** Persist a private operation fence before publishing or deleting peer data. */
    override fun addQuarantineFence(token: String): Boolean {
        if (!FENCE_TOKEN.matches(token)) return false
        val path = fencePath(token)
        val bytes = FENCE_MAGIC + token.toByteArray(Charsets.US_ASCII)
        try {
            ensureDirectory()
            val fd = syscalls.open(path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or
                OsConstants.O_NOFOLLOW or LinkQrFileOpenFlags.CLOSE_ON_EXEC, 0x180)
            withOwnedFd(fd) { owned ->
                var offset = 0
                while (offset < bytes.size) {
                    val count = syscalls.write(owned, bytes, offset, bytes.size - offset)
                    if (count <= 0) throw IOException("Secure peer fence write made no progress")
                    offset += count
                }
                syscalls.fsync(owned)
            }
            syncDirectory()
            return true
        } catch (_: Exception) {
            // Leave any partial marker behind: its presence is fail-closed on restart.
            return false
        } finally { bytes.fill(0) }
    }

    /** Remove only the caller-owned, intact fence; a failed unlink/fsync remains fail-closed. */
    override fun removeQuarantineFence(token: String): Boolean {
        if (!FENCE_TOKEN.matches(token)) return false
        val path = fencePath(token)
        return try {
            ensureDirectory()
            val stat = try { syscalls.lstat(path) } catch (error: ErrnoException) {
                if (error.errno == OsConstants.ENOENT) return true else throw error
            }
            requirePrivateFence(stat)
            val fd = try {
                syscalls.open(path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or LinkQrFileOpenFlags.CLOSE_ON_EXEC, 0)
            } catch (error: ErrnoException) {
                if (error.errno == OsConstants.ENOENT) return true else throw error
            }
            val bytes = withOwnedFd(fd) { owned -> readBounded(owned, FENCE_BYTES) }
            val expected = FENCE_MAGIC + token.toByteArray(Charsets.US_ASCII)
            val valid = try { bytes.contentEquals(expected) } finally { bytes.fill(0); expected.fill(0) }
            if (!valid) return false
            syscalls.remove(path)
            syncDirectory()
            true
        } catch (_: Exception) { false }
    }

    /** Any marker, including malformed marker names, blocks automatic peer restoration. */
    override fun hasQuarantineFences(): Boolean {
        ensureDirectory()
        val entries = syscalls.list(directory.path)
        require(entries.size <= MAX_DIRECTORY_ENTRIES) { "Secure peer storage metadata is unreadable" }
        return entries.any { it.startsWith(FENCE_PREFIX) }
    }

    /** Explicit identity-bound reconciliation may remove only valid, bounded fence records. */
    override fun clearQuarantineFences(): Boolean {
        val entries = try {
            ensureDirectory()
            syscalls.list(directory.path).also { require(it.size <= MAX_DIRECTORY_ENTRIES) }
        } catch (_: Exception) { return false }
        val names = entries.filter { it.startsWith(FENCE_PREFIX) }
        if (names.size > MAX_FENCES || names.any { !FENCE_FILE.matches(it) }) return false
        for (name in names) {
            val token = name.removePrefix(FENCE_PREFIX).removeSuffix(FENCE_SUFFIX)
            if (!removeQuarantineFence(token)) return false
        }
        return try { !hasQuarantineFences() } catch (_: Exception) { false }
    }

    private fun ensureDirectory() {
        if (!directory.exists()) try { syscalls.mkdir(directory.path, 0x1c0) } catch (error: ErrnoException) {
            if (error.errno != OsConstants.EEXIST) throw IllegalStateException("Secure peer storage unavailable", error)
        }
        val stat = try { syscalls.lstat(directory.path) } catch (error: Exception) {
            throw IllegalStateException("Secure peer storage unavailable", error)
        }
        require(stat.mode and LinkQrFileModes.TYPE_MASK == LinkQrFileModes.DIRECTORY && stat.uid == syscalls.currentUid()) { "Secure peer storage unavailable" }
        syscalls.chmod(directory.path, 0x1c0)
    }

    private fun requirePrivateFile(stat: LinkQrFileMetadata) {
        require(stat.mode and LinkQrFileModes.TYPE_MASK == LinkQrFileModes.REGULAR && stat.uid == syscalls.currentUid() && stat.mode and 0x3f == 0 && stat.size in 28..8192) {
            "Stored secure peer is unreadable"
        }
    }

    private fun requirePrivateFence(stat: LinkQrFileMetadata) {
        require(stat.mode and LinkQrFileModes.TYPE_MASK == LinkQrFileModes.REGULAR && stat.uid == syscalls.currentUid() &&
            stat.mode and 0x3f == 0 && stat.size == FENCE_BYTES.toLong()) { "Secure peer fence is unreadable" }
    }

    private fun readBounded(fd: FileDescriptor, maximum: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64)
        try {
            while (true) {
                val count = syscalls.read(fd, buffer, 0, buffer.size)
                if (count == 0) break
                if (count < 0) throw IOException("Secure peer read returned an invalid count")
                require(output.size() + count <= maximum) { "Secure peer fence is unreadable" }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } finally { buffer.fill(0) }
    }

    private fun fencePath(token: String): String = File(directory, "$FENCE_PREFIX$token$FENCE_SUFFIX").path

    private fun syncDirectory() = syncDirectory(directory.path)

    private fun syncDirectory(path: String) {
        val fd = syscalls.open(path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or LinkQrFileOpenFlags.CLOSE_ON_EXEC, 0)
        withOwnedFd(fd) { syscalls.fsync(it) }
    }

    private inline fun <T> withOwnedFd(fd: FileDescriptor, action: (FileDescriptor) -> T): T {
        var owned: FileDescriptor? = fd
        var primary: Throwable? = null
        try {
            return action(fd)
        } catch (error: Throwable) {
            primary = error
            throw error
        } finally {
            val relinquished = owned
            owned = null
            if (relinquished != null) {
                try { syscalls.close(relinquished) } catch (closeError: Throwable) {
                    if (primary != null) primary.addSuppressed(closeError) else throw closeError
                }
            }
        }
    }

    private fun randomSuffix(): String = ByteArray(12).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val FENCE_PREFIX = ".fence-"
        private const val FENCE_SUFFIX = ".bin"
        private const val FENCE_BYTES = 36
        private const val MAX_FENCES = 64
        private const val MAX_DIRECTORY_ENTRIES = 128
        private val FENCE_MAGIC = byteArrayOf(0x4f, 0x4c, 0x51, 0x46)
        private val FENCE_TOKEN = Regex("[0-9a-f]{32}")
        private val FENCE_FILE = Regex("\\.fence-[0-9a-f]{32}\\.bin")
    }
}

/** Avoids Java's overlapping-file-lock exception for concurrent channels in this process. */
private object AndroidLinkQrStorageTransactions {
    private val lock = ReentrantLock()
    fun acquire(): AutoCloseable {
        lock.lock()
        return AutoCloseable { lock.unlock() }
    }
}
