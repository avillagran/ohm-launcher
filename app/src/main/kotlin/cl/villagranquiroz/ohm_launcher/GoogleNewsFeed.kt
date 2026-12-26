package cl.villagranquiroz.ohm_launcher

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Sections offered by the `-1` page; [topic] is the Google News topic id, null for the front page. */
enum class NewsCategory(val topic: String?) {
    TOP(null),
    LOCAL("NATION"),
    TECH("TECHNOLOGY"),
    BUSINESS("BUSINESS"),
    WORLD("WORLD"),
}

data class NewsItem(
    val headline: String,
    val source: String,
    val link: String,
    /** Epoch milliseconds, or null when the feed omits or garbles `pubDate`. */
    val publishedAt: Long?,
    /** Always HTTPS. */
    val imageUrl: String? = null,
    /** Short plain text, never markup. */
    val summary: String? = null,
    val category: String? = null,
)

/** A Google News edition: interface language, country and the combined `ceid` key. */
data class NewsEdition(val hl: String, val gl: String, val ceid: String) {
    val query: String get() = "hl=$hl&gl=$gl&ceid=$ceid"

    companion object {
        private val FALLBACK = NewsEdition("en-US", "US", "US:en")

        /** Countries Google serves per language; it answers any other pair with its US edition. */
        private val OFFERED = mapOf(
            "es" to setOf("AR", "CL", "CO", "CU", "ES", "MX", "PE", "US", "VE"),
            "en" to setOf(
                "AU", "BW", "CA", "ET", "GB", "GH", "ID", "IE", "IL", "IN", "KE", "LV", "MY", "NA", "NG", "NZ", "PH", "PK",
                "SG", "TZ", "UG", "US", "ZA", "ZW",
            ),
        )

        /** True when the country is unknown or the language is not one we have a list for. */
        fun isOffered(locale: Locale): Boolean = !locale.country.matches(Regex("[A-Z]{2}")) ||
            OFFERED[locale.language]?.contains(locale.country) != false

        /** Unknown combinations degrade to a real edition; Google itself redirects unsupported countries. */
        fun forLocale(locale: Locale): NewsEdition {
            val country = locale.country.uppercase(Locale.ROOT).takeIf { it.matches(Regex("[A-Z]{2}")) }
            // Java still reports the pre-1989 codes for some languages.
            return when (val language = locale.language.lowercase(Locale.ROOT)) {
                "es" -> when {
                    country == "ES" || (country == null && locale.country.isEmpty()) -> simple("es", "ES")
                    else -> (country ?: "CL").let { NewsEdition("es-419", it, "$it:es-419") }
                }
                "en" -> (country ?: "US").let { NewsEdition("en-$it", it, "$it:en") }
                "pt" -> if (country == "PT") NewsEdition("pt-PT", "PT", "PT:pt-150")
                else NewsEdition("pt-BR", "BR", "BR:pt-419")
                "zh" -> when {
                    country == "HK" -> NewsEdition("zh-HK", "HK", "HK:zh-Hant")
                    country == "TW" || locale.script == "Hant" -> NewsEdition("zh-TW", "TW", "TW:zh-Hant")
                    else -> NewsEdition("zh-CN", "CN", "CN:zh-Hans")
                }
                "fr" -> if (country == "CA") NewsEdition("fr-CA", "CA", "CA:fr") else simple("fr", country ?: "FR")
                "in", "id" -> simple("id", country ?: "ID")
                "de", "it", "nl", "pl", "ru", "tr" ->
                    simple(language, country ?: language.uppercase(Locale.ROOT))
                "sv" -> simple(language, country ?: "SE")
                "uk" -> simple(language, country ?: "UA")
                "ja" -> simple(language, "JP")
                "ko" -> simple(language, "KR")
                "hi" -> simple(language, "IN")
                "ar" -> simple(language, country ?: "EG")
                else -> FALLBACK
            }
        }

        private fun simple(language: String, country: String) =
            NewsEdition(language, country, "$country:$language")
    }
}

/** Localized fragments for relative timestamps; the formats take one integer argument. */
data class NewsTimeLabels(
    val justNow: String,
    val minutes: String,
    val hours: String,
    val yesterday: String,
    val days: String,
)

