package cl.villagranquiroz.ohm_launcher

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID

/** File operations required by the private Herdr journal. */
internal interface HerdrJournalIo {
    fun read(file: File, maximumBytes: Int): ByteArray?
    fun writeAtomically(file: File, content: ByteArray)
}

/** Owns the output descriptor across the write, close-before-rename, and failure-cleanup steps. */
internal class HerdrJournalWriteDescriptorOwner(
    private val closeDescriptor: (FileDescriptor) -> Unit,
) {
    private var descriptor: FileDescriptor? = null

    val isOpen: Boolean get() = descriptor != null

    fun own(opened: FileDescriptor) {
        check(descriptor == null) { "Herdr journal writer already owns a descriptor" }
        descriptor = opened
    }

    fun requireDescriptor(): FileDescriptor = checkNotNull(descriptor)

    fun closeBeforeCommit() {
        val owned = descriptor ?: return
        descriptor = null
        closeDescriptor(owned)
    }

    fun closeDuringCleanup(failure: Throwable?): Throwable? {
        val owned = descriptor ?: return failure
        descriptor = null
        return try {
            closeDescriptor(owned)
            failure
        } catch (closeError: Throwable) {
            if (failure == null) closeError else {
                if (closeError !== failure) failure.addSuppressed(closeError)
                failure
            }
        }
    }
}

/** API-21-compatible filesystem operations with no-follow descriptor validation. */
internal object AndroidHerdrJournalIo : HerdrJournalIo {
    override fun read(file: File, maximumBytes: Int): ByteArray? {
        require(maximumBytes >= 0)
        val target = file.absoluteFile
        val parent = checkNotNull(target.parentFile)
        val parentStat = statOrNull(parent.absolutePath) ?: return null
        requireDirectory(parentStat)
        statOrNull(target.absolutePath)?.let(::requireRegularFile)

        val descriptor = try {
            Os.open(target.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return null
            throw error
        }
        return readOpenedDescriptor(descriptor, maximumBytes)
    }

    // FileInputStream(FileDescriptor) is non-owning on Android API 24, so this owner must close it.
    internal fun readOpenedDescriptor(
        descriptor: FileDescriptor,
        maximumBytes: Int,
        openedSize: (FileDescriptor) -> Long = { opened ->
            val openedStat = Os.fstat(opened)
            requireRegularFile(openedStat)
            openedStat.st_size
        },
        openStream: (FileDescriptor) -> InputStream = { opened -> FileInputStream(opened) },
        closeDescriptor: (FileDescriptor) -> Unit = { opened -> Os.close(opened) },
    ): ByteArray {
        var failure: Throwable? = null
        try {
            require(maximumBytes >= 0)
            val size = openedSize(descriptor)
            require(size in 0..maximumBytes.toLong()) { "Herdr journal is too large" }
            return openStream(descriptor).use { stream ->
                val output = ByteArrayOutputStream(size.toInt())
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = stream.read(buffer, 0, minOf(buffer.size, maximumBytes + 1 - total))
                    if (count < 0) break
                    if (count == 0) continue
                    total += count
                    require(total <= maximumBytes) { "Herdr journal is too large" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            try {
                closeDescriptor(descriptor)
            } catch (closeError: Throwable) {
                val readFailure = failure
                if (readFailure == null) throw closeError
                if (closeError !== readFailure) readFailure.addSuppressed(closeError)
            }
        }
    }

    override fun writeAtomically(file: File, content: ByteArray) {
        val target = file.absoluteFile
        val parent = checkNotNull(target.parentFile)
        ensureParentDirectory(parent)
        statOrNull(target.absolutePath)?.let(::requireRegularFile)

        val descriptorOwner = HerdrJournalWriteDescriptorOwner { opened -> Os.close(opened) }
        var temporaryPath: String? = null
        var failure: Throwable? = null
        try {
            var attempts = 0
            while (!descriptorOwner.isOpen && attempts < MAX_TEMP_CREATE_ATTEMPTS) {
                val candidate = File(parent, ".herdr-pending-${UUID.randomUUID()}.tmp").absolutePath
                try {
                    descriptorOwner.own(Os.open(candidate,
                        OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW,
                        PRIVATE_FILE_MODE))
                    temporaryPath = candidate
                } catch (error: ErrnoException) {
                    if (error.errno != OsConstants.EEXIST) throw error
                }
                attempts++
            }
            check(descriptorOwner.isOpen && temporaryPath != null) { "Could not create a private Herdr journal temporary file" }
            val output = descriptorOwner.requireDescriptor()
            Os.fchmod(output, PRIVATE_FILE_MODE)
            var offset = 0
            while (offset < content.size) {
                val written = Os.write(output, content, offset, content.size - offset)
                check(written > 0) { "Could not write the Herdr journal temporary file" }
                offset += written
            }
            Os.fsync(output)
            descriptorOwner.closeBeforeCommit()
            Os.rename(checkNotNull(temporaryPath), target.absolutePath)
            temporaryPath = null
        } catch (error: Throwable) {
            failure = error
        } finally {
            failure = descriptorOwner.closeDuringCleanup(failure)
            temporaryPath?.let { path -> failure = cleanup(failure) { Os.remove(path) } }
        }
        failure?.let { throw it }
    }

    private fun statOrNull(path: String): StructStat? = try {
        Os.lstat(path)
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) null else throw error
    }

    private fun ensureParentDirectory(parent: File) {
        val before = statOrNull(parent.absolutePath)
        if (before != null) {
            requireDirectory(before)
            return
        }
        parent.mkdirs()
        requireDirectory(checkNotNull(statOrNull(parent.absolutePath)) { "Herdr journal directory is unavailable" })
    }

    private fun requireDirectory(stat: StructStat) {
        check(!OsConstants.S_ISLNK(stat.st_mode) && OsConstants.S_ISDIR(stat.st_mode)) {
            "Herdr journal parent must be a real directory"
        }
    }

    private fun requireRegularFile(stat: StructStat) {
        check(!OsConstants.S_ISLNK(stat.st_mode) && OsConstants.S_ISREG(stat.st_mode)) {
            "Herdr journal must be a regular file, not a symbolic link"
        }
    }

    private fun cleanup(failure: Throwable?, action: () -> Unit): Throwable? = try {
        action()
        failure
    } catch (cleanupError: Throwable) {
        if (failure == null) cleanupError else {
            if (cleanupError !== failure) failure.addSuppressed(cleanupError)
            failure
        }
    }

    private const val PRIVATE_FILE_MODE = 0x180 // 0600
    private const val MAX_TEMP_CREATE_ATTEMPTS = 8
}
