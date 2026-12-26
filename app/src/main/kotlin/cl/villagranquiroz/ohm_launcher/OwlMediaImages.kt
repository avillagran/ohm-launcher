package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Bitmaps for OWL `Image` nodes: downloaded or decoded off the main thread, sampled to the size
 * shown, and kept in a small LRU so a re-render (which rebuilds the views) does not load again.
 * All public calls happen on the main thread.
 */
internal object OwlMediaImages {
    private const val CACHE_BYTES = 24 shl 20
    private const val FAILURE_RETRY_MS = 60_000L
    private const val MAX_PENDING = 64

    private val main = Handler(Looper.getMainLooper())
    private val bitmaps = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount.coerceAtLeast(1)
    }
    private val icons = LruCache<String, Drawable.ConstantState>(64)
    private val failed = LinkedHashMap<String, Long>()
    private val pending = HashMap<String, MutableList<(Bitmap) -> Unit>>()
    private val executor = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "owl-images").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }.apply { allowCoreThreadTimeOut(true) }

    /**
     * The cached bitmap for [key], or null while [produce] runs in the background; [ready] gets the
     * result on the main thread if it succeeds.
     */
    fun bitmap(key: String, produce: () -> Bitmap?, ready: (Bitmap) -> Unit): Bitmap? {
        bitmaps.get(key)?.let { return it }
        failed[key]?.let { at -> if (SystemClock.uptimeMillis() - at < FAILURE_RETRY_MS) return null else failed.remove(key) }
        pending[key]?.let { waiting -> if (waiting.size < 32) waiting += ready; return null }
        if (pending.size >= MAX_PENDING) return null
        pending[key] = mutableListOf(ready)
        executor.execute {
            val result = runCatching(produce).getOrNull()
            main.post {
                val waiting = pending.remove(key).orEmpty()
                if (result == null) {
                    failed[key] = SystemClock.uptimeMillis()
                    if (failed.size > 256) failed.remove(failed.keys.first())
                } else {
                    bitmaps.put(key, result)
                    waiting.forEach { runCatching { it(result) } }
                }
            }
        }
        return null
    }

    fun trimMemory(evictAll: Boolean) {
        if (evictAll) {
            bitmaps.evictAll()
            icons.evictAll()
        } else {
            bitmaps.trimToSize(CACHE_BYTES / 2)
        }
    }

    /** A fresh drawable of [packageName]'s launcher icon (one per view), or null if not installed/visible. */
    fun appIcon(context: Context, packageName: String): Drawable? {
        icons.get(packageName)?.let { return it.newDrawable(context.resources) }
        val icon = runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull() ?: return null
        icon.constantState?.let { icons.put(packageName, it) }
        return icon
    }

    /** Decodes [bytes] sampled down to about [targetW]×[targetH] pixels; null for SVG or anything unreadable. */
    fun decode(bytes: ByteArray, targetW: Int, targetH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = OwlMediaMath.sampleSize(bounds.outWidth, bounds.outHeight, targetW, targetH)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /** GET [url] (http/https), at most [OwlMediaMath.MAX_IMAGE_BYTES]; null on any failure. */
    fun download(url: String): ByteArray? {
        var target = URL(url)
        repeat(4) {
            if (target.protocol != "https" && target.protocol != "http") return null
            val connection = target.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("User-Agent", "OhmLauncher-OWL")
                connection.setRequestProperty("Accept", "image/*")
                val code = connection.responseCode
                if (code in 300..399) {
                    target = URL(target, connection.getHeaderField("Location") ?: return null)
                    return@repeat
                }
                if (code !in 200..299) return null
                if (connection.contentLengthLong > OwlMediaMath.MAX_IMAGE_BYTES) return null
                connection.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (out.size() + n > OwlMediaMath.MAX_IMAGE_BYTES) return null
                        out.write(buffer, 0, n)
                    }
                    return out.toByteArray()
                }
            } finally {
                connection.disconnect()
            }
        }
        return null
    }
}
