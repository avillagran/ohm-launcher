package cl.villagranquiroz.ohm_launcher

import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure in-memory coverage: no network, no files. */
class NewsSourcesTest {
    private val workers = Executors.newFixedThreadPool(4) { Thread(it).apply { isDaemon = true } }
    private val hour = 60 * 60_000L

    @After
    fun stopWorkers() {
        workers.shutdownNow()
    }

    private fun tag(language: String, zone: String) =
        NewsRegion.localize(Locale.forLanguageTag(language), zone).toLanguageTag()

    private fun plan(category: NewsCategory, language: String) =
        NewsSources.plan(category, Locale.forLanguageTag(language))

    // region Country

    @Test
    fun timeZoneDecidesTheCountry() {
        val expected = mapOf(
            "America/Santiago" to "CL", "America/Punta_Arenas" to "CL", "Pacific/Easter" to "CL",
            "America/Argentina/Buenos_Aires" to "AR", "America/Argentina/Ushuaia" to "AR", "America/Buenos_Aires" to "AR",
            "America/Mexico_City" to "MX", "America/Monterrey" to "MX", "America/Tijuana" to "MX", "America/Cancun" to "MX",
            "America/Chihuahua" to "MX", "America/Mazatlan" to "MX", "America/Merida" to "MX", "America/Hermosillo" to "MX",
            "America/Bogota" to "CO", "America/Lima" to "PE", "America/Montevideo" to "UY", "America/Asuncion" to "PY",
            "America/La_Paz" to "BO", "America/Guayaquil" to "EC", "America/Caracas" to "VE",
            "America/Sao_Paulo" to "BR", "America/Fortaleza" to "BR", "America/Recife" to "BR", "America/Manaus" to "BR",
            "Europe/Madrid" to "ES", "Atlantic/Canary" to "ES",
            "America/New_York" to "US", "America/Chicago" to "US", "America/Denver" to "US", "America/Los_Angeles" to "US",
            "America/Phoenix" to "US", "America/Anchorage" to "US", "Pacific/Honolulu" to "US", "America/Indiana/Knox" to "US",
            "Europe/London" to "GB", "Europe/Paris" to "FR", "Europe/Berlin" to "DE", "Europe/Rome" to "IT", "Asia/Tokyo" to "JP",
        )
        for ((zone, country) in expected) assertEquals(zone, country, NewsRegion.country(zone, Locale.forLanguageTag("es-ES")))
    }

    @Test
    fun localeCountryIsOnlyTheFallback() {
        assertEquals("ES", NewsRegion.country("Etc/UTC", Locale.forLanguageTag("es-ES")))
        assertNull(NewsRegion.country("GMT-03:00", Locale.forLanguageTag("es")))
        assertNull(NewsRegion.country("Etc/UTC", Locale.forLanguageTag("es-419")))
    }

    @Test
    fun spanishFromSpainInSantiagoReadsTheChileanEdition() {
        assertEquals("es-CL", tag("es-ES", "America/Santiago"))
        assertEquals("es-ES", tag("es-ES", "Europe/Madrid"))
        assertEquals("es-US", tag("es-CL", "America/New_York"))
        assertEquals("es", tag("es", "Etc/UTC"))
        // Otherwise a Taiwanese traveller would get simplified Chinese.
        assertEquals("zh-TW", tag("zh-TW", "Asia/Tokyo"))
        val chile = NewsRegion.localize(Locale.forLanguageTag("es-ES"), "America/Santiago")
        assertTrue(GoogleNewsFeed.url(NewsCategory.LOCAL, chile).endsWith("?hl=es-419&gl=CL&ceid=CL:es-419"))
    }

    // endregion
    // region Plans

