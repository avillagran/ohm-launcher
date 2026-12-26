package cl.villagranquiroz.ohm_launcher

import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure in-memory coverage: no network, no files. */
class GoogleNewsFeedTest {
    private val spanish = NewsTimeLabels("Ahora", "Hace %1\$d min", "Hace %1\$d h", "Ayer", "Hace %1\$d d")
    private val utc = ZoneId.of("UTC")

    @Test
    fun editionsFollowLanguageAndCountry() {
        fun query(tag: String) = NewsEdition.forLocale(Locale.forLanguageTag(tag)).query
        assertEquals("hl=es-419&gl=CL&ceid=CL:es-419", query("es-CL"))
        assertEquals("hl=es-419&gl=CL&ceid=CL:es-419", query("es-419"))
        assertEquals("hl=es-419&gl=MX&ceid=MX:es-419", query("es-MX"))
        assertEquals("hl=es&gl=ES&ceid=ES:es", query("es-ES"))
        assertEquals("hl=es&gl=ES&ceid=ES:es", query("es"))
        assertEquals("hl=en-US&gl=US&ceid=US:en", query("en-US"))
        assertEquals("hl=en-GB&gl=GB&ceid=GB:en", query("en-GB"))
        assertEquals("hl=pt-BR&gl=BR&ceid=BR:pt-419", query("pt-BR"))
        assertEquals("hl=pt-PT&gl=PT&ceid=PT:pt-150", query("pt-PT"))
        assertEquals("hl=zh-TW&gl=TW&ceid=TW:zh-Hant", query("zh-TW"))
        assertEquals("hl=zh-TW&gl=TW&ceid=TW:zh-Hant", query("zh-Hant"))
        assertEquals("hl=de&gl=AT&ceid=AT:de", query("de-AT"))
        assertEquals("hl=id&gl=ID&ceid=ID:id", query("id"))
        assertEquals("hl=en-US&gl=US&ceid=US:en", query("eu-ES"))
        assertEquals("hl=en-US&gl=US&ceid=US:en", NewsEdition.forLocale(Locale.ROOT).query)
    }

    @Test
    fun everyCategoryBuildsItsOwnHttpsUrl() {
        val locale = Locale.forLanguageTag("es-CL")
        val suffix = "?hl=es-419&gl=CL&ceid=CL:es-419"
        val topic = "https://news.google.com/rss/headlines/section/topic/"
        assertEquals("https://news.google.com/rss$suffix", GoogleNewsFeed.url(NewsCategory.TOP, locale))
        assertEquals("${topic}NATION$suffix", GoogleNewsFeed.url(NewsCategory.LOCAL, locale))
        assertEquals("${topic}TECHNOLOGY$suffix", GoogleNewsFeed.url(NewsCategory.TECH, locale))
        assertEquals("${topic}BUSINESS$suffix", GoogleNewsFeed.url(NewsCategory.BUSINESS, locale))
        assertEquals("${topic}WORLD$suffix", GoogleNewsFeed.url(NewsCategory.WORLD, locale))
    }

    @Test
    fun titlesSplitIntoHeadlineAndSource() {
        assertEquals("Sube el cobre" to "La Tercera", GoogleNewsFeed.splitTitle("Sube el cobre - La Tercera"))
        assertEquals("A - B" to "CNN Chile", GoogleNewsFeed.splitTitle("A - B - CNN Chile"))
        assertEquals(
            "Gana Chile" to "Radio - Uno",
            GoogleNewsFeed.splitTitle("Gana Chile - Radio - Uno", "Radio - Uno"),
        )
        assertEquals("Sin sufijo - real" to "Emol", GoogleNewsFeed.splitTitle("Sin sufijo - real", "Emol"))
        assertEquals("Sin fuente" to "", GoogleNewsFeed.splitTitle("  Sin \n fuente "))
        assertEquals("Titular -" to "", GoogleNewsFeed.splitTitle("Titular - "))
        val longTail = "x".repeat(200)
        assertEquals("Uno - $longTail" to "", GoogleNewsFeed.splitTitle("Uno - $longTail"))
    }

    @Test
    fun parsesItemsAndIgnoresChannelMetadata() {
        val items = GoogleNewsFeed.parse(
            feed(
                """<item><title>Río &amp; mar: “alerta” - CNN Chile</title><link>https://news.google.com/rss/articles/a?oc=5</link>
                <pubDate>Mon, 21 Dec 2026 13:35:00 GMT</pubDate><description>&lt;a href="x"&gt;otro&lt;/a&gt;</description>
                <source url="https://www.cnnchile.com">CNN Chile</source></item>""",
                """<item><title><![CDATA[Solo titular]]></title><link>http://example.org/b</link><pubDate>ayer</pubDate></item>""",
            ),
        )
        assertEquals(2, items.size)
        assertEquals("Río & mar: “alerta”", items[0].headline)
        assertEquals("CNN Chile", items[0].source)
        assertEquals("https://news.google.com/rss/articles/a?oc=5", items[0].link)
        assertEquals(1_797_860_100_000L, items[0].publishedAt)
        assertEquals(NewsItem("Solo titular", "", "http://example.org/b", null), items[1])
    }