object NewsTime {
    fun parse(value: String): Long? = runCatching {
        ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull()

    /** Empty when the timestamp is unknown, so the card shows the source alone. */
    fun relative(publishedAt: Long?, now: Long, labels: NewsTimeLabels, zone: ZoneId = ZoneId.systemDefault()): String {
        if (publishedAt == null) return ""
        val minutes = (now - publishedAt) / 60_000L
        if (minutes < 1) return labels.justNow
        if (minutes < 60) return labels.minutes.format(minutes)
        if (minutes < 24 * 60) return labels.hours.format(minutes / 60)
        val days = ChronoUnit.DAYS.between(
            Instant.ofEpochMilli(publishedAt).atZone(zone).toLocalDate(),
            Instant.ofEpochMilli(now).atZone(zone).toLocalDate(),
        )
        return if (days <= 1) labels.yesterday else labels.days.format(days)
    }
}

/** Google News URLs, plus the bounded RSS parser shared by every [NewsSource]. */
object GoogleNewsFeed {
    const val HOST = "news.google.com"
    const val MAX_ITEMS = 60
    // El País alone is about 650 KiB.
    const val MAX_BYTES = 1536 * 1024
    private const val MAX_TITLE = 500
    private const val MAX_LINK = 4096
    private const val MAX_SOURCE = 80
    private const val MAX_CATEGORY = 80
    private const val MAX_HTML = 16 * 1024
    private const val SEPARATOR = " - "

    fun url(category: NewsCategory, locale: Locale): String {
        val path = category.topic?.let { "/headlines/section/topic/$it" }.orEmpty()
        return "https://$HOST/rss$path?${NewsEdition.forLocale(locale).query}"
    }

    /** Recent headlines about a country that has no edition of its own. */
    fun countrySearchUrl(locale: Locale): String {
        val query = URLEncoder.encode(locale.getDisplayCountry(locale) + " when:2d", "UTF-8")
        return "https://$HOST/rss/search?q=$query&${NewsEdition.forLocale(locale).query}"
    }

    fun isWebLink(link: String): Boolean = runCatching {
        val uri = URI(link)
        (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && !uri.host.isNullOrBlank()
    }.getOrDefault(false)

    /** Google appends " - Publisher" to every title; [sourceTag] disambiguates headlines with dashes. */
    fun splitTitle(title: String, sourceTag: String? = null): Pair<String, String> {
        val clean = title.trim().replace(WHITESPACE, " ")
        val tag = sourceTag?.trim()?.replace(WHITESPACE, " ").orEmpty()
        if (tag.isNotEmpty()) {
            val headline = clean.removeSuffix(SEPARATOR + tag).trim()
            return headline.ifEmpty { clean } to tag.take(MAX_SOURCE)
        }
        val split = clean.lastIndexOf(SEPARATOR)
        val source = if (split > 0) clean.substring(split + SEPARATOR.length).trim() else ""
        if (source.isEmpty() || source.length > MAX_SOURCE) return clean to ""
        return clean.substring(0, split).trim() to source
    }

    /**
     * Rejects any DTD outright, so neither external entities nor entity expansion can occur.
     * [publisher] names the feed's owner; null means Google News, whose titles end in the publisher.
     */
    fun parse(xml: String, publisher: String? = null): List<NewsItem> {
        if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) {
            throw IOException("Feed declares a DTD")
        }
        val handler = RssHandler(publisher)
        try {
            SAXParserFactory.newInstance().newSAXParser().parse(InputSource(StringReader(xml)), handler)
        } catch (_: EnoughItems) {
            // The item cap was reached; the rest of the document is irrelevant.
        } catch (error: SAXException) {
            throw IOException("Malformed feed", error)
        }
        if (!handler.sawRss) throw IOException("Not an RSS feed")
        return handler.items
    }