    @Test
    fun spanishAlwaysIncludesLaContingencia() {
        for (language in listOf("es", "es-CL", "es-ES", "es-AR", "es-MX", "es-UY", "es-US", "es-DE", "es-419")) {
            for (category in NewsCategory.entries) {
                val featured = plan(category, language).sources.filter { it.featured }
                assertEquals("$language $category", listOf("https://lacontingencia.com/rss.xml"), featured.map { it.url })
            }
            assertNull(plan(NewsCategory.TOP, language).sources.first { it.featured }.sections)
        }
        for (language in listOf("en-US", "pt-BR", "de-DE")) for (category in NewsCategory.entries) {
            assertTrue(plan(category, language).sources.none { it.featured })
        }
    }

    @Test
    fun regionalSourcesFollowTheCountry() {
        fun publishers(category: NewsCategory, language: String) = plan(category, language).sources.map { it.publisher }
        assertEquals(listOf("La Contingencia", "Cooperativa", "BBC Mundo"), publishers(NewsCategory.TOP, "es-CL"))
        assertEquals(listOf("La Contingencia", "El País", "BBC Mundo"), publishers(NewsCategory.TOP, "es-ES"))
        assertEquals(listOf("La Contingencia", null, "BBC Mundo"), publishers(NewsCategory.TOP, "es-AR"))
        assertEquals(listOf("La Contingencia", "Cooperativa"), publishers(NewsCategory.LOCAL, "es-CL"))
        assertEquals(listOf("La Contingencia", "El País", null), publishers(NewsCategory.LOCAL, "es-ES"))
        assertEquals(listOf("La Contingencia", null), publishers(NewsCategory.LOCAL, "es-AR"))
        assertEquals(listOf("La Contingencia", "Xataka"), publishers(NewsCategory.TECH, "es-CL"))
        assertEquals(listOf("La Contingencia", null), publishers(NewsCategory.BUSINESS, "es-CL"))
        assertEquals(listOf("La Contingencia", "BBC Mundo"), publishers(NewsCategory.WORLD, "es-CL"))
        assertEquals(listOf("BBC News", null), publishers(NewsCategory.TOP, "en-US"))
        assertEquals(listOf<String?>(null), publishers(NewsCategory.LOCAL, "en-US"))
    }

    @Test
    fun googleIsTheFallbackAndSearchesCountriesWithoutAnEdition() {
        assertTrue(plan(NewsCategory.LOCAL, "es-CL").fallback!!.url.contains("/topic/NATION?hl=es-419&gl=CL"))
        assertNull(plan(NewsCategory.BUSINESS, "es-CL").fallback)
        val uruguay = plan(NewsCategory.LOCAL, "es-UY").sources.last().url
        assertTrue(uruguay, uruguay.startsWith("https://news.google.com/rss/search?q=Uruguay+when%3A2d&hl=es-419"))
        assertTrue(plan(NewsCategory.LOCAL, "de-AT").sources.last().url.contains("/topic/NATION?"))
        for (language in listOf("es-CL", "es-UY", "en-GB", "ja-JP")) for (category in NewsCategory.entries) {
            val plan = plan(category, language)
            assertTrue((plan.sources + listOfNotNull(plan.fallback)).all { it.url.startsWith("https://") })
        }
    }

    @Test
    fun laContingenciaIsFilteredBySection() {
        fun accepted(category: NewsCategory, language: String = "es-CL"): List<String> {
            val source = plan(category, language).sources.first { it.featured }
            return SECTIONS.filter { source.accepts(item(it, category = it)) }
        }
        assertEquals(SECTIONS, accepted(NewsCategory.TOP))
        assertEquals(listOf("Tecnología", "Ciencia y salud"), accepted(NewsCategory.TECH))
        assertEquals(listOf("Economía"), accepted(NewsCategory.BUSINESS))
        assertEquals(listOf("Mundo", "América Latina", "Estados Unidos"), accepted(NewsCategory.WORLD))
        assertEquals(listOf("América Latina"), accepted(NewsCategory.LOCAL))
        assertEquals(SECTIONS, accepted(NewsCategory.LOCAL, "es-ES"))

        val local = plan(NewsCategory.LOCAL, "es-CL").sources.first { it.featured }
        assertTrue(local.accepts(item("La Corte Suprema chilena falla", category = "Política")))
        assertTrue(local.accepts(item("Derrame", category = "Clima y medio ambiente", summary = "Ocurrió en Chile.")))
        assertFalse(local.accepts(item("El PSOE cede un puesto", category = "Política")))
    }

