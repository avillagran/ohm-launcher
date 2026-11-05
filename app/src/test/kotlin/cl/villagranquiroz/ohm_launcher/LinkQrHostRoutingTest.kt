package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test

/** Synthetic endpoint literals only; eligibility never proves reachability or trust. */
class LinkQrHostRoutingTest {
    @Test fun sharedAddressRoutesWorkInBothQrAndSavedPeerValidation() {
        for (host in listOf("100.64.0.1", "100.96.1.2", "100.127.255.254", "fd7a:115c:a1e0::1", "192.168.1.8")) {
            assertTrue(host, LinkQrHost.isPrivateLiteral(host))
            LinkPairQr.parse(qr(host)).use { assertEquals(host, it.host) }
        }
    }

    @Test fun publicMalformedAndLocalServiceRoutesRemainRejected() {
        for (host in listOf("100.63.255.255", "100.128.0.1", "100.064.0.1", "100.96.1.2.example",
            "8.8.8.8", "127.0.0.1", "169.254.169.254", "::1", "fe80::1", "[fd7a:115c:a1e0::1]",
            "fd7a:115c:a1e0::1%eth0", "https://100.96.1.2", "100.96.1.2\n")) {
            assertFalse(host, LinkQrHost.isPrivateLiteral(host))
            assertNotNull(host, runCatching { LinkPairQr.parse(qr(host)).close() }.exceptionOrNull())
        }
    }

    private fun qr(host: String): String {
        val escapedHost = host.replace("\n", "\\n")
        val json = """{"v":1,"host":"$escapedHost","port":8754,"bootstrap":8755,"pin":"${"a".repeat(64)}","ticket":"${"b".repeat(32)}","secret":"${"c".repeat(64)}"}"""
        return LinkPairQr.PREFIX + LinkQrBase64Url.encode(json.toByteArray())
    }
}
