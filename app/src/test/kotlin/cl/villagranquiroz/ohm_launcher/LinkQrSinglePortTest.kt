package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock

/** In-memory storage only: no file, Keystore or socket is touched. */
class LinkQrSinglePortTest {
    /** The daemon keeps version 1 as its default for the published app; version 2 was never released. */
    @Test fun versionOneKeepsItsRules() {
        val v1 = linkedMapOf("v" to "1", "host" to "\"192.168.1.31\"", "port" to "8754", "bootstrap" to "8755",
            "pin" to "\"${"a".repeat(64)}\"", "ticket" to "\"${"b".repeat(32)}\"", "secret" to "\"${"c".repeat(64)}\"")
        assertTrue(accepts(LinkPairQr.PREFIX, v1))
        for (prefix in listOf("OMARCHY-LINK:2:", LinkPairQr.COMPACT_PREFIX)) assertFalse(prefix, accepts(prefix, v1))
        assertFalse(accepts("OMARCHY-LINK:2:", v1 - "bootstrap" + ("v" to "2")))
        for ((key, value) in listOf("v" to "2", "v" to "1.0", "port" to "0", "port" to "65536", "port" to "\"8754\"",
            "bootstrap" to "8754", "host" to "\"8.8.8.8\"", "host" to "\"127.0.0.1\"", "pin" to "\"${"A".repeat(64)}\"",
            "ticket" to "\"short\"", "secret" to "\"short\"", "extra" to "1")) {
            assertFalse("$key=$value", accepts(LinkPairQr.PREFIX, v1 + (key to value)))
        }
        for (key in v1.keys) assertFalse(key, accepts(LinkPairQr.PREFIX, v1 - key))
    }

    @Test fun singlePortPeerSurvivesStorage() {
        var bytes: ByteArray? = null
        val fences = mutableSetOf<String>()
        val lock = ReentrantLock()
        val blob = object : LinkQrAtomicBlobStorage {
            override fun read() = bytes?.copyOf()
            override fun writeAtomically(bytes_: ByteArray, commitIfCurrent: (() -> LinkQrCommitOutcome) -> LinkQrCommitOutcome) =
                commitIfCurrent { bytes = bytes_.copyOf(); LinkQrCommitOutcome.COMMITTED }
            override fun delete(): Boolean { bytes = null; return true }
            override fun acquireExclusiveMutationLock(): AutoCloseable { lock.lock(); return AutoCloseable { lock.unlock() } }
            override fun addQuarantineFence(token: String) = fences.add(token)
            override fun removeQuarantineFence(token: String) = fences.remove(token)
            override fun hasQuarantineFences() = fences.isNotEmpty()
            override fun clearQuarantineFences(): Boolean { fences.clear(); return true }
        }
        val sealer = object : LinkQrSealer {
            override fun seal(plaintext: ByteArray) = plaintext.copyOf()
            override fun unseal(sealed: ByteArray) = sealed.copyOf()
        }
        assertEquals(LinkQrCommitOutcome.COMMITTED, LinkQrPeerStore(blob, sealer).save(peer(8420, 8420)))
        assertEquals(peer(8420, 8420), LinkQrPeerStore(blob, sealer).inspectForReconciliation())
    }

    @Test fun endpointsMustMatchThePortsOfThePairedPeer() {
        assertEquals(8420, LinkQrEndpoints.parse(endpoints(8420, 8420), peer(8420, 8420)).apiPort)
        // A PC serving both layouts must answer each phone with the ports that phone paired with.
        assertTrue(runCatching { LinkQrEndpoints.parse(endpoints(8420, 8420), peer(8754, 8755)) }.isFailure)
        assertTrue(runCatching { LinkQrEndpoints.parse(endpoints(8754, 8755), peer(8420, 8420)) }.isFailure)
    }

    private fun accepts(prefix: String, values: Map<String, String>): Boolean {
        val text = qr(prefix, values)
        val parsed = runCatching { LinkPairQr.parse(text).close() }.isSuccess
        assertEquals(parsed, LinkQrLivePayload.accepts(text))
        return parsed
    }
    private fun qr(prefix: String, values: Map<String, String>) = prefix + LinkQrBase64Url.encode(
        values.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }.toByteArray())
    private fun peer(api: Int, bootstrap: Int) = LinkQrPeerRecord("192.168.1.31", api, bootstrap, "a".repeat(64),
        "c".repeat(64), "b".repeat(32), "Node", setOf("themes.read"))
    private fun endpoints(api: Int, bootstrap: Int): LinkQrResponse {
        val id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        return LinkQrFrameCodec.decodeResponse("""{"v":1,"id":"$id","ok":true,"result":{"schema":"omarchy-link.endpoints.v1","desktop_id":"${"b".repeat(32)}","desktop_name":"Node","server_pin":"${"a".repeat(64)}","addresses":["192.168.1.31"],"port":$api,"bootstrap":$bootstrap}}""".toByteArray(), id)
    }
}