    // endregion
    // region Merge

    @Test
    fun mergeRemovesTheSameStoryAndKeepsLaContingencia() {
        val merged = NewsMerge.merge(
            linkedMapOf(
                NewsSources.COOPERATIVA to listOf(
                    item("Sube el cobre", at = 9 * hour, image = IMAGE, link = "https://www.a.cl/1"),
                    item("Otro titular", at = 5 * hour, link = "http://m.a.cl/2/?utm_source=rss#x"),
                    item("Otro titular, corregido", at = 4 * hour, image = IMAGE, link = "https://www.a.cl/2"),
                ),
                NewsSources.LA_CONTINGENCIA to listOf(item("¡SUBE el cobré!", at = hour, link = "https://lacontingencia.com/1")),
            ),
        )
        assertEquals(setOf("¡SUBE el cobré!", "Otro titular, corregido"), merged.map { it.headline }.toSet())
        assertEquals("a.cl/2?id=7", NewsText.urlKey("https://www.a.cl/2/?utm_medium=x&id=7&at_campaign=rss"))
    }

    @Test
    fun mergeSortsNewestFirstAndPrefersPhotos() {
        val merged = NewsMerge.merge(
            mapOf(
                NewsSources.BBC_MUNDO to listOf(
                    item("sin fecha", image = IMAGE), item("texto", at = 10 * hour), item("foto", at = 9 * hour, image = IMAGE),
                    item("vieja", at = 2 * hour, image = IMAGE), item("texto reciente", at = 12 * hour),
                ),
            ),
        )
        assertEquals(listOf("texto reciente", "foto", "texto", "vieja", "sin fecha"), merged.map { it.headline })
    }

    @Test
    fun laContingenciaStaysVisibleAtTheTopWithoutCrowdingOutTheRest() {
        fun titles(featuredAt: Long, othersAt: Long) = NewsMerge.merge(
            linkedMapOf(
                NewsSources.COOPERATIVA to (1..20).map { item("c$it", at = othersAt - it, image = IMAGE) },
                NewsSources.LA_CONTINGENCIA to (1..20).map { item("L$it", at = featuredAt - it, image = IMAGE) },
            ),
        ).map { it.headline }
        for (titles in listOf(titles(hour, 9 * hour), titles(9 * hour, hour))) {
            assertEquals(40, titles.toSet().size)
            assertTrue(titles.take(2).any { it.startsWith("L") })
            for (window in titles.take(12).windowed(3)) {
                assertTrue(window.toString(), window.any { it.startsWith("L") } && window.any { it.startsWith("c") })
            }
        }
    }

    // endregion
    // region Request

    @Test
    fun oneFailingSourceDoesNotHideTheOthersAndFeedsAreShared() {
        val cache = NewsCache<String>()
        val fetched = ConcurrentLinkedQueue<String>()
        fun request(category: NewsCategory, refresh: Boolean = false) =
            NewsRequest(plan(category, "es-CL"), cache, workers, refresh) { fetch ->
                fetched += fetch.source.domain
                if (fetch.source == NewsSources.COOPERATIVA) throw IOException("offline")
                (1..15).map { item("${fetch.source.domain} $it", category = "Tecnología") }
            }.execute()

        val top = request(NewsCategory.TOP)
        assertEquals(30, top.items.size)
        assertEquals(listOf("cooperativa.cl: offline"), top.failures)
        val tech = request(NewsCategory.TECH)
        assertEquals(30, tech.items.size)
        assertTrue(tech.failures.isEmpty())
        assertEquals(1, fetched.count { it == "lacontingencia.com" })
        request(NewsCategory.TECH, refresh = true)
        assertEquals(2, fetched.count { it == "lacontingencia.com" })
    }

