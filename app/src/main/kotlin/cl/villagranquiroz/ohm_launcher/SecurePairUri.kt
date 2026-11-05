package cl.villagranquiroz.ohm_launcher

import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder

/** Strict parser for the `omarchy://secure-pair/v1` Flux pairing bootstrap.
 *
 * The deep link is an untrusted endpoint hint carried by the desktop's secure
 * QR (via the unauthenticated `/secure-pair` camera hop). It never grants
 * trust: it only tells the phone where the PC's Flux engine listens, and the
 * human still compares the verification key on both screens.
 */
internal object SecurePairUri {
    private val deviceId = Regex("[A-Za-z0-9_-]{32,38}")
    private val ipv4 = Regex("([0-9]{1,3}\\.){3}[0-9]{1,3}")
    private val ipv6 = Regex("[0-9A-Fa-f:]+")

    data class Hint(val id: String, val host: String, val port: Int)

    fun isSecurePair(value: String): Boolean = runCatching { URI(value) }.getOrNull()
        ?.let { it.scheme == "omarchy" && it.host == "secure-pair" } == true

    fun parse(value: String): Hint? {
        if (value.length > 2048) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme != "omarchy" || uri.host != "secure-pair" || uri.path != "/v1" ||
            uri.userInfo != null || uri.fragment != null || uri.port != -1) return null
        val query = parseQuery(uri.rawQuery) ?: return null
        if (query.keys != setOf("id", "host", "port", "protocol")) return null
        if (query.getValue("protocol") != "flux") return null
        val id = query.getValue("id")
        if (!deviceId.matches(id)) return null
        val host = lanHost(query.getValue("host")) ?: return null
        val port = query.getValue("port").toIntOrNull() ?: return null
        if (port !in 1716..1764) return null
        return Hint(id, host, port)
    }

    private fun parseQuery(rawQuery: String?): Map<String, String>? {
        if (rawQuery.isNullOrEmpty()) return null
        val result = linkedMapOf<String, String>()
        for (part in rawQuery.split('&')) {
            val separator = part.indexOf('=')
            if (separator <= 0 || part.indexOf('=', separator + 1) != -1) return null
            val key = part.substring(0, separator)
            val value = runCatching {
                URLDecoder.decode(part.substring(separator + 1), "UTF-8")
            }.getOrNull() ?: return null
            if (result.put(key, value) != null) return null
        }
        return result
    }

    /** Returns the bare literal address when it is a private LAN host. */
    private fun lanHost(host: String): String? {
        if (host.isEmpty() || host.length > 45 || host.any { it.code < 32 || it.code == 127 }) return null
        // Bracketed IPv6 as rendered by the desktop bootstrap (host=[fd12::1]).
        val bare = if (host.startsWith("[") && host.endsWith("]")) host.substring(1, host.length - 1) else host
        // Literal addresses only: never resolve a hostname (no DNS in a parser).
        if (!ipv4.matches(bare) && !ipv6.matches(bare)) return null
        val address = runCatching { InetAddress.getByName(bare) }.getOrNull() ?: return null
        return bare.takeIf { isPrivateLan(address.address) }
    }

    private fun isPrivateLan(bytes: ByteArray): Boolean = when (bytes.size) {
        4 -> bytes[0] == 10.toByte() ||
            (bytes[0] == 172.toByte() && bytes[1] in 16..31) ||
            (bytes[0] == 192.toByte() && bytes[1] == 168.toByte())
        16 -> bytes[0] == 0xfd.toByte() || bytes[0] == 0xfc.toByte() // ULA only, never link-local fe80::
        else -> false
    }
}