    @Test
    fun dropsItemsWithoutTitleOrWithUnsafeLinks() {
        val links = listOf(
            "javascript:alert(1)", "intent://x#Intent;end", "file:///etc/passwd", "content://a/b", "", "https://",
            "https://e.org/" + "a".repeat(5_000),
        )
        val items = links.map { "<item><title>T - S</title><link>$it</link></item>" } +
            "<item><title> </title><link>https://e.org/1</link></item>"
        assertTrue(GoogleNewsFeed.parse(feed(*items.toTypedArray())).isEmpty())
        assertTrue(GoogleNewsFeed.isWebLink("HTTPS://e.org/1"))
        assertFalse(GoogleNewsFeed.isWebLink("https:e.org"))
    }

    @Test
    fun capsItemsAndStopsBeforeLaterContent() {
        val items = (1..70).map { "<item><title>N$it - S</title><link>https://e.org/$it</link></item>" }
        val parsed = GoogleNewsFeed.parse(feed(*items.toTypedArray()) + "<broken")
        assertEquals(GoogleNewsFeed.MAX_ITEMS, parsed.size)
        assertEquals("N60", parsed.last().headline)
    }

    @Test
    fun rejectsDtdsEntitiesAndNonFeeds() {
        val external = """<?xml version="1.0"?><!DOCTYPE rss [<!ENTITY x SYSTEM "https://e.org/x">]>
            <rss><channel><item><title>&x;</title><link>https://e.org</link></item></channel></rss>"""
        for (bad in listOf(external, external.replace("DOCTYPE", "doctype"), "<html><body/></html>", "", "<rss><channel>")) {
            assertThrows(IOException::class.java) { GoogleNewsFeed.parse(bad) }
        }
    }

    @Test
    fun boundedReaderFailsInsteadOfTruncating() {
        assertEquals(100, GoogleNewsFeed.readBounded(ByteArrayInputStream(ByteArray(100)), limit = 100).size)
        assertThrows(IOException::class.java) {
            GoogleNewsFeed.readBounded(ByteArrayInputStream(ByteArray(101)), limit = 100)
        }
        assertThrows(IOException::class.java) {
            GoogleNewsFeed.readBounded(ByteArrayInputStream(ByteArray(1))) { false }
        }
    }

    @Test
    fun relativeTimesUseTheLargestSensibleUnit() {
        val now = NewsTime.parse("Mon, 21 Dec 2026 12:00:00 GMT")!!
        fun ago(minutes: Long) = NewsTime.relative(now - minutes * 60_000L, now, spanish, utc)
        assertEquals("Ahora", ago(0))
        assertEquals("Ahora", ago(-30))
        assertEquals("Hace 15 min", ago(15))
        assertEquals("Hace 59 min", ago(59))
        assertEquals("Hace 2 h", ago(125))
        assertEquals("Hace 23 h", ago(24 * 60 - 1))
        assertEquals("Ayer", ago(24 * 60))
        assertEquals("Hace 2 d", ago(37 * 60))
        assertEquals("Hace 3 d", ago(3 * 24 * 60))
        assertEquals("", NewsTime.relative(null, now, spanish, utc))
        assertNull(NewsTime.parse("not a date"))
    }

    @Test
    fun cacheExpiresPerCategoryAndLocaleAndClears() {
        var now = 0L
        val cache = NewsCache<Pair<NewsCategory, String>>(maxEntries = 2, clock = { now })
        val items = listOf(NewsItem("H", "S", "https://e.org", null))
        val top = NewsCategory.TOP to "es-CL"
        cache.put(top, items)
        assertEquals(items, cache.get(top))
        assertNull(cache.get(NewsCategory.TECH to "es-CL"))
        assertNull(cache.get(NewsCategory.TOP to "en-US"))

        now = 10 * 60_000L - 1
        assertEquals(items, cache.get(top))
        now++
        assertNull(cache.get(top))

        cache.put(top, items)
        cache.put(NewsCategory.TECH to "es-CL", items)
        cache.put(NewsCategory.WORLD to "es-CL", items)
        assertNull(cache.get(top))
        cache.clear()
        assertNull(cache.get(NewsCategory.WORLD to "es-CL"))
    }

    @Test
    fun fetchesOnlyFromThePublisherOverHttps() {
        val google = NewsSource("https://news.google.com/rss", GoogleNewsFeed.HOST)
        val cancelled = NewsFetch(google).apply { cancel() }
        assertThrows(IOException::class.java) { cancelled.execute() }
        // Refused before connecting: another host, a lookalike host and plain HTTP.
        for (url in listOf("https://example.org/rss", "https://evilnews.google.com/rss", "http://news.google.com/rss")) {
            assertThrows(IOException::class.java) { NewsFetch(google.copy(url = url)).execute() }
        }
    }

    private fun feed(vararg items: String) =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><rss version="2.0"><channel><title>Portada</title>
        <link>https://news.google.com/</link>${items.joinToString("")}</channel></rss>"""
}
