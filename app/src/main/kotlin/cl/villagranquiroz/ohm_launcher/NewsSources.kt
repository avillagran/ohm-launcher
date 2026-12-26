package cl.villagranquiroz.ohm_launcher

import java.util.Locale

/** Where the reader is. The time zone wins: many phones ship with a language from another country. */
object NewsRegion {
    private val ZONES: Map<String, String> = buildMap {
        fun zones(country: String, vararg ids: String) = ids.forEach { put(it, country) }
        zones("CL", "America/Santiago", "America/Punta_Arenas", "America/Coyhaique", "Pacific/Easter", "Chile/Continental", "Chile/EasterIsland")
        zones("AR", "America/Buenos_Aires", "America/Cordoba", "America/Rosario", "America/Mendoza", "America/Catamarca", "America/Jujuy")
        zones(
            "MX", "America/Mexico_City", "America/Monterrey", "America/Tijuana", "America/Cancun", "America/Chihuahua",
            "America/Mazatlan", "America/Merida", "America/Hermosillo", "America/Matamoros", "America/Ojinaga",
            "America/Ciudad_Juarez", "America/Bahia_Banderas", "America/Ensenada", "Mexico/General", "Mexico/BajaNorte", "Mexico/BajaSur",
        )
        zones("CO", "America/Bogota")
        zones("PE", "America/Lima")
        zones("UY", "America/Montevideo")
        zones("PY", "America/Asuncion")
        zones("BO", "America/La_Paz")
        zones("EC", "America/Guayaquil", "Pacific/Galapagos")
        zones("VE", "America/Caracas")
        zones("CR", "America/Costa_Rica")
        zones("PA", "America/Panama")
        zones("GT", "America/Guatemala")
        zones("HN", "America/Tegucigalpa")
        zones("SV", "America/El_Salvador")
        zones("NI", "America/Managua")
        zones("DO", "America/Santo_Domingo")
        zones("CU", "America/Havana", "Cuba")
        zones("PR", "America/Puerto_Rico")
        zones(
            "BR", "America/Sao_Paulo", "America/Fortaleza", "America/Recife", "America/Manaus", "America/Bahia", "America/Belem",
            "America/Maceio", "America/Cuiaba", "America/Campo_Grande", "America/Porto_Velho", "America/Boa_Vista",
            "America/Rio_Branco", "America/Araguaina", "America/Santarem", "America/Eirunepe", "America/Noronha", "Brazil/East", "Brazil/West",
        )
        zones(
            "US", "America/New_York", "America/Chicago", "America/Denver", "America/Los_Angeles", "America/Phoenix",
            "America/Anchorage", "America/Juneau", "America/Detroit", "America/Boise", "America/Adak", "Pacific/Honolulu",
            "US/Eastern", "US/Central", "US/Mountain", "US/Pacific", "US/Arizona", "US/Alaska", "US/Hawaii",
        )
        zones(
            "CA", "America/Toronto", "America/Vancouver", "America/Montreal", "America/Edmonton", "America/Winnipeg",
            "America/Halifax", "America/Regina", "America/St_Johns", "America/Moncton", "America/Whitehorse",
        )
        zones("ES", "Europe/Madrid", "Atlantic/Canary", "Africa/Ceuta")
        zones("PT", "Europe/Lisbon", "Atlantic/Madeira", "Atlantic/Azores", "Portugal")
        zones("GB", "Europe/London", "Europe/Belfast", "GB")
        zones("IE", "Europe/Dublin")
        zones("FR", "Europe/Paris")
        zones("BE", "Europe/Brussels")
        zones("NL", "Europe/Amsterdam")
        zones("DE", "Europe/Berlin", "Europe/Busingen")
        zones("AT", "Europe/Vienna")
        zones("CH", "Europe/Zurich")
        zones("IT", "Europe/Rome")
        zones("PL", "Europe/Warsaw")
        zones("SE", "Europe/Stockholm")
        zones("NO", "Europe/Oslo")
        zones("DK", "Europe/Copenhagen")
        zones("FI", "Europe/Helsinki")
        zones("GR", "Europe/Athens")
        zones("UA", "Europe/Kyiv", "Europe/Kiev")
        zones("RU", "Europe/Moscow", "Europe/Samara", "Asia/Yekaterinburg", "Asia/Novosibirsk", "Asia/Vladivostok")
        zones("TR", "Europe/Istanbul", "Asia/Istanbul")
        zones("JP", "Asia/Tokyo", "Japan")
        zones("KR", "Asia/Seoul")
        zones("CN", "Asia/Shanghai", "Asia/Urumqi")
        zones("TW", "Asia/Taipei")
        zones("HK", "Asia/Hong_Kong")
        zones("SG", "Asia/Singapore")
        zones("IN", "Asia/Kolkata", "Asia/Calcutta")
        zones("ID", "Asia/Jakarta", "Asia/Makassar", "Asia/Jayapura", "Asia/Pontianak")
        zones("PH", "Asia/Manila")
        zones("SA", "Asia/Riyadh")
        zones("AE", "Asia/Dubai")
        zones("IL", "Asia/Jerusalem")
        zones("EG", "Africa/Cairo")
        zones("MA", "Africa/Casablanca")
        zones("ZA", "Africa/Johannesburg")
        zones("NG", "Africa/Lagos")
        zones("KE", "Africa/Nairobi")
        zones("AU", "Australia/Sydney", "Australia/Melbourne", "Australia/Brisbane", "Australia/Perth", "Australia/Adelaide", "Australia/Hobart", "Australia/Darwin")
        zones("NZ", "Pacific/Auckland")
    }
    private val ZONE_PREFIXES = mapOf(
        "America/Argentina/" to "AR", "America/Indiana/" to "US", "America/Kentucky/" to "US", "America/North_Dakota/" to "US",
    )
    private val COUNTRY = Regex("[A-Z]{2}")

