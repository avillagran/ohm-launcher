package cl.villagranquiroz.ohm_launcher

import java.net.URI
import java.text.Normalizer
import java.util.Locale

/** Pure helpers that turn feed markup into plain text, comparison keys and safe image URLs. */
object NewsText {
    const val MAX_SUMMARY = 180
    private const val MAX_IMAGE_URL = 2048

    private val WHITESPACE = Regex("[\\s\\u00A0]+")
    private val HIDDEN_BLOCK = Regex("(?is)<(script|style|figcaption)\\b.*?</\\1\\s*>")
    private val BLOCK_TAG = Regex("(?i)</?(?:p|br|div|li|ul|ol|h[1-6]|tr|td|figure|blockquote|section)\\b[^<>]*>")
    private val TAG = Regex("<[a-zA-Z/!][^<>]*>")
    private val OPEN_TAG_TAIL = Regex("<[a-zA-Z/!][^<>]*$")
    private val IMG_TAG = Regex("(?i)<img\\s[^<>]*>")
    private val IMG_SRC = Regex("(?i)\\ssrc\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
    private val TRACKING_PIXEL = Regex("(?i)\\s(?:width|height)\\s*=\\s*[\"']?[01](?:px)?[\"'\\s/>]")
    private val ENTITY = Regex("&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,8});")
    private val MARKS = Regex("\\p{Mn}+")
    private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")
    private val TRACKING_PARAMETER = Regex("(?i)(?:utm_|at_|ns_).*|ref|oc|fbclid|gclid|xtor|cmp")
    private val BBC_THUMBNAIL = Regex("^(https://ichef\\.bbci\\.co\\.uk/ace/(?:standard|ws)/)\\d+/")

    private val ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "aacute" to "á", "eacute" to "é", "iacute" to "í", "oacute" to "ó", "uacute" to "ú",
        "Aacute" to "Á", "Eacute" to "É", "Iacute" to "Í", "Oacute" to "Ó", "Uacute" to "Ú",
        "ntilde" to "ñ", "Ntilde" to "Ñ", "uuml" to "ü", "Uuml" to "Ü", "ccedil" to "ç",
        "iexcl" to "¡", "iquest" to "¿", "laquo" to "«", "raquo" to "»", "ldquo" to "“", "rdquo" to "”",
        "lsquo" to "‘", "rsquo" to "’", "ndash" to "–", "mdash" to "—", "hellip" to "…", "middot" to "·",
        "bull" to "•", "deg" to "°", "ordf" to "ª", "ordm" to "º", "euro" to "€", "pound" to "£",
    )

    fun decodeEntities(value: String): String {
        if ('&' !in value) return value
        return ENTITY.replace(value) { match ->
            val body = match.groupValues[1]
            val decoded = if (body.startsWith("#")) {
                val hex = body[1] == 'x' || body[1] == 'X'
                val code = if (hex) body.substring(2).toIntOrNull(16) else body.substring(1).toIntOrNull()
                code?.takeIf { it >= 32 && it <= Character.MAX_CODE_POINT && it !in 0xD800..0xDFFF }
                    ?.let { String(Character.toChars(it)) }
            } else {
                ENTITIES[body]
            }
            decoded ?: match.value
        }
    }

    fun collapse(value: String): String = value.replace(WHITESPACE, " ").trim()

    /** Plain text of an HTML fragment, which may have been cut in the middle of a tag. */
    fun plain(html: String): String = collapse(
        decodeEntities(
            html.replace(HIDDEN_BLOCK, " ").replace(BLOCK_TAG, " ").replace(TAG, "").replace(OPEN_TAG_TAIL, ""),
        ),
    )

    /** Null for Google News, whose descriptions only repeat links to related coverage. */
    fun summary(description: String?, headline: String): String? {
        if (description == null || description.contains("<ol", ignoreCase = true) ||
            description.contains("://${GoogleNewsFeed.HOST}/")
        ) return null
        val text = plain(description)
        if (text.isEmpty() || key(text) == key(headline)) return null
        if (text.length <= MAX_SUMMARY) return text
        val room = text.substring(0, MAX_SUMMARY - 1)
        val cut = room.lastIndexOf(' ').takeIf { it > MAX_SUMMARY / 2 } ?: room.length
        val end = if (Character.isHighSurrogate(room[cut - 1])) cut - 1 else cut
        return room.substring(0, end).trimEnd(' ', ',', ';', ':', '.') + "…"
    }

    fun firstImage(html: String?): String? {
        if (html == null) return null
        return IMG_TAG.findAll(html).filterNot { TRACKING_PIXEL.containsMatchIn(it.value) }.firstNotNullOfOrNull { tag ->
            IMG_SRC.find(tag.value)?.let { src -> image(decodeEntities(src.groupValues[1] + src.groupValues[2])) }
        }
    }

    /** Accepts HTTPS only. The BBC advertises 240 px thumbnails, but serves the same picture at 800 px. */
    fun image(url: String?): String? {
        val value = url?.trim().orEmpty()
        if (value.isEmpty() || value.length > MAX_IMAGE_URL) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() || uri.userInfo != null) return null
        return BBC_THUMBNAIL.replace(value) { it.groupValues[1] + "800/" }
    }

    /** Lowercase letters and digits without accents, separated by single spaces. */
    fun key(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .replace(MARKS, "").lowercase(Locale.ROOT).replace(SEPARATORS, " ").trim()

    /** Ignores scheme, `www`/mobile hosts, fragments and tracking parameters. */
    fun urlKey(link: String): String {
        val uri = runCatching { URI(link) }.getOrNull() ?: return link
        val host = uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.").removePrefix("m.")
        val query = uri.rawQuery.orEmpty().split('&')
            .filterNot { it.isEmpty() || TRACKING_PARAMETER.matches(it.substringBefore('=')) }.sorted()
        return host + uri.rawPath.orEmpty().trimEnd('/') + if (query.isEmpty()) "" else "?" + query.joinToString("&")
    }
}
