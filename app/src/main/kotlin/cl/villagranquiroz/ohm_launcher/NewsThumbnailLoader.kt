package cl.villagranquiroz.ohm_launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Pure sizing rules, separate from the Android classes so they can be unit tested. */
internal object NewsThumbnailPolicy {
    const val TARGET_WIDTH = 720
    private const val MAX_PIXELS = 1_600_000L

    /** Largest power of two that keeps [TARGET_WIDTH], raised further for very tall pictures; 0 if undecodable. */
    fun sampleSize(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 0
        var sample = 1
        while (width / (sample * 2) >= TARGET_WIDTH) sample *= 2
        while ((width / sample).toLong() * (height / sample) > MAX_PIXELS) sample *= 2
        return sample
    }
}

/**
 * Card photos, kept in memory only. Call from the main thread. An [ImageView]'s tag holds the URL
 * it currently wants, so a late download never lands in a recycled card.
 */
internal object NewsThumbnailLoader {
    private const val CACHE_KIB = 10 * 1024
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_HOPS = 4
    private const val TOTAL_TIMEOUT_NANOS = 15_000_000_000L
    private const val RETRY_MILLIS = 60_000L

    private val main = Handler(Looper.getMainLooper())
    private val bitmaps = object : LruCache<String, Bitmap>(CACHE_KIB) {
        override fun sizeOf(key: String, value: Bitmap) = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val failedAt = LruCache<String, Long>(64)
    private val pending = HashMap<String, CopyOnWriteArrayList<WeakReference<ImageView>>>()
    private val executor = ThreadPoolExecutor(2, 2, 15L, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "ohm-news-images").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }.apply { allowCoreThreadTimeOut(true) }

    /** Shows the photo at once when cached; hides the view when there is none or it cannot be loaded. */
    fun bind(view: ImageView, url: String?) {
        val unchanged = url != null && view.tag == url && view.drawable != null
        if (unchanged) return
        view.tag = url
        val cached = url?.let(bitmaps::get)
        view.setImageBitmap(cached)
        val failed = url != null && failedAt.get(url)?.let { SystemClock.uptimeMillis() - it < RETRY_MILLIS } == true
        view.visibility = if (url == null || (cached == null && failed)) View.GONE else View.VISIBLE
        if (url != null && cached == null && !failed) enqueue(url, view)
    }

    fun release(view: ImageView) {
        view.tag = null
        view.setImageDrawable(null)
    }

    fun clearCache() {
        bitmaps.evictAll()
        failedAt.evictAll()
    }

    private fun enqueue(url: String, view: ImageView) {
        pending[url]?.let { waiting ->
            if (waiting.none { it.get() === view }) waiting += WeakReference(view)
            return
        }
        val waiting = CopyOnWriteArrayList(listOf(WeakReference(view)))
        pending[url] = waiting
        executor.execute {
            // A fast scroll queues photos that are already off screen when their turn comes.
            val wanted = waiting.any { it.get()?.tag == url }
            val bitmap = if (wanted) runCatching { decode(download(url)) }.getOrNull() else null
            main.post {
                pending.remove(url)
                if (bitmap != null) bitmaps.put(url, bitmap)
                else if (wanted) failedAt.put(url, SystemClock.uptimeMillis())
                for (target in waiting.mapNotNull { it.get() }) {
                    if (target.tag != url) continue
                    when {
                        bitmap != null -> target.setImageBitmap(bitmap)
                        wanted -> target.visibility = View.GONE
                        // Scrolled back into view after the download was skipped.
                        else -> enqueue(url, target)
                    }
                }
            }
        }
    }

    private fun download(url: String): ByteArray {
        val deadline = System.nanoTime() + TOTAL_TIMEOUT_NANOS
        var target = URL(url)
        repeat(MAX_HOPS) {
            if (target.protocol != "https") throw IOException("Insecure image")
            val connection = target.openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 6_000
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("Accept", "image/webp,image/jpeg,image/png,image/*;q=0.8")
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", NewsFetch.USER_AGENT)
                val status = connection.responseCode
                if (status in 300..399) {
                    val location = connection.getHeaderField("Location") ?: throw IOException("Redirect without target")
                    target = URL(target, location)
                    return@repeat
                }
                if (status != HttpURLConnection.HTTP_OK) throw IOException("HTTP $status")
                if (connection.contentLength > MAX_BYTES) throw IOException("Image too large")
                return connection.inputStream.use { input ->
                    GoogleNewsFeed.readBounded(input, MAX_BYTES) { System.nanoTime() < deadline }
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val sample = NewsThumbnailPolicy.sampleSize(options.outWidth, options.outHeight)
        if (sample == 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        options.inPreferredConfig = Bitmap.Config.RGB_565
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