    fun fromTimeZone(id: String): String? =
        ZONES[id] ?: ZONE_PREFIXES.entries.firstOrNull { id.startsWith(it.key) }?.value

    fun country(timeZoneId: String, locale: Locale): String? =
        fromTimeZone(timeZoneId) ?: locale.country.uppercase(Locale.ROOT).takeIf(COUNTRY::matches)

    /** The interface language combined with the resolved country, such as `es-CL` for `es-ES` in Santiago. */
    fun localize(locale: Locale, timeZoneId: String): Locale {
        // For Chinese the region also selects the script, which must follow the language setting.
        if (locale.language == "zh") return locale
        val country = country(timeZoneId, locale) ?: return locale
        return runCatching { Locale.Builder().setLocale(locale).setRegion(country).build() }
            .getOrElse { Locale(locale.language, country) }
    }
}

/** One RSS endpoint, plus the subset of its items that belongs in the requested section. */
data class NewsSource(
    val url: String,
    /** Redirects may move between subdomains, never away from this domain. */
    val domain: String,
    /** Null for Google News, which names the publisher in each item. */
    val publisher: String? = null,
    /** Accepted RSS categories as [NewsText.key]s; null accepts everything. */
    val sections: Set<String>? = null,
    /** A country name key that also admits items from any other category. */
    val mention: String? = null,
    /** Guaranteed to stay visible among the first headlines. */
    val featured: Boolean = false,
) {
    fun accepts(item: NewsItem): Boolean {
        if (sections == null) return true
        if (item.category != null && NewsText.key(item.category) in sections) return true
        // A leading space makes this a word prefix, so "chile" also finds "chilena".
        return mention != null && " ${NewsText.key("${item.headline} ${item.summary.orEmpty()}")}".contains(" $mention")
    }
}

/** [fallback] is only fetched when [sources] yield too few headlines. */
data class NewsPlan(val sources: List<NewsSource>, val fallback: NewsSource?)

object NewsSources {
    /** Always part of every section in Spanish. */
    val LA_CONTINGENCIA = NewsSource(
        "https://lacontingencia.com/rss.xml", "lacontingencia.com", "La Contingencia", featured = true,
    )
    val COOPERATIVA = NewsSource(
        "https://www.cooperativa.cl/noticias/site/tax/port/all/rss____1.xml", "cooperativa.cl", "Cooperativa",
    )

    // elpais.com/rss/elpais/portada.xml still answers, but has been frozen since February 2020.
    val EL_PAIS = NewsSource("https://feeds.elpais.com/mrss-s/pages/ep/site/elpais.com/portada", "elpais.com", "El País")
    val BBC_MUNDO = NewsSource("https://feeds.bbci.co.uk/mundo/rss.xml", "bbci.co.uk", "BBC Mundo")
    val XATAKA = NewsSource("https://www.xataka.com/feedburner.xml", "xataka.com", "Xataka")

    private val LATIN_AMERICA = setOf(
        "AR", "BO", "BR", "CL", "CO", "CR", "CU", "DO", "EC", "GT", "HN", "MX", "NI", "PA", "PE", "PR", "PY", "SV", "UY", "VE",
    )

    /** [locale] must already carry the reader's country; see [NewsRegion.localize]. */
    fun plan(category: NewsCategory, locale: Locale): NewsPlan {
        val google = google(category, locale)
        val sources = if (locale.language.equals("es", ignoreCase = true)) spanish(category, locale, google)
        else listOfNotNull(bbc(category), google)
        return NewsPlan(sources, google.takeUnless { it in sources })
    }

