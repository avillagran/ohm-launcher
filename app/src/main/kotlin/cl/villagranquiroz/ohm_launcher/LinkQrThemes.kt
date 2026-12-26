package cl.villagranquiroz.ohm_launcher

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

internal data class LinkQrThemeBackground(
    val sha256: String,
    val mime: String,
    val size: Long,
)

internal data class LinkQrThemeEntry(
    val id: String,
    val name: String,
    val palette: OmarchyThemePalette,
    val paletteSha256: String,
    val background: LinkQrThemeBackground?,
)

internal data class LinkQrThemeCatalog(
    val current: String,
    val themes: List<LinkQrThemeEntry>,
)

internal data class LinkQrThemeAssetChunk(
    val sha256: String,
    val mime: String,
    val total: Long,
    val offset: Long,
    val data: ByteArray,
)

/** API-24-safe strict RFC 4648 standard Base64 decoder (`+/`, `=` padded) for pure JVM & Android. */
internal object LinkQrBase64Std {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val inverse = IntArray(128) { -1 }.also { table ->
        ALPHABET.forEachIndexed { index, ch -> table[ch.code] = index }
    }

    fun decode(text: String, maxBytes: Int = LinkQrThemesCodec.MAX_CHUNK_BYTES): ByteArray {
        require(text.isNotEmpty() && text.length % 4 == 0) { "Invalid base64 length" }
        val padding = when {
            text.endsWith("==") -> 2
            text.endsWith("=") -> 1
            else -> 0
        }
        val expectedBytes = (text.length / 4) * 3 - padding
        require(expectedBytes in 1..maxBytes) { "Invalid base64 size" }
        val out = ByteArray(expectedBytes)
        var outIndex = 0
        var i = 0
        val limit = text.length
        while (i < limit) {
            val isLast = i + 4 == limit
            val c0 = decodeChar(text[i])
            val c1 = decodeChar(text[i + 1])
            val c2Char = text[i + 2]
            val c3Char = text[i + 3]
            val c2 = if (isLast && padding == 2) {
                require(c2Char == '=' && c3Char == '=') { "Invalid base64 padding" }
                0
            } else {
                decodeChar(c2Char)
            }
            val c3 = if (isLast && padding >= 1) {
                require(c3Char == '=') { "Invalid base64 padding" }
                0
            } else {
                decodeChar(c3Char)
            }
            if (isLast && padding == 2) require((c1 and 0x0f) == 0) { "Non-canonical base64" }
            if (isLast && padding == 1) require((c2 and 0x03) == 0) { "Non-canonical base64" }
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            out[outIndex++] = ((triple shr 16) and 0xff).toByte()
            if (outIndex < expectedBytes) out[outIndex++] = ((triple shr 8) and 0xff).toByte()
            if (outIndex < expectedBytes) out[outIndex++] = (triple and 0xff).toByte()
            i += 4
        }
        return out
    }

    private fun decodeChar(ch: Char): Int {
        require(ch.code < inverse.size && inverse[ch.code] >= 0) { "Invalid base64 character" }
        return inverse[ch.code]
    }
}

/** Strict bounded decoder for `omarchy-link-secure` `themes.catalog` and `themes.asset` responses. */
internal object LinkQrThemesCodec {
    const val MAX_THEMES = 64
    const val MAX_COLORS = 64
    const val MAX_CHUNK_BYTES = 65_536
    const val MAX_ASSET_BYTES = 8_388_608L

    private val slugRegex = Regex("[a-z0-9][a-z0-9-]{0,79}")
    private val roleRegex = Regex("[a-z][a-z0-9_]{0,39}")
    private val hexColorRegex = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")
    private val hex64Regex = Regex("[0-9a-f]{64}")
    private val allowedMimes = setOf("image/png", "image/jpeg")

