package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test

class LinkQrEndpointMetadataTest {
    @Test fun metadataRetainsExactPairedIdentityWithoutGrantChanges() {
        val original = peer()
        val parsed = LinkQrEndpoints.parse(response(), original)
        assertEquals(listOf("192.168.1.177", "100.96.1.2"), parsed.addresses)
        assertEquals(original.serverPin, parsed.serverPin)
        assertEquals(setOf("herdr.read"), original.grants)
        assertNotNull(runCatching { (parsed.addresses as MutableList<String>).clear() }.exceptionOrNull())
    }

    @Test fun changedPeerIdentityAndInjectedGrantFieldsAreRejected() {
        val response = response()
        for ((key, value) in mapOf("desktop_id" to "d".repeat(32), "desktop_name" to "Other",
            "server_pin" to "d".repeat(64), "port" to LinkQrStrictJson.NumberToken("8756"),
            "bootstrap" to LinkQrStrictJson.NumberToken("8757"), "grants" to listOf("herdr.write"))) {
            assertNotNull(key, runCatching {
                LinkQrEndpoints.parse(response.copy(result = response.result + (key to value)), peer())
            }.exceptionOrNull())
        }
        assertNotNull(runCatching { LinkQrEndpoints.parse(response.copy(ok = false), peer()) }.exceptionOrNull())
    }

    @Test fun routeBoundsAndNumericAliasDuplicatesAreRejected() {
        val response = response()
        for (addresses in listOf(listOf("8.8.8.8"), listOf("localhost"), listOf("127.0.0.1"),
            listOf("fd12::1", "fd12:0:0:0:0:0:0:1"), List(9) { "10.0.0.${it + 1}" }, listOf(null))) {
            assertNotNull(runCatching { LinkQrEndpoints.parse(response.copy(
                result = response.result + ("addresses" to addresses)), peer()) }.exceptionOrNull())
        }
        assertTrue(LinkQrEndpoints.parse(response.copy(result = response.result +
            ("addresses" to emptyList<String>())), peer()).addresses.isEmpty())
    }

    private fun peer() = LinkQrPeerRecord("192.168.1.177", 8754, 8755, "a".repeat(64), "c".repeat(64),
        "b".repeat(32), "Node", setOf("herdr.read"))

    private fun response(): LinkQrResponse {
        val id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val json = """{"v":1,"id":"$id","ok":true,"result":{"schema":"omarchy-link.endpoints.v1","desktop_id":"${"b".repeat(32)}","desktop_name":"Node","server_pin":"${"a".repeat(64)}","addresses":["192.168.1.177","100.96.1.2"],"port":8754,"bootstrap":8755}}"""
        return LinkQrFrameCodec.decodeResponse(json.toByteArray(), id)
    }

    @Test fun endpointMetadataIsReadOnlyWithEmptyParameters() {
        assertEquals("link.endpoints", LinkQrProtocol.request("link.endpoints", emptyMap()).operation)
        assertNotNull(runCatching {
            LinkQrProtocol.request("link.endpoints", mapOf("addresses" to listOf("10.1.2.3")))
        }.exceptionOrNull())
    }
}