    private fun spanish(category: NewsCategory, locale: Locale, google: NewsSource): List<NewsSource> {
        val country = locale.country
        val regional = when (country) {
            "CL" -> COOPERATIVA
            "ES" -> EL_PAIS
            else -> google
        }
        return when (category) {
            NewsCategory.TOP -> listOf(LA_CONTINGENCIA, regional, BBC_MUNDO)
            NewsCategory.LOCAL -> {
                val name = NewsText.key(locale.getDisplayCountry(Locale("es")))
                val nearby = if (country !in LATIN_AMERICA) LA_CONTINGENCIA
                else LA_CONTINGENCIA.copy(sections = setOf("america latina", name), mention = name)
                if (country == "CL") listOf(nearby, regional) else listOf(nearby, regional, google).distinct()
            }
            NewsCategory.TECH -> listOf(contingencia("tecnologia", "ciencia y salud"), XATAKA)
            NewsCategory.BUSINESS -> listOf(contingencia("economia"), google)
            NewsCategory.WORLD -> listOf(contingencia("mundo", "america latina", "estados unidos"), BBC_MUNDO)
        }
    }

    private fun contingencia(vararg sections: String) = LA_CONTINGENCIA.copy(sections = sections.toSet())

    private fun google(category: NewsCategory, locale: Locale): NewsSource {
        val aboutCountry = category == NewsCategory.TOP || category == NewsCategory.LOCAL
        val url = if (aboutCountry && !NewsEdition.isOffered(locale)) GoogleNewsFeed.countrySearchUrl(locale)
        else GoogleNewsFeed.url(category, locale)
        return NewsSource(url, GoogleNewsFeed.HOST)
    }

    private fun bbc(category: NewsCategory): NewsSource? {
        val path = when (category) {
            NewsCategory.TOP -> "news"
            NewsCategory.LOCAL -> return null
            NewsCategory.TECH -> "news/technology"
            NewsCategory.BUSINESS -> "news/business"
            NewsCategory.WORLD -> "news/world"
        }
        return NewsSource("https://feeds.bbci.co.uk/$path/rss.xml", "bbci.co.uk", "BBC News")
    }
}

object NewsMerge {
    /** Headlines without a photo rank as if they were this much older. */
    const val NO_IMAGE_PENALTY = 2 * 60 * 60_000L
    private const val LEAD = 12
    private const val MAX_RUN = 2

    private class Candidate(val item: NewsItem, val featured: Boolean) {
        val rank = when {
            item.publishedAt == null -> Long.MIN_VALUE
            item.imageUrl == null -> item.publishedAt - NO_IMAGE_PENALTY
            else -> item.publishedAt
        }
    }

    /** Newest first, one card per story, with featured and other sources alternating at the top. */
    fun merge(batches: Map<NewsSource, List<NewsItem>>): List<NewsItem> {
        val candidates = batches.flatMap { (source, items) -> items.map { Candidate(it, source.featured) } }
        val links = HashSet<String>()
        val headlines = HashSet<String>()
        // Of two copies the featured one survives, then the one with a photo, then the newest.
        val unique = candidates
            .sortedWith(compareBy<Candidate>({ !it.featured }, { it.item.imageUrl == null }).thenByDescending { it.rank })
            .filter { candidate ->
                val link = NewsText.urlKey(candidate.item.link)
                val headline = NewsText.key(candidate.item.headline)
                if (link in links || headline in headlines) return@filter false
                links += link
                if (headline.isNotEmpty()) headlines += headline
                true
            }
            .sortedByDescending { it.rank }
        return balance(unique).map { it.item }
    }

    /** Within the first [LEAD] cards neither group runs longer than [MAX_RUN], nor waits past the second card. */
    private fun balance(sorted: List<Candidate>): List<Candidate> {
        val queues = sorted.groupBy { it.featured }.mapValues { ArrayDeque(it.value) }
        val featured = queues[true] ?: return sorted
        val others = queues[false] ?: return sorted
        val lead = LinkedHashSet<Candidate>()
        var last = false
        var run = 1
        while (lead.size < LEAD && featured.isNotEmpty() && others.isNotEmpty()) {
            val pick = if (run >= MAX_RUN) !last else featured.first().rank >= others.first().rank
            run = if (pick == last) run + 1 else 1
            last = pick
            lead += (if (pick) featured else others).removeFirst()
        }
        return lead.toList() + sorted.filterNot { it in lead }
    }
}
