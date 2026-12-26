package cl.villagranquiroz.ohm_launcher

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** One cancellable, blocking download of [source]. */
class NewsFetch(val source: NewsSource) {
    @Volatile private var cancelled = false
    @Volatile private var connection: HttpURLConnection? = null

    fun cancel() {
        cancelled = true
        connection?.let { active -> Thread { runCatching { active.disconnect() } }.start() }
    }

    fun execute(): List<NewsItem> {
        val deadline = System.nanoTime() + TOTAL_TIMEOUT_NANOS
        val proceed = { !cancelled && System.nanoTime() < deadline }
        var target = URL(source.url)
        // Every hop must stay on the publisher's domain over HTTPS.
        repeat(MAX_HOPS) {
            if (!proceed()) throw IOException("Request abandoned")
            val host = target.host.lowercase()
            if (target.protocol != "https" || (host != source.domain && !host.endsWith(".${source.domain}"))) {
                throw IOException("Unexpected feed host")
            }
            val active = target.openConnection() as HttpURLConnection
            connection = active
            try {
                active.connectTimeout = 5_000
                active.readTimeout = 6_000
                active.instanceFollowRedirects = false
                active.useCaches = false
                active.setRequestProperty("Accept-Encoding", "identity")
                active.setRequestProperty("Accept", "application/rss+xml, application/xml, text/xml")
                active.setRequestProperty("User-Agent", USER_AGENT)
                val status = active.responseCode
                if (status in 300..399) {
                    val location = active.getHeaderField("Location") ?: throw IOException("Redirect without target")
                    target = URL(target, location)
                    return@repeat
                }
                if (status != HttpURLConnection.HTTP_OK) throw IOException("HTTP $status")
                val raw = active.inputStream
                val body = if (active.contentEncoding.equals("gzip", true)) GZIPInputStream(raw) else raw
                val bytes = body.use { GoogleNewsFeed.readBounded(it, keepReading = proceed) }
                return GoogleNewsFeed.parse(String(bytes, Charsets.UTF_8), source.publisher)
            } finally {
                connection = null
                active.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    companion object {
        /**
         * The platform default would disclose the phone model and build. It must not mention
         * Android either: Cooperativa answers that with a redirect through plain HTTP.
         */
        const val USER_AGENT = "OhmLauncher"
        private const val MAX_HOPS = 4
        private const val TOTAL_TIMEOUT_NANOS = 12_000_000_000L
    }
}

/** [failures] lists the sources missing from [items]. */
class NewsResult(val items: List<NewsItem>, val failures: List<String>)

/**
 * Fetches every source of a [plan] in parallel on [workers] and merges what arrives in time.
 * Run [execute] off the main thread and outside [workers]; [cancel] is safe from any thread.
 */
class NewsRequest(
    private val plan: NewsPlan,
    /** Parsed feeds by URL, shared between categories. */
    private val cache: NewsCache<String>,
    private val workers: ExecutorService,
    private val refresh: Boolean = false,
    private val fetcher: (NewsFetch) -> List<NewsItem> = NewsFetch::execute,
) {
    private class Job(val fetch: NewsFetch, val future: Future<List<NewsItem>>)

    private val jobs = mutableListOf<Job>()
    @Volatile private var cancelled = false

    val isCancelled: Boolean get() = cancelled

    fun cancel() {
        val active = synchronized(jobs) {
            cancelled = true
            jobs.toList()
        }
        for (job in active) {
            if (job.future.isDone) continue
            job.fetch.cancel()
            // Also completes the future, which wakes up a waiting execute().
            job.future.cancel(true)
        }
    }

    /** Fails only when no source at all could be read. */
    fun execute(): NewsResult {
        val batches = LinkedHashMap<NewsSource, List<NewsItem>>()
        val failures = mutableListOf<String>()
        collect(plan.sources, batches, failures)
        var items = NewsMerge.merge(batches)
        if (plan.fallback != null && items.size < ENOUGH_ITEMS) {
            collect(listOf(plan.fallback), batches, failures)
            items = NewsMerge.merge(batches)
        }
        if (batches.isEmpty()) throw IOException(failures.joinToString())
        return NewsResult(items, failures)
    }

    private fun collect(
        sources: List<NewsSource>,
        batches: MutableMap<NewsSource, List<NewsItem>>,
        failures: MutableList<String>,
    ) {
        val completion = ExecutorCompletionService<List<NewsItem>>(workers)
        val waiting = mutableListOf<Job>()
        for (source in sources) {
            val cached = if (refresh) null else cache.get(source.url)
            if (cached != null) {
                batches[source] = cached.filter(source::accepts)
                continue
            }
            val fetch = NewsFetch(source)
            synchronized(jobs) {
                if (cancelled) throw IOException("Request abandoned")
                val future = completion.submit {
                    fetcher(fetch).also { if (it.isNotEmpty()) cache.put(source.url, it) }
                }
                Job(fetch, future).also { jobs += it; waiting += it }
            }
        }
        var deadline = System.nanoTime() + WAIT_NANOS
        while (waiting.isNotEmpty()) {
            val done = completion.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) ?: break
            if (cancelled) throw IOException("Request abandoned")
            val job = waiting.first { it.future === done }
            waiting -= job
            val source = job.fetch.source
            runCatching { done.get() }
                .onSuccess { batches[source] = it.filter(source::accepts) }
                .onFailure { useCached(source, batches, failures, it.cause?.message) }
            // The featured feed may use the whole wait; the others only a short grace period.
            if (batches.isNotEmpty() && waiting.none { it.fetch.source.featured }) {
                deadline = minOf(deadline, System.nanoTime() + GRACE_NANOS)
            }
        }
        // Late feeds are left running: they are bounded, and fill the cache for the next visit.
        for (job in waiting) useCached(job.fetch.source, batches, failures, "timeout")
    }

    private fun useCached(
        source: NewsSource,
        batches: MutableMap<NewsSource, List<NewsItem>>,
        failures: MutableList<String>,
        reason: String?,
    ) {
        val cached = cache.get(source.url)
        if (cached != null) batches[source] = cached.filter(source::accepts)
        else failures += "${source.domain}: $reason"
    }

    private companion object {
        const val ENOUGH_ITEMS = 12
        const val WAIT_NANOS = 9_000_000_000L
        const val GRACE_NANOS = 3_000_000_000L
    }
}
