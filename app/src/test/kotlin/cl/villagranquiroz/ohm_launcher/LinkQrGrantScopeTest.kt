package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.concurrent.locks.ReentrantLock

/** In-memory storage only: no file, Keystore or socket is touched. */
private class GrantTestBlob : LinkQrAtomicBlobStorage {
    var bytes: ByteArray? = null
    private val fences = mutableSetOf<String>()
    private val lock = ReentrantLock()
    override fun read() = bytes?.copyOf()
    override fun writeAtomically(bytes: ByteArray, commitIfCurrent: (() -> LinkQrCommitOutcome) -> LinkQrCommitOutcome) =
        commitIfCurrent { this.bytes = bytes.copyOf(); LinkQrCommitOutcome.COMMITTED }
    override fun delete(): Boolean { bytes = null; return true }
    override fun acquireExclusiveMutationLock(): AutoCloseable { lock.lock(); return AutoCloseable { lock.unlock() } }
    override fun addQuarantineFence(token: String) = fences.add(token)
    override fun removeQuarantineFence(token: String) = fences.remove(token)
    override fun hasQuarantineFences() = fences.isNotEmpty()
    override fun clearQuarantineFences(): Boolean { fences.clear(); return true }
}

private object GrantTestSealer : LinkQrSealer {
    override fun seal(plaintext: ByteArray) = plaintext.copyOf()
    override fun unseal(sealed: ByteArray) = sealed.copyOf()
}

class LinkQrGrantScopeTest {
    private val clientPin = "c".repeat(64)
    private val desktopId = "b".repeat(32)
    private val attempt = "e".repeat(32)
    private val id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val everyGrant = setOf("themes.read", "themes.write", "herdr.read", "t3.envs")

    @Test fun everySupportedGrantSurvivesTheStoredPeer() {
        val blob = GrantTestBlob()
        val record = peer(everyGrant)
        assertEquals(LinkQrCommitOutcome.COMMITTED, LinkQrPeerStore(blob, GrantTestSealer).save(record))
        assertEquals(record, LinkQrPeerStore(blob, GrantTestSealer).inspectForReconciliation())
    }

    @Test fun recordWrittenByTheInstalledAppStillLoads() {
        val blob = GrantTestBlob()
        val record = peer(setOf("herdr.read", "themes.read"))
        // Bytes built by hand from the v1 layout, not by the encoder under test.
        blob.bytes = ByteArrayOutputStream().also { raw -> DataOutputStream(raw).use { out ->
            fun text(value: String) { val b = value.toByteArray(); out.writeInt(b.size); out.write(b) }
            out.writeInt(0x4f4c5031); out.writeInt(1); text(record.host); out.writeInt(8754); out.writeInt(8755)
            text(record.serverPin); text(record.clientPin); text(record.desktopId); text(record.desktopName)
            out.writeInt(2); text("herdr.read"); text("themes.read")
        } }.toByteArray()
        assertEquals(record, LinkQrPeerStore(blob, GrantTestSealer).inspectForReconciliation())
    }

    @Test fun unknownGrantIsNeverStoredOrAccepted() {
        val blob = GrantTestBlob()
        assertTrue(runCatching { LinkQrPeerStore(blob, GrantTestSealer).save(peer(setOf("shell.exec"))) }.isFailure)
        assertNull(blob.bytes)
        assertTrue(runCatching { LinkQrAuthenticatedStatus.fromLinkStatus(status(listOf("shell.exec"))) }.isFailure)
        assertTrue(runCatching { LinkQrAuthenticatedStatus.fromLinkStatus(status(listOf("t3.envs", "t3.envs"))) }.isFailure)
    }

    @Test fun pairingWithT3EnvironmentsReachesADurablePeer() {
        val blob = GrantTestBlob()
        val store = LinkQrPeerStore(blob, GrantTestSealer)
        val authority = LinkQrForegroundAuthority(store, clientPin)
        val lease = authority.enterForeground()
        try {
            LinkPairQr.parse(qr()).use { qr ->
                val begin = LinkQrPairBeginResult(response("""{"attempt":"$attempt","code":"0123abcd","state":"pending","expires_in":120}"""), everyGrant)
                assertTrue(authority.recordPairBegin(lease, qr, begin))
                val approval = authority.acceptPairStatus(lease, response(
                    """{"attempt":"$attempt","code":"0123abcd","state":"approved","grants":${json(everyGrant)},"desktop_id":"$desktopId","desktop_name":"Node"}"""))
                assertNotNull(approval)
                val status = LinkQrAuthenticatedStatus.fromLinkStatus(status(everyGrant))
                assertEquals(LinkQrPersistResult.PERSISTED, authority.persistVerified(lease, qr, approval!!, status))
            }
            assertEquals(everyGrant, store.load()?.grants)
        } finally { authority.leaveForeground() }
    }

    private fun peer(grants: Set<String>) = LinkQrPeerRecord("192.168.1.31", 8754, 8755, "a".repeat(64),
        clientPin, desktopId, "Node", grants)
    private fun json(values: Collection<String>) = values.joinToString(",", "[", "]") { "\"$it\"" }
    private fun status(grants: Collection<String>) = response(
        """{"desktop_id":"$desktopId","desktop_name":"Node","grants":${json(grants)},"client_pin":"$clientPin"}""")
    private fun response(result: String) =
        LinkQrFrameCodec.decodeResponse("""{"v":1,"id":"$id","ok":true,"result":$result}""".toByteArray(), id)
    private fun qr() = LinkPairQr.PREFIX + LinkQrBase64Url.encode(
        """{"v":1,"host":"192.168.1.31","port":8754,"bootstrap":8755,"pin":"${"a".repeat(64)}","ticket":"${"d".repeat(32)}","secret":"${"f".repeat(64)}"}""".toByteArray())
}