    /** Reads at most [limit] bytes; a longer body is an error, never a silently truncated feed. */
    fun readBounded(input: InputStream, limit: Int = MAX_BYTES, keepReading: () -> Boolean = { true }): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            if (!keepReading()) throw IOException("Request abandoned")
            val count = input.read(buffer)
            if (count < 0) return output.toByteArray()
            if (output.size() + count > limit) throw IOException("Feed exceeds $limit bytes")
            output.write(buffer, 0, count)
        }
    }

    private val WHITESPACE = Regex("\\s+")
    private val IMAGE_FILE = Regex("(?i)[^?#]+\\.(?:webp|jpe?g|png)(?:[?#].*)?")

    private class EnoughItems : SAXException("Item cap reached")

    private class RssHandler(private val publisher: String?) : DefaultHandler() {
        val items = mutableListOf<NewsItem>()
        var sawRss = false
        private var inItem = false
        private var field: String? = null
        private val text = StringBuilder()
        private val values = HashMap<String, String>()
        private var content: Pair<Int, String>? = null
        private var thumbnail: Pair<Int, String>? = null
        private var enclosure: String? = null

        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            when (val name = name(localName, qName)) {
                "rss" -> sawRss = true
                "item" -> {
                    inItem = true
                    values.clear()
                    content = null
                    thumbnail = null
                    enclosure = null
                }
                "title", "link", "pubDate", "source", "category", "description", "content:encoded" -> if (inItem) {
                    field = name
                    text.setLength(0)
                }
                "media:content" -> if (inItem && isImage(attributes)) content = widest(content, attributes)
                "media:thumbnail" -> if (inItem) thumbnail = widest(thumbnail, attributes)
                "enclosure" -> if (inItem && enclosure == null &&
                    attributes?.getValue("type").orEmpty().startsWith("image/", true)
                ) enclosure = NewsText.image(attributes?.getValue("url"))
            }
        }

        override fun characters(chars: CharArray, start: Int, length: Int) {
            val limit = when (field) {
                null -> return
                "description", "content:encoded" -> MAX_HTML
                // One extra character is enough to notice an oversized link in addItem.
                else -> MAX_LINK + 1
            }
            text.append(chars, start, length.coerceAtMost(limit - text.length))
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = name(localName, qName)
            if (name == field) {
                // The first category is the section; publishers list tags after it.
                if (name != "category" || values[name].isNullOrBlank()) values[name] = text.toString()
                field = null
            } else if (name == "item") {
                inItem = false
                addItem()
                if (items.size >= MAX_ITEMS) throw EnoughItems()
            }
        }

        private fun addItem() {
            val link = values["link"]?.trim().orEmpty()
            if (link.length > MAX_LINK || !isWebLink(link)) return
            val title = values["title"].orEmpty()
            val (headline, source) = if (publisher == null) splitTitle(title, values["source"])
            else NewsText.collapse(NewsText.decodeEntities(title)) to publisher
            if (headline.isEmpty()) return
            items += NewsItem(
                headline = headline.take(MAX_TITLE),
                source = source,
                link = link,
                publishedAt = values["pubDate"]?.let(NewsTime::parse),
                imageUrl = content?.second ?: thumbnail?.second ?: enclosure
                    ?: NewsText.firstImage(values["description"]) ?: NewsText.firstImage(values["content:encoded"]),
                summary = NewsText.summary(values["description"], headline),
                category = values["category"]?.let(NewsText::collapse)?.take(MAX_CATEGORY)?.ifEmpty { null },
            )
        }

        private fun isImage(attributes: Attributes?): Boolean {
            val type = attributes?.getValue("type").orEmpty()
            return attributes?.getValue("medium").equals("image", true) || type.startsWith("image/", true) ||
                attributes?.getValue("url").orEmpty().matches(IMAGE_FILE)
        }

        /** Keeps the earlier picture on a tie, which includes feeds that never declare a width. */
        private fun widest(current: Pair<Int, String>?, attributes: Attributes?): Pair<Int, String>? {
            val url = NewsText.image(attributes?.getValue("url")) ?: return current
            val width = attributes?.getValue("width")?.trim()?.toIntOrNull() ?: 0
            return if (current == null || width > current.first) width to url else current
        }

        private fun name(localName: String?, qName: String?): String =
            qName?.takeIf(String::isNotEmpty) ?: localName.orEmpty()
    }
}

/** Memory-only cache; entries expire after [ttlMillis] and nothing ever reaches the disk. */
class NewsCache<K : Any>(
    private val maxEntries: Int = 10,
    private val ttlMillis: Long = TTL_MILLIS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Entry(val storedAt: Long, val items: List<NewsItem>)

    private val entries = LinkedHashMap<K, Entry>()

    @Synchronized
    fun get(key: K): List<NewsItem>? {
        val entry = entries[key] ?: return null
        if (clock() - entry.storedAt < ttlMillis) return entry.items
        entries.remove(key)
        return null
    }

    @Synchronized
    fun put(key: K, items: List<NewsItem>) {
        entries.remove(key)
        entries[key] = Entry(clock(), items)
        if (entries.size > maxEntries) entries.remove(entries.keys.first())
    }

    @Synchronized
    fun clear() = entries.clear()

    companion object {
        const val TTL_MILLIS = 10 * 60_000L
    }
}
