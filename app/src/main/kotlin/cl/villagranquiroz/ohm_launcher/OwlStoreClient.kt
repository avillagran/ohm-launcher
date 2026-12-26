package cl.villagranquiroz.ohm_launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import dev.omalauncher.widgets.lang.Compiler
import dev.omalauncher.widgets.market.Catalog
import dev.omalauncher.widgets.market.CatalogEntry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Read-only client for Omalauncher's widget store (`SimonSchubert/omarchy-widgets`, published by
 * its CI). The catalog model and parser are upstream's `Catalog`, compiled from the pinned
 * submodule (third_party/omalauncher/upstream). Each widget file is checked against the catalog
 * SHA-256 and then against Ohm's own OWL host, so the gallery reports what really runs here.
 */
internal class OwlStoreClient(
    cacheRoot: File,
    private val fetch: (url: String, maxBytes: Int) -> ByteArray = ::httpsGetBounded,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val cache = File(cacheRoot, "owl-store")

    sealed interface Status {
        data object Compatible : Status
        data object NeedsLinux : Status
        data class NeedsNewerLauncher(val level: Int) : Status
        data class Unsupported(val capability: String) : Status
        data class Failed(val reason: String) : Status
    }

    data class Item(val entry: CatalogEntry, val status: Status)

    /** Catalog entries, reusing a copy younger than [maxAgeMillis]. */
    fun catalog(maxAgeMillis: Long = STALE_MS): List<CatalogEntry> {
        val cached = File(cache, "index.json")
        val fresh = cached.isFile && now() - cached.lastModified() in 0 until maxAgeMillis
        val bytes = if (fresh) cached.readBytes() else {
            fetch(BASE + "index.json", MAX_CATALOG_BYTES).also { writeAtomically(cached, it) }
        }
        return Catalog.parse(bytes.toString(Charsets.UTF_8))
    }

    /** The widget's source bytes, verified against the catalog's SHA-256. */
    fun source(entry: CatalogEntry): ByteArray {
        val sha = entry.sha256.lowercase()
        require(SHA256.matches(sha)) { "Hash de catálogo inválido" }
        val cached = File(cache, "src/$sha.owl")
        if (cached.isFile) {
            val bytes = cached.readBytes()
            if (sha256(bytes) == sha) return bytes
            cached.delete()
        }
        val bytes = fetch(resolve(entry.path), OwlWidgetStore.MAX_BYTES)
        check(sha256(bytes) == sha) { "El archivo descargado no coincide con el SHA-256 del catálogo" }
        writeAtomically(cached, bytes)
        return bytes
    }

    fun status(entry: CatalogEntry): Status = when {
        !entry.supported -> Status.NeedsNewerLauncher(entry.owl)
        entry.needsLinux && !OwlModules.runsLinux -> Status.NeedsLinux
        else -> try {
            OwlWidgetProgram.compile(source(entry).toString(Charsets.UTF_8).removePrefix("﻿"))
            Status.Compatible
        } catch (error: OwlWidgetCapabilityException) {
            Status.Unsupported(error.capability)
        } catch (error: Exception) {
            Status.Failed(error.message.orEmpty().take(160).ifBlank { error.javaClass.simpleName })
        }
    }

    /** Instant status check without downloading the widget source over the network. */
    fun quickStatus(entry: CatalogEntry): Status? = when {
        !entry.supported -> Status.NeedsNewerLauncher(entry.owl)
        entry.needsLinux && !OwlModules.runsLinux -> Status.NeedsLinux
        else -> {
            val sha = entry.sha256.lowercase()
            val cached = if (SHA256.matches(sha)) File(cache, "src/$sha.owl") else null
            if (cached != null && cached.isFile) status(entry) else null
        }
    }

    /** Loads and downsamples a catalog preview image, using memory LRU and disk cache. */
    fun previewBitmap(relativePath: String, targetW: Int, targetH: Int): Bitmap? {
        val safeW = targetW.coerceIn(64, 1280)
        val safeH = targetH.coerceIn(64, 1280)
        val cacheKey = "$relativePath@${safeW}x$safeH"
        previewCache.get(cacheKey)?.let { return it }
        return runCatching {
            val url = resolve(relativePath)
            val diskName = sha256(relativePath.toByteArray(Charsets.UTF_8))
            val diskFile = File(cache, "previews/$diskName.img")
            val bytes = if (diskFile.isFile) {
                diskFile.readBytes()
            } else {
                fetch(url, MAX_PREVIEW_BYTES).also { writeAtomically(diskFile, it) }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= safeW && bounds.outHeight / (sample * 2) >= safeH) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also { bmp ->
                previewCache.put(cacheKey, bmp)
            }
        }.getOrNull()
    }

    /** Every catalog entry with its status; compatible widgets first. */
    fun items(): List<Item> {
        val entries = catalog()
        val pool = Executors.newFixedThreadPool(PARALLEL_DOWNLOADS) { task ->
            Thread(task, "owl-store").apply { isDaemon = true }
        }
        try {
            val futures = entries.map { entry -> pool.submit(Callable { Item(entry, status(entry)) }) }
            return futures.map { it.get(ITEM_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
                .sortedWith(compareBy<Item>({ rank(it.status) }, { it.entry.name.lowercase() }))
        } finally {
            pool.shutdownNow()
        }
    }

    private fun rank(status: Status) = when (status) {
        Status.Compatible -> 0
        is Status.Unsupported -> 1
        is Status.NeedsNewerLauncher -> 2
        Status.NeedsLinux -> 3
        is Status.Failed -> 4
    }

    private fun resolve(path: String): String {
        require(path.isNotEmpty() && !path.startsWith("/") && path.split('/').none { it == ".." || it.isEmpty() } &&
            path.all { it.isLetterOrDigit() || it in "-_./" }) { "Ruta de catálogo inválida" }
        return BASE + path
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val parent = checkNotNull(target.parentFile)
        // Parallel downloads create this directory concurrently; mkdirs() is false for the loser.
        parent.mkdirs()
        check(parent.isDirectory) { "No se pudo crear la caché de la galería" }
        val temporary = File.createTempFile(".store-", ".tmp", parent)
        try {
            temporary.writeBytes(bytes)
            check(temporary.renameTo(target)) { "No se pudo guardar la caché de la galería" }
        } finally {
            temporary.delete()
        }
    }

    companion object {
        /** Where the store's CI publishes index.json and the reviewed widget files (upstream Market.BASE). */
        const val BASE = "https://simonschubert.github.io/omarchy-widgets/"
        const val REPO = "SimonSchubert/omarchy-widgets"
        private const val STALE_MS = 60 * 60 * 1000L
        private const val MAX_CATALOG_BYTES = 8 shl 20
        private const val MAX_PREVIEW_BYTES = 4 shl 20
        private const val PREVIEW_CACHE_BYTES = 8 shl 20
        private const val PARALLEL_DOWNLOADS = 4
        private const val ITEM_TIMEOUT_SECONDS = 60L
        private val SHA256 = Regex("[0-9a-f]{64}")

        private val previewCache = object : LruCache<String, Bitmap>(PREVIEW_CACHE_BYTES) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
        }

        fun trimMemory(evictAll: Boolean) {
            if (evictAll) previewCache.evictAll() else previewCache.trimToSize(PREVIEW_CACHE_BYTES / 2)
        }

        val languageLevel: Int get() = Compiler.LEVEL

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** GET over HTTPS only (redirects included), with a hard size limit. */
internal fun httpsGetBounded(url: String, maxBytes: Int): ByteArray {
    var target = URI(url).toURL()
    repeat(5) {
        require(target.protocol == "https") { "Sólo se admite HTTPS" }
        val connection = target.openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("User-Agent", "OhmLauncher-OwlStore")
        try {
            when (val code = connection.responseCode) {
                in 200..299 -> {
                    val declared = connection.contentLengthLong
                    require(declared <= maxBytes) { "Respuesta demasiado grande" }
                    return connection.inputStream.use { readBounded(it, maxBytes) }
                }
                301, 302, 303, 307, 308 -> {
                    val location = checkNotNull(connection.getHeaderField("Location")) { "Redirección sin destino" }
                    target = target.toURI().resolve(location).toURL()
                }
                else -> error("HTTP $code")
            }
        } finally {
            connection.disconnect()
        }
    }
    error("Demasiadas redirecciones")
}

private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        require(output.size() + count <= maxBytes) { "Respuesta demasiado grande" }
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