    @Test
    fun fallbackIsFetchedOnlyWhenHeadlinesAreScarce() {
        fun domains(count: Int): Set<String> {
            val fetched = ConcurrentLinkedQueue<String>()
            NewsRequest(plan(NewsCategory.TECH, "es-CL"), NewsCache(), workers) { fetch ->
                fetched += fetch.source.domain
                (1..count).map { item("${fetch.source.domain} $it", category = "Tecnología") }
            }.execute()
            return fetched.toSet()
        }
        assertFalse(GoogleNewsFeed.HOST in domains(10))
        assertTrue(GoogleNewsFeed.HOST in domains(2))
    }

    @Test
    fun requestFailsOnlyWithoutAnySourceAndCancelWakesItUp() {
        val offline = NewsRequest(plan(NewsCategory.TOP, "es-CL"), NewsCache(), workers) { throw IOException("offline") }
        assertThrows(IOException::class.java) { offline.execute() }

        val started = CountDownLatch(1)
        val never = CountDownLatch(1)
        val stuck = NewsRequest(plan(NewsCategory.TOP, "es-CL"), NewsCache(), workers) {
            started.countDown()
            never.await()
            emptyList()
        }
        val outcome = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
            .submit<Result<NewsResult>> { runCatching { stuck.execute() } }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        stuck.cancel()
        assertNotNull(outcome.get(5, TimeUnit.SECONDS).exceptionOrNull())
    }

    // endregion
    // region Images and summaries

    @Test
    fun readsImagesFromEveryKnownFeedShape() {
        val items = parse(
            // La Contingencia
            """<media:content url="https://assets.lacontingencia.com/img/1-1600.webp" medium="image" />""",
            // Cooperativa nests the thumbnail inside the full picture.
            """<media:content url="https://www.cooperativa.cl/a.jpg" type="image/jpeg"><media:thumbnail url="https://www.cooperativa.cl/b.jpg"/></media:content>""",
            // BBC
            """<media:thumbnail width="240" height="135" url="https://ichef.bbci.co.uk/ace/ws/240/cpsprodpb/7/live/x.jpg"/>""",
            """<enclosure url="https://e.org/audio.mp3" type="audio/mpeg"/><enclosure url="https://e.org/c.jpg" type="image/jpeg"/>""",
            // Xataka
            """<description><![CDATA[<p><img width="1" src="https://e.org/pixel.gif"><img alt="a" src="https://i.blogs.es/a/1024_2000.jpeg?x=1&amp;y=2"></p>]]></description>""",
            """<content:encoded><![CDATA[<figure><img src='https://e.org/d.png'/></figure>]]></content:encoded>""",
            """<media:content url="https://e.org/v.mp4" type="video/mp4" medium="video"/>""",
            """<media:content url="https://e.org/s.png?x" width="320"/><media:content url="https://e.org/l.png" width="1280"/><media:content url="https://e.org/m.png" width="640"/>""",
        )
        assertEquals(
            listOf(
                "https://assets.lacontingencia.com/img/1-1600.webp", "https://www.cooperativa.cl/a.jpg",
                "https://ichef.bbci.co.uk/ace/ws/800/cpsprodpb/7/live/x.jpg", "https://e.org/c.jpg",
                "https://i.blogs.es/a/1024_2000.jpeg?x=1&y=2", "https://e.org/d.png", null, "https://e.org/l.png",
            ),
            items.map { it.imageUrl },
        )
    }

