package cl.villagranquiroz.ohm_launcher

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * A one-shot in-memory pairing QR. The enrollment secret is deliberately never printable.
 * Version 1 is JSON with separate API and pairing ports. Version 3 carries the same values as
 * bytes in base32, so the code has far fewer modules and a phone camera can read it; its two
 * ports may be equal. Version 2 was never released.
 */
internal class LinkPairQr private constructor(
    val host: String,
    val port: Int,
    val bootstrapPort: Int,
    val serverPin: String,
    val ticket: String,
    secret: CharArray
) : AutoCloseable {
    private var secretChars: CharArray? = secret

    @Synchronized
    fun consumeSecretCharsForAttempt(): CharArray? {
        val value = secretChars ?: return null
        secretChars = null
        return value
    }

    @Synchronized
    override fun close() {
        secretChars?.fill('\u0000')
        secretChars = null
    }

    override fun toString(): String = "LinkPairQr(host=$host, port=$port, bootstrapPort=$bootstrapPort, serverPin=$serverPin, ticket=$ticket, secret=[redacted])"

    companion object {
        const val PREFIX = "OMARCHY-LINK:1:"
        const val MAX_QR_BYTES = 2048

        /** Address (4 or 16 bytes), API port, pairing port, server pin, ticket, secret. */
        const val COMPACT_PREFIX = "OMARCHY-LINK:3:"

        fun hasSupportedPrefix(text: String): Boolean =
            text.startsWith(PREFIX) || text.startsWith(COMPACT_PREFIX)

        fun parse(text: String): LinkPairQr {
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_QR_BYTES) { "QR payload too large" }
            require(hasSupportedPrefix(text)) { "Unsupported Omarchy Link QR prefix" }
            if (text.startsWith(COMPACT_PREFIX)) return parseCompact(text.substring(COMPACT_PREFIX.length))
            val encoded = text.substring(PREFIX.length)
            require(encoded.isNotEmpty() && encoded.matches(Regex("[A-Za-z0-9_-]+"))) { "Invalid QR base64url" }
            val decoded = try {
                LinkQrBase64Url.decode(encoded)
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid QR base64url")
            }
            try {
                require(decoded.size <= MAX_QR_BYTES) { "QR payload too large" }
                require(LinkQrBase64Url.encode(decoded) == encoded) {
                    "Non-canonical QR base64url"
                }
                val jsonText = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(decoded)).toString()
                val json = LinkQrStrictJson.parseObject(jsonText)
                require(json.keys == QR_KEYS) { "Unexpected QR fields" }
                val version = json["v"] as? LinkQrStrictJson.NumberToken
                require(version?.raw == "1") { "Unsupported QR version" }
                val host = json["host"] as? String ?: error("Invalid QR host")
                val port = exactInteger(json["port"], "port")
                val bootstrapPort = exactInteger(json["bootstrap"], "bootstrap")
                require(port in 1..65535 && bootstrapPort in 1..65535 && port != bootstrapPort) { "Invalid QR ports" }
                require(LinkQrHost.isPrivateLiteral(host)) { "QR host must be a private or shared-network IP literal" }
                val pin = json["pin"] as? String ?: error("Invalid server pin")
                val ticket = json["ticket"] as? String ?: error("Invalid pairing ticket")
                val secret = json["secret"] as? String ?: error("Invalid pairing secret")
                require(LOWER_HEX_64.matches(pin)) { "Invalid server pin" }
                require(LOWER_HEX_32.matches(ticket)) { "Invalid pairing ticket" }
                require(LOWER_HEX_64.matches(secret)) { "Invalid pairing secret" }
                return LinkPairQr(host, port, bootstrapPort, pin, ticket, secret.toCharArray())
            } finally {
                decoded.fill(0)
            }
        }

        private fun parseCompact(encoded: String): LinkPairQr {
            val bytes = LinkQrBase32.decode(encoded)
            try {
                require(bytes.size == COMPACT_TAIL + 4 || bytes.size == COMPACT_TAIL + 16) { "Unexpected QR fields" }
                val input = ByteBuffer.wrap(bytes)
                fun take(size: Int) = ByteArray(size).also(input::get)
                val host = requireNotNull(java.net.InetAddress.getByAddress(take(bytes.size - COMPACT_TAIL)).hostAddress)
                require(LinkQrHost.isPrivateLiteral(host)) { "QR host must be a private or shared-network IP literal" }
                val port = input.short.toInt() and 0xffff
                val bootstrapPort = input.short.toInt() and 0xffff
                require(port != 0 && bootstrapPort != 0) { "Invalid QR ports" }
                val pin = String(hex(take(32)))
                val ticket = String(hex(take(16)))
                val secret = take(32)
                return try { LinkPairQr(host, port, bootstrapPort, pin, ticket, hex(secret)) } finally { secret.fill(0) }
            } finally {
                bytes.fill(0)
            }
        }

        private fun hex(bytes: ByteArray) = CharArray(bytes.size * 2) { i ->
            "0123456789abcdef"[(bytes[i / 2].toInt() shr (if (i % 2 == 0) 4 else 0)) and 0xf]
        }

        private const val COMPACT_TAIL = 2 + 2 + 32 + 16 + 32
        private val QR_KEYS = setOf("v", "host", "port", "bootstrap", "pin", "ticket", "secret")
        private val LOWER_HEX_64 = Regex("[0-9a-f]{64}")
        private val LOWER_HEX_32 = Regex("[0-9a-f]{32}")

        private fun exactInteger(value: Any?, name: String): Int {
            val raw = (value as? LinkQrStrictJson.NumberToken)?.raw
            require(raw != null && raw.matches(Regex("-?(0|[1-9][0-9]*)"))) {
                "Invalid QR $name"
            }
            return raw.toIntOrNull() ?: throw IllegalArgumentException("Invalid QR $name")
        }
    }
}