    fun parseCatalog(response: LinkQrResponse): LinkQrThemeCatalog {
        require(response.ok) { response.error ?: "themes_catalog_failed" }
        val result = response.result
        val current = (result["current"] as? String) ?: throw IllegalArgumentException("Missing current theme")
        require(current.length <= 80 && current.none(Char::isISOControl)) { "Invalid current theme" }
        val rawThemes = (result["themes"] as? List<*>) ?: throw IllegalArgumentException("Missing themes list")
        require(rawThemes.size <= MAX_THEMES) { "Too many themes" }
        val seenIds = HashSet<String>(rawThemes.size)
        val themes = rawThemes.map { rawEntry ->
            val obj = (rawEntry as? Map<*, *>) ?: throw IllegalArgumentException("Invalid theme entry")
            val id = (obj["id"] as? String)?.takeIf { slugRegex.matches(it) }
                ?: throw IllegalArgumentException("Invalid theme id")
            require(seenIds.add(id)) { "Duplicate theme id" }
            val name = (obj["name"] as? String)?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 120 && it.none(Char::isISOControl) }
                ?: throw IllegalArgumentException("Invalid theme name")

            val themeDoc = (obj["theme"] as? Map<*, *>) ?: throw IllegalArgumentException("Missing theme doc")
            require(themeDoc["type"] == "palette") { "Unsupported theme type" }
            val paletteSha = (themeDoc["sha256"] as? String)?.takeIf { hex64Regex.matches(it) }
                ?: throw IllegalArgumentException("Invalid palette sha256")
            val paletteObj = (themeDoc["palette"] as? Map<*, *>) ?: throw IllegalArgumentException("Missing palette")
            val paletteName = (paletteObj["name"] as? String)?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 120 && it.none(Char::isISOControl) }
                ?: name
            val mode = when (paletteObj["mode"]) {
                "light" -> OmarchyThemeMode.LIGHT
                "dark", null -> OmarchyThemeMode.DARK
                else -> throw IllegalArgumentException("Invalid theme mode")
            }
            val rawColors = (paletteObj["colors"] as? Map<*, *>) ?: throw IllegalArgumentException("Missing colors")
            require(rawColors.size in 1..MAX_COLORS) { "Invalid colors count" }
            val colors = linkedMapOf<String, String>()
            for ((k, v) in rawColors) {
                val role = (k as? String)?.takeIf { roleRegex.matches(it) }
                    ?: throw IllegalArgumentException("Invalid color role")
                val hex = (v as? String)?.takeIf { hexColorRegex.matches(it) }
                    ?: throw IllegalArgumentException("Invalid color value")
                colors[role] = hex
            }
            val palette = OmarchyThemePalette(
                name = paletteName,
                mode = mode,
                colors = colors,
            )

