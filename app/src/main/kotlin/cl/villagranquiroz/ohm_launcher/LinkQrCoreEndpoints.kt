package cl.villagranquiroz.ohm_launcher

import java.net.InetAddress
import java.util.Collections

/** Routing metadata only. Parsing never enrolls a peer or modifies its identity or grants. */
internal data class LinkQrEndpointDescriptor(
    val desktopId: String,
    val desktopName: String,
    val serverPin: String,
    val apiPort: Int,
    val bootstrapPort: Int,
    val addresses: List<String>,
)

internal object LinkQrEndpoints {
    const val MAX_ADDRESSES = 8
    private val keys = setOf("schema", "desktop_id", "desktop_name", "server_pin", "addresses", "port", "bootstrap")

    /** Caller must supply a response from the existing pinned mTLS connection for this peer. */
    fun parse(response: LinkQrResponse, peer: LinkQrPeerRecord): LinkQrEndpointDescriptor {
        require(response.ok && LinkQrProtocol.isUuidV4(response.id)) { "Invalid Link endpoints" }
        return parseResult(response.result, peer)
    }

    internal fun parseResult(result: Map<String, Any?>, peer: LinkQrPeerRecord): LinkQrEndpointDescriptor {
        require(result.keys == keys && result["schema"] == "omarchy-link.endpoints.v1") { "Invalid Link endpoints" }
        require(result["desktop_id"] == peer.desktopId && result["desktop_name"] == peer.desktopName &&
            result["server_pin"] == peer.serverPin && peer.desktopId.matches(Regex("[0-9a-f]{32}")) &&
            peer.serverPin.matches(Regex("[0-9a-f]{64}"))) { "Link endpoint identity changed" }
        require(LinkQrUnicode.isWellFormed(peer.desktopName) && LinkQrUnicode.codePointCount(peer.desktopName) in 1..80 &&
            peer.desktopName.none(Char::isISOControl)) { "Invalid Link endpoints" }
        fun port(key: String): Int {
            val raw = (result[key] as? LinkQrStrictJson.NumberToken)?.raw
                ?: throw IllegalArgumentException("Invalid Link port")
            require(raw.matches(Regex("[1-9][0-9]{0,4}")) && raw.toInt() in 1..65535) { "Invalid Link port" }
            return raw.toInt()
        }
        val api = port("port")
        val bootstrap = port("bootstrap")
        require(api != bootstrap && api == peer.apiPort && bootstrap == peer.bootstrapPort) { "Link endpoint ports changed" }
        val values = result["addresses"] as? List<*> ?: throw IllegalArgumentException("Invalid Link endpoints")
        require(values.size <= MAX_ADDRESSES) { "Invalid Link endpoints" }
        val addresses = values.map { it as? String ?: throw IllegalArgumentException("Invalid Link endpoints") }
        require(addresses.all { it.length in 1..64 && LinkQrHost.isPrivateLiteral(it) } &&
            addresses.map { InetAddress.getByName(it).address.toList() }.toSet().size == addresses.size) { "Invalid Link endpoints" }
        return LinkQrEndpointDescriptor(peer.desktopId, peer.desktopName, peer.serverPin, api, bootstrap,
            Collections.unmodifiableList(addresses.toList()))
    }
}
