package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import android.system.StructStat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileDescriptor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 36])
class LinkQrCaptureBackTest {
    class CaptureFixture : LinkQrCaptureActivity() {
        val model by lazy { Model(cacheDir) }
        override fun captureSyscalls(): LinkQrCaptureSyscalls = model
        override fun privatePhotoUri(file: File): Uri = Uri.parse("content://cl.villagranquiroz.ohm_launcher.fixture/photo")
    }

    /** Models the platform identity/ownership contract while exercising unchanged capture cleanup. */
    class Model(cache: File) : LinkQrCaptureSyscalls {
        private data class Entry(var mode: Int, val inode: Long)
        private val entries = mutableMapOf(cache.path to Entry(0x4000 or 0x1c0, 1))
        private val descriptors = mutableMapOf<FileDescriptor, String>()
        private var inode = 2L
        private fun stat(path: String): StructStat {
            val entry = entries[path] ?: throw ErrnoException("lstat", OsConstants.ENOENT)
            return StructStat(1, entry.inode, entry.mode, 1, getuid(), getuid(), 0, 0, 0, 0, 0, 4096, 0)
        }
        override fun lstat(path: String) = stat(path)
        override fun open(path: String, flags: Int, mode: Int): FileDescriptor {
            check(flags and OsConstants.O_NOFOLLOW != 0)
            if (flags and OsConstants.O_CREAT != 0) {
                if (path in entries) throw ErrnoException("open", OsConstants.EEXIST)
                entries[path] = Entry(0x8000 or mode, inode++)
            }
            stat(path)
            return FileDescriptor().also { descriptors[it] = path }
        }
        override fun fstat(fd: FileDescriptor) = stat(descriptors.getValue(fd))
        override fun fstat(fd: FileDescriptor, pathHint: String) = fstat(fd)
        override fun fchmod(fd: FileDescriptor, mode: Int) {
            val entry = entries.getValue(descriptors.getValue(fd))
            entry.mode = (entry.mode and 0xf000) or mode
        }
        override fun close(fd: FileDescriptor) { check(descriptors.remove(fd) != null) }
        override fun mkdir(path: String, mode: Int) { entries[path] = Entry(0x4000 or mode, inode++) }
        override fun remove(path: String) { entries.remove(path) }
        override fun getuid() = 10024
        fun photoCount() = entries.keys.count { File(it).name.startsWith("capture-") }
        fun allClosed() = descriptors.isEmpty()
    }

    @Test fun dispatcherBackCancelsAndErasesOnlyTheOwnedPhotoLease() {
        val controller = Robolectric.buildActivity(CaptureFixture::class.java).setup()
        val activity = controller.get()
        val camera = shadowOf(activity).nextStartedActivityForResult
        assertNotNull(camera)
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, camera.intent.action)
        assertEquals(1, activity.model.photoCount())
        assertFalse(activity.isFinishing)
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertEquals(0, activity.model.photoCount())
        assertTrue(activity.model.allClosed())
        // A result delivered after Back must not resurrect a cancelled lease or start decoding.
        shadowOf(activity).receiveResult(camera.intent, Activity.RESULT_OK, Intent())
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertEquals(0, activity.model.photoCount())
        controller.pause().stop().destroy()
    }

    @Test fun registeredCameraCancellationUsesTheSameOwnedCleanup() {
        val controller = Robolectric.buildActivity(CaptureFixture::class.java).setup()
        val activity = controller.get()
        val camera = shadowOf(activity).nextStartedActivityForResult
        assertNotNull(camera)
        assertEquals(1, activity.model.photoCount())
        shadowOf(activity).receiveResult(camera.intent, Activity.RESULT_CANCELED, null)
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertEquals(0, activity.model.photoCount())
        assertTrue(activity.model.allClosed())
        controller.pause().stop().destroy()
    }
}