            val background = parseBackground(obj["background"])
            LinkQrThemeEntry(
                id = id,
                name = name,
                palette = palette,
                paletteSha256 = paletteSha,
                background = background,
            )
        }
        return LinkQrThemeCatalog(current = current, themes = themes)
    }

    private fun parseBackground(raw: Any?): LinkQrThemeBackground? {
        if (raw == null) return null
        val obj = (raw as? Map<*, *>) ?: throw IllegalArgumentException("Invalid background object")
        val sha256 = (obj["sha256"] as? String)?.takeIf { hex64Regex.matches(it) }
            ?: throw IllegalArgumentException("Invalid background sha256")
        val mime = (obj["mime"] as? String)?.takeIf { it in allowedMimes }
            ?: throw IllegalArgumentException("Unsupported background mime")
        val size = parseNonNegativeLong(obj["size"])
        require(size in 1L..MAX_ASSET_BYTES) { "Invalid background size" }
        return LinkQrThemeBackground(sha256 = sha256, mime = mime, size = size)
    }

    fun parseAssetChunk(
        response: LinkQrResponse,
        expectedSha256: String,
        expectedOffset: Long,
        expectedLength: Int,
    ): LinkQrThemeAssetChunk {
        require(response.ok) { response.error ?: "themes_asset_failed" }
        val result = response.result
        val sha256 = (result["sha256"] as? String)?.takeIf { it == expectedSha256 && hex64Regex.matches(it) }
            ?: throw IllegalArgumentException("Asset sha256 mismatch")
        val mime = (result["mime"] as? String)?.takeIf { it in allowedMimes }
            ?: throw IllegalArgumentException("Unsupported asset mime")
        val total = parseNonNegativeLong(result["total"])
        require(total in 1L..MAX_ASSET_BYTES) { "Invalid asset total size" }
        val offset = parseNonNegativeLong(result["offset"])
        require(offset == expectedOffset && offset + expectedLength <= total) { "Asset offset mismatch" }
        val encoded = (result["data"] as? String) ?: throw IllegalArgumentException("Missing asset data")
        val decoded = LinkQrBase64Std.decode(encoded, MAX_CHUNK_BYTES)
        require(decoded.size == expectedLength) { "Unexpected asset chunk length" }
        return LinkQrThemeAssetChunk(
            sha256 = sha256,
            mime = mime,
            total = total,
            offset = offset,
            data = decoded,
        )
    }

    /** The PC only serves assets of a catalog it has sent since it started, so reload it once if a chunk is refused. */
    fun downloadAsset(
        client: LinkQrTlsClient,
        peer: LinkQrPeerRecord,
        background: LinkQrThemeBackground,
        call: LinkQrForegroundCall,
        routes: List<String>,
    ): ByteArray {
        var reloaded = false
        return downloadAsset(background) { offset, length ->
            val params = mapOf("sha256" to background.sha256, "offset" to offset, "length" to length)
            val response = client.readPeer(peer, "themes.asset", params, call, routes)
            if (!response.ok && !reloaded) { // The client hides the denial code, so any refusal counts.
                reloaded = true
                client.readPeer(peer, "themes.catalog", emptyMap(), call, routes)
                client.readPeer(peer, "themes.asset", params, call, routes)
            } else response
        }
    }

    fun downloadAsset(
        background: LinkQrThemeBackground,
        readChunk: (offset: Int, length: Int) -> LinkQrResponse,
    ): ByteArray {
        require(background.size in 1L..MAX_ASSET_BYTES) { "Invalid asset size" }
        require(background.mime in allowedMimes) { "Unsupported asset mime" }
        val total = background.size.toInt()
        val output = ByteArrayOutputStream(total)
        val digest = MessageDigest.getInstance("SHA-256")
        var offset = 0
        while (offset < total) {
            val length = minOf(MAX_CHUNK_BYTES, total - offset)
            val response = readChunk(offset, length)
            val chunk = parseAssetChunk(response, background.sha256, offset.toLong(), length)
            require(chunk.mime == background.mime && chunk.total == background.size) { "Asset metadata changed" }
            output.write(chunk.data)
            digest.update(chunk.data)
            offset += length
        }
        val bytes = output.toByteArray()
        require(bytes.size == total) { "Incomplete asset download" }
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        require(actualSha == background.sha256) { "Asset integrity check failed" }
        require(verifyImageMagic(bytes, background.mime)) { "Invalid image signature" }
        return bytes
    }

    fun verifyImageMagic(bytes: ByteArray, mime: String): Boolean = when (mime) {
        "image/png" -> bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4e.toByte() &&
            bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0d.toByte() &&
            bytes[5] == 0x0a.toByte() &&
            bytes[6] == 0x1a.toByte() &&
            bytes[7] == 0x0a.toByte()
        "image/jpeg" -> bytes.size >= 3 &&
            bytes[0] == 0xff.toByte() &&
            bytes[1] == 0xd8.toByte() &&
            bytes[2] == 0xff.toByte()
        else -> false
    }

    fun extensionForMime(mime: String): String = when (mime) {
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        else -> throw IllegalArgumentException("Unsupported image mime: $mime")
    }

    private fun parseNonNegativeLong(value: Any?): Long {
        val raw = when (value) {
            is LinkQrStrictJson.NumberToken -> value.raw
            is Number -> value.toString()
            else -> throw IllegalArgumentException("Expected integer")
        }
        require(raw.all(Char::isDigit) && raw.isNotEmpty()) { "Expected unsigned integer" }
        return raw.toLong()
    }
}