    @Test
    fun onlyHttpsImagesAreAccepted() {
        for (url in listOf(null, "", "http://e.org/a.jpg", "//e.org/a.jpg", "data:image/png;base64,AA", "file:///a.jpg", "https://u@e.org/a.jpg", "https://e.org/" + "a".repeat(3_000))) {
            assertNull(NewsText.image(url))
        }
        val mixed = parse(
            """<media:content url="http://e.org/a.jpg" medium="image"/><media:thumbnail url="https://e.org/t.jpg"/>""",
        ).single()
        assertEquals("https://e.org/t.jpg", mixed.imageUrl)
    }

    @Test
    fun summariesArePlainShortText() {
        assertEquals(
            "Pidió «calma» a 5 & más: no volverán, dijo.",
            NewsText.summary("<p>Pidi&oacute; &laquo;calma&raquo; a&nbsp;5 &amp; <a href=\"x\"><b>más</b></a>:</p>\n<p>no volver&#225;n, dijo.</p>", "T"),
        )
        assertNull(NewsText.summary("<ol><li><a href=\"https://news.google.com/a\">x</a></li></ol>", "T"))
        assertNull(NewsText.summary("<a href=\"https://news.google.com/rss/articles/a\">x</a>", "T"))
        assertNull(NewsText.summary("<p> </p>", "T"))
        assertNull(NewsText.summary("El mismo titular.", "El mismo titular"))
        assertNull(NewsText.summary(null, "T"))
        assertEquals("Texto", NewsText.summary("Texto <a href=\"https://cut", "T"))

        val long = NewsText.summary("palabra ".repeat(60), "T")!!
        assertTrue(long.length <= NewsText.MAX_SUMMARY)
        assertTrue(long.endsWith("palabra…"))
        val emoji = NewsText.summary("x" + "🗣".repeat(200), "T")!!
        assertFalse(Character.isHighSurrogate(emoji[emoji.length - 2]))
    }

    @Test
    fun publisherFeedsKeepDashesAndReadTheFirstCategory() {
        val item = GoogleNewsFeed.parse(
            rss("<item><title>Lula - Milei &amp;quot;a solas&amp;quot;</title><link>https://e.org/1</link><category> Política </category><category>Brasil</category></item>"),
            "La Contingencia",
        ).single()
        assertEquals("Lula - Milei \"a solas\"", item.headline)
        assertEquals("La Contingencia", item.source)
        assertEquals("Política", item.category)
    }

    @Test
    fun largePhotosAreSampledDown() {
        assertEquals(2, NewsThumbnailPolicy.sampleSize(1600, 1067))
        assertEquals(1, NewsThumbnailPolicy.sampleSize(1024, 683))
        assertEquals(1, NewsThumbnailPolicy.sampleSize(240, 135))
        assertEquals(4, NewsThumbnailPolicy.sampleSize(4000, 2250))
        assertEquals(4, NewsThumbnailPolicy.sampleSize(1200, 12_000))
        assertEquals(0, NewsThumbnailPolicy.sampleSize(-1, -1))
    }

    // endregion

    private var counter = 0

    private fun item(
        headline: String,
        at: Long? = null,
        image: String? = null,
        category: String? = null,
        summary: String? = null,
        link: String = "https://e.org/${headline.hashCode()}",
    ) = NewsItem(headline, "S", link, at, image, summary, category)

    private fun parse(vararg bodies: String) = GoogleNewsFeed.parse(
        rss(bodies.joinToString("") { "<item><title>T${counter++}</title><link>https://e.org/$counter</link>$it</item>" }), "P",
    )

    private fun rss(items: String) =
        """<?xml version="1.0"?><rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/"
        xmlns:content="http://purl.org/rss/1.0/modules/content/"><channel><title>C</title>$items</channel></rss>"""

    private companion object {
        const val IMAGE = "https://e.org/i.jpg"
        val SECTIONS = listOf(
            "Tecnología", "Economía", "Mundo", "América Latina", "Política", "Justicia y seguridad", "Clima y medio ambiente",
            "Deportes", "Cultura y espectáculos", "Ciencia y salud", "Estados Unidos",
        )
    }
}
