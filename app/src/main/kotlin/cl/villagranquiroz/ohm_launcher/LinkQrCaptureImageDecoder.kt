package cl.villagranquiroz.ohm_launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/** Bounded image-file decoder. QR pixels and payload never leave this process. */
internal object LinkQrCaptureImageDecoder {
    fun decode(cacheDir: File, lease: LinkQrCaptureFiles.Lease): String? =
        decode(cacheDir, lease, PlatformLinkQrCaptureSyscalls)

    internal fun decode(
        cacheDir: File,
        lease: LinkQrCaptureFiles.Lease,
        syscalls: LinkQrCaptureSyscalls
    ): String? {
        val encoded = readBounded(cacheDir, lease, syscalls) ?: return null
        var bitmap: Bitmap? = null
        var pixels: IntArray? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
            val sample = LinkQrCaptureFiles.sampleSize(bounds.outWidth, bounds.outHeight) ?: return null

            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = false
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            bitmap = BitmapFactory.decodeByteArray(encoded, 0, encoded.size, options) ?: return null
            val width = bitmap.width
            val height = bitmap.height
            val pixelCount = width.toLong() * height.toLong()
            if (width !in 1..LinkQrCaptureFiles.MAX_SIDE ||
                height !in 1..LinkQrCaptureFiles.MAX_SIDE ||
                pixelCount > LinkQrCaptureFiles.MAX_PIXELS || pixelCount > Int.MAX_VALUE) return null

            pixels = IntArray(pixelCount.toInt())
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            LinkQrImageDecoder.decode(pixels, width, height)
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            pixels?.fill(0)
            bitmap?.recycle()
            encoded.fill(0)
        }
    }

    private fun readBounded(
        cacheDir: File,
        lease: LinkQrCaptureFiles.Lease,
        syscalls: LinkQrCaptureSyscalls
    ): ByteArray? {
        val declaredSize = LinkQrCaptureFiles.validatedReadSize(cacheDir, lease, syscalls) ?: return null
        return try {
            // FileInputStream owns this descriptor; use closes it exactly once. The immediately
            // following fstat verifies what the path actually opened before any bytes are read.
            FileInputStream(lease.file).use { input ->
                if (!LinkQrCaptureFiles.isExpectedOpenStream(cacheDir, lease, input.fd, syscalls)) return null
                val output = ClearableByteArrayOutputStream(minOf(declaredSize.toInt(), 64 * 1024))
                val buffer = ByteArray(8192)
                var total = 0L
                try {
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > LinkQrCaptureFiles.MAX_FILE_BYTES) return null
                        output.write(buffer, 0, read)
                    }
                    if (total == 0L || total > LinkQrCaptureFiles.MAX_FILE_BYTES) null
                    else output.toByteArray()
                } finally {
                    buffer.fill(0)
                    output.clear()
                }
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private class ClearableByteArrayOutputStream(initialCapacity: Int) : ByteArrayOutputStream(initialCapacity) {
        fun clear() {
            buf.fill(0)
            reset()
        }
    }
}
