package cl.villagranquiroz.ohm_launcher

import android.os.Build
import android.system.ErrnoException
import android.system.OsConstants
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileDescriptor

/** Executes the production storage algorithm with modeled syscalls, not a device-filesystem claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 36])
class LinkQrAndroidOpenFlagsTest {
    private class RecordingSyscalls : LinkQrAndroidStorageSyscalls {
        val files = mutableMapOf<String, ByteArray>()
        val opens = mutableListOf<Pair<String, Int>>()
        private val descriptors = mutableMapOf<FileDescriptor, String>()
        private val offsets = mutableMapOf<FileDescriptor, Int>()
        private val directories = mutableSetOf("/model/link-owned")
        override fun open(path: String, flags: Int, mode: Int): FileDescriptor {
            // The safety bit must already be present at open, not applied later by fcntl.
            check(flags and 0x80000 != 0) { "Atomic close-on-exec missing" }
            check(flags and OsConstants.O_NOFOLLOW != 0) { "No-follow missing" }
            opens += path to flags
            if (flags and OsConstants.O_CREAT != 0) files.putIfAbsent(path, byteArrayOf())
            check(path in files || path in directories)
            return FileDescriptor().also { descriptors[it] = path; offsets[it] = 0 }
        }
        private fun metadata(path: String): LinkQrFileMetadata = when {
            path in directories -> LinkQrFileMetadata(LinkQrFileModes.DIRECTORY or 0x1c0, currentUid(), 0)
            path in files -> LinkQrFileMetadata(LinkQrFileModes.REGULAR or 0x180, currentUid(), files.getValue(path).size.toLong())
            else -> throw ErrnoException("lstat", OsConstants.ENOENT)
        }
        override fun fstat(fd: FileDescriptor) = metadata(descriptors.getValue(fd))
        override fun lstat(path: String) = metadata(path)
        override fun exists(path: String) = path in files || path in directories
        override fun read(fd: FileDescriptor, buffer: ByteArray, offset: Int, byteCount: Int): Int {
            val bytes = files.getValue(descriptors.getValue(fd))
            val position = offsets.getValue(fd)
            val count = minOf(byteCount, bytes.size - position)
            bytes.copyInto(buffer, offset, position, position + count)
            offsets[fd] = position + count
            return count
        }
        override fun write(fd: FileDescriptor, buffer: ByteArray, offset: Int, byteCount: Int): Int {
            val path = descriptors.getValue(fd)
            files[path] = files.getValue(path) + buffer.copyOfRange(offset, offset + byteCount)
            return byteCount
        }
        override fun fsync(fd: FileDescriptor) { check(fd in descriptors) }
        override fun close(fd: FileDescriptor) { check(descriptors.remove(fd) != null); offsets.remove(fd) }
        override fun mkdir(path: String, mode: Int) {
            if (!directories.add(path)) throw ErrnoException("mkdir", OsConstants.EEXIST)
        }
        override fun chmod(path: String, mode: Int) { check(path in directories) }
        override fun rename(oldPath: String, newPath: String) { files[newPath] = checkNotNull(files.remove(oldPath)) }
        override fun remove(path: String) { files.remove(path) }
        override fun list(path: String) = files.keys.filter { File(it).parent == path }.map { File(it).name }
        override fun lockExclusive(fd: FileDescriptor): AutoCloseable = AutoCloseable { close(fd) }
        override fun currentUid() = 10024
        fun assertAllClosed() = assertTrue(descriptors.isEmpty())
    }

    @Test fun allReadWriteLockFenceAndDirectoryOpensAreAtomicCloseOnExec() {
        val syscalls = RecordingSyscalls()
        val store = AndroidPrivateLinkQrBlobStorage(File("/model/link-owned"), syscalls)
        val bytes = ByteArray(32) { it.toByte() }
        assertEquals(LinkQrCommitOutcome.COMMITTED, store.writeAtomically(bytes) { commit -> commit() })
        assertArrayEquals(bytes, store.read())
        store.acquireExclusiveMutationLock().use { }
        val token = "a".repeat(32)
        assertTrue(store.addQuarantineFence(token))
        assertTrue(store.hasQuarantineFences())
        assertTrue(store.removeQuarantineFence(token))
        assertFalse(store.hasQuarantineFences())
        assertTrue(store.delete())
        assertTrue(syscalls.opens.any { it.first.endsWith("peer-v1.bin") })
        assertTrue(syscalls.opens.any { it.first.endsWith(".peer-v1.lock") })
        assertTrue(syscalls.opens.any { File(it.first).name.startsWith(".fence-") })
        syscalls.assertAllClosed()
        if (Build.VERSION.SDK_INT >= 27) {
            assertTrue(syscalls.opens.all { it.second and OsConstants.O_CLOEXEC != 0 })
        }
    }
}
