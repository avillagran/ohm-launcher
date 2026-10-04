package cl.villagranquiroz.ohm_launcher

import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress

/** HTTP registration only. These states never imply Flux TLS trust or reception. */
enum class OmarchyHttpResult {
    CONNECTED, DISCONNECTED, UNAUTHORIZED, UNREACHABLE, INVALID_RESPONSE,
    ENDPOINT_UNAVAILABLE, SAVE_FAILED,
}

internal fun OmarchyHttpResult?.message(spanish: Boolean): String = when (this) {
    null -> if (spanish) "Conectando con Omarchy Link…" else "Connecting to Omarchy Link…"
    OmarchyHttpResult.CONNECTED -> if (spanish) "Omarchy Link confirmó la conexión" else "Omarchy Link confirmed the connection"
    OmarchyHttpResult.DISCONNECTED -> if (spanish) "Omarchy Link perdió la conexión. Puedes reintentar desde el menú." else "Omarchy Link disconnected. You can retry from the menu."
    OmarchyHttpResult.UNAUTHORIZED -> if (spanish) "Omarchy Link rechazó el token. Escanea un QR nuevo." else "Omarchy Link rejected the token. Scan a new QR."
    OmarchyHttpResult.UNREACHABLE -> if (spanish) "Omarchy Link no responde. Comprueba la conexión y reintenta desde Omarchy Link en el menú." else "Omarchy Link is unreachable. Check the connection and retry from Omarchy Link in the menu."
    OmarchyHttpResult.INVALID_RESPONSE -> if (spanish) "Omarchy Link no confirmó la conexión. Reintenta desde el menú." else "Omarchy Link did not confirm the connection. Retry from the menu."
    OmarchyHttpResult.ENDPOINT_UNAVAILABLE -> if (spanish) "Ohm no tiene un servidor local o una dirección de red disponible para Link." else "Ohm has no local server or network address available for Link."
    OmarchyHttpResult.SAVE_FAILED -> if (spanish) "No se pudo guardar la conexión o la opción de portapapeles." else "Could not save the connection or clipboard setting."
}

data class OmarchyCallbackEndpoint(val ip: String, val port: Int) {
    companion object {
        fun resolve(peer: OmarchyPeer, running: Boolean, port: Int): OmarchyCallbackEndpoint? {
            if (!running || port !in 1..65535) return null
            // UDP connect selects the route to this PC without sending a datagram.
            return runCatching {
                DatagramSocket().use { socket ->
                    socket.connect(InetAddress.getByName(peer.host), peer.port)
                    validated(socket.localAddress, port)
                }
            }.getOrNull()
        }

        internal fun validated(address: InetAddress, port: Int): OmarchyCallbackEndpoint? {
            // LocalApiServer's LAN listener is IPv4. Never advertise loopback/fallback.
            if (port !in 1..65535 || address !is Inet4Address || address.isAnyLocalAddress ||
                address.isLoopbackAddress || address.isMulticastAddress || address.isLinkLocalAddress) return null
            return OmarchyCallbackEndpoint(address.hostAddress ?: return null, port)
        }
    }
}

/** Generations fence late ACKs/probes, replacement QR credentials and recreation. */
class OmarchyHttpLink {
    data class Attempt internal constructor(val peer: OmarchyPeer)
    @Volatile var attempt: Attempt? = null
        private set
    @Volatile var result: OmarchyHttpResult? = null
        private set
    private var retries = 0

    @Synchronized fun begin(peer: OmarchyPeer): Attempt = Attempt(peer).also {
        attempt = it; result = null; retries = 0
    }
    fun isCurrent(value: Attempt): Boolean = attempt === value
    @Synchronized fun applyCurrent(value: Attempt, action: () -> Unit): Boolean {
        if (!isCurrent(value) || result != OmarchyHttpResult.CONNECTED) return false
        action()
        return true
    }
    @Synchronized fun finish(value: Attempt, response: OmarchyHttpResult): Boolean {
        if (!isCurrent(value)) return false
        result = response
        if (response == OmarchyHttpResult.CONNECTED) retries = 0
        return true
    }
    @Synchronized fun nextCheck(value: Attempt): Boolean {
        if (!isCurrent(value)) return false
        return when (result) {
            OmarchyHttpResult.CONNECTED -> true
            OmarchyHttpResult.DISCONNECTED, OmarchyHttpResult.UNREACHABLE -> ++retries <= 3
            else -> false // 401 requires a new QR; invalid/bind errors need manual retry.
        }
    }
    @Synchronized fun clear() { attempt = null; result = null; retries = 0 }
}

/** Process-local permit. Old activities and queued callbacks cannot reuse a new permit. */
class OmarchyClipboardGate {
    data class Permit internal constructor(val peer: OmarchyPeer)
    private var owner: Any? = null
    @Volatile var permit: Permit? = null
        private set
    @Synchronized fun claim(owner: Any) { this.owner = owner; permit = null }
    @Synchronized fun update(owner: Any, peer: OmarchyPeer?, confirmed: Boolean, optIn: Boolean, direct: Boolean): Boolean {
        if (this.owner !== owner) return false
        permit = peer?.takeIf { confirmed && optIn && direct && it.token.isNotBlank() }?.let(::Permit)
        return true
    }
    @Synchronized fun clear(owner: Any) {
        if (this.owner === owner) { permit = null; this.owner = null }
    }
    fun isCurrent(value: Permit): Boolean = permit === value
}

object OmarchyClipboardPermits { val gate = OmarchyClipboardGate() }

/** Durable QR writes use the current Activity owner, independently of callbacks. */
object OmarchyPeerWriteOwners {
    @Volatile private var owner: Any? = null
    @Synchronized fun claim(value: Any) { owner=value }
    @Synchronized fun release(value: Any) { if(owner === value) owner=null }
    fun current(value: Any) = owner === value
}
