package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock

/** In-memory durability fixture, not physical Android filesystem evidence. */
private class RouteTestBlob : LinkQrAtomicBlobStorage {
    var bytes: ByteArray? = null
    var beforeCommit: (() -> Unit)? = null
    var afterCommit: (() -> Unit)? = null
    var outcome: LinkQrCommitOutcome? = null
    private val fences = mutableSetOf<String>()
    private val lock = ReentrantLock()
    override fun read() = bytes?.copyOf()
    override fun writeAtomically(bytes: ByteArray, commitIfCurrent: (() -> LinkQrCommitOutcome) -> LinkQrCommitOutcome): LinkQrCommitOutcome {
        beforeCommit?.invoke()
        return commitIfCurrent {
            val result = outcome ?: LinkQrCommitOutcome.COMMITTED.also { this.bytes = bytes.copyOf() }
            afterCommit?.invoke()
            result
        }
    }
    override fun delete(): Boolean { bytes = null; return true }
    override fun acquireExclusiveMutationLock(): AutoCloseable { lock.lock(); return AutoCloseable { lock.unlock() } }
    override fun addQuarantineFence(token: String) = fences.add(token)
    override fun removeQuarantineFence(token: String) = fences.remove(token)
    override fun hasQuarantineFences() = fences.isNotEmpty()
    override fun clearQuarantineFences(): Boolean { fences.clear(); return true }
}

class LinkQrEndpointPersistenceTest {
    @Test fun routeStorageUsesASeparatePrivateNamespaceFromTrust() {
        val constructor = AndroidPrivateLinkQrBlobStorage::class.java.declaredConstructors.singleOrNull {
            it.parameterTypes.size == 3 && it.parameterTypes.last() == String::class.java
        }
        assertNotNull("Routes must not overwrite the paired trust record", constructor)
        val root = java.io.File("/synthetic/app-files")
        val target = AndroidPrivateLinkQrBlobStorage::class.java.getDeclaredField("target").apply { isAccessible = true }
        assertEquals(root.resolve("secure-link/peer-v1.bin"), target.get(AndroidPrivateLinkQrBlobStorage(root)))
        val routes = constructor!!.newInstance(root, AndroidLinkQrStorageSyscalls, "secure-link-endpoints")
        assertEquals(root.resolve("secure-link-endpoints/endpoints-v1.json"), target.get(routes))
        assertNotNull(runCatching { constructor.newInstance(root, AndroidLinkQrStorageSyscalls, "../outside") }.exceptionOrNull())
    }

    @Test fun recreatedRouteStoreRetainsAddressesWithoutChangingSealedTrust() {
        val routes = RouteTestBlob()
        val trust = RouteTestBlob()
        val sealer = object : LinkQrSealer {
            override fun seal(plaintext: ByteArray) = plaintext.copyOf()
            override fun unseal(sealed: ByteArray) = sealed.copyOf()
        }
        val peer = peer()
        val peers = LinkQrPeerStore(trust, sealer)
        assertEquals(LinkQrCommitOutcome.COMMITTED, peers.save(peer))
        val before = trust.bytes!!.copyOf()
        val authority = LinkQrForegroundAuthority(peers, peer.clientPin)
        val call = authority.foregroundCall(authority.enterForeground())!!
        try {
            assertEquals(LinkQrCommitOutcome.COMMITTED, LinkQrEndpointStore(routes).update(response(), peer, call) { peers.load() })
            assertEquals(listOf("192.168.1.177", "100.96.1.2"), LinkQrEndpointStore(routes).addressesFor(peer))
            assertArrayEquals(before, trust.bytes)
            assertEquals(peer, peers.load())
            assertFalse(String(routes.bytes!!).contains("grants"))
        } finally { authority.leaveForeground() }
    }

    @Test fun changedEnrollmentNeverInheritsThePreviousRoutes() {
        val routes = RouteTestBlob()
        withCall { call ->
            val store = LinkQrEndpointStore(routes)
            assertEquals(LinkQrCommitOutcome.COMMITTED, store.update(response(), peer(), call) { peer() })
            for (other in listOf(peer().copy(serverPin = "d".repeat(64)), peer().copy(clientPin = "d".repeat(64)),
                peer().copy(desktopId = "d".repeat(32)), peer().copy(host = "10.1.2.3"), peer().copy(apiPort = 8756))) {
                assertEquals(listOf(other.host), store.addressesFor(other))
            }
        }
    }

    @Test fun replacedPeerAtCommitCannotPublishRoutes() {
        val routes = RouteTestBlob()
        var current = peer()
        routes.beforeCommit = { current = current.copy(desktopId = "d".repeat(32)) }
        withCall { call ->
            assertEquals(LinkQrCommitOutcome.STALE, LinkQrEndpointStore(routes).update(response(), peer(), call) { current })
            assertNull(routes.bytes)
            assertFalse(routes.hasQuarantineFences())
        }
    }

    @Test fun uncertainPublicationStaysFencedAfterRecreation() {
        val routes = RouteTestBlob().apply { outcome = LinkQrCommitOutcome.INDETERMINATE }
        withCall { call ->
            assertEquals(LinkQrCommitOutcome.INDETERMINATE, LinkQrEndpointStore(routes).update(response(), peer(), call) { peer() })
            assertTrue(routes.hasQuarantineFences())
            assertNotNull(runCatching { LinkQrEndpointStore(routes).addressesFor(peer()) }.exceptionOrNull())
        }
    }

    @Test fun foregroundLossAfterCommitRetainsADurableFence() {
        val routes = RouteTestBlob()
        val authority = authority()
        val call = authority.foregroundCall(authority.enterForeground())!!
        routes.afterCommit = { authority.leaveForeground() }
        try {
            assertEquals(LinkQrCommitOutcome.INDETERMINATE, LinkQrEndpointStore(routes).update(response(), peer(), call) { peer() })
            assertTrue(routes.hasQuarantineFences())
            assertNotNull(runCatching { LinkQrEndpointStore(routes).addressesFor(peer()) }.exceptionOrNull())
        } finally { authority.leaveForeground() }
    }

    @Test fun malformedExistingRoutesArePreservedNotOverwritten() {
        val routes = RouteTestBlob().apply { bytes = "malformed metadata".toByteArray() }
        val before = routes.bytes!!.copyOf()
        withCall { call ->
            assertNotNull(runCatching { LinkQrEndpointStore(routes).update(response(), peer(), call) { peer() } }.exceptionOrNull())
            assertArrayEquals(before, routes.bytes)
        }
    }

    @Test fun withdrawnRoutesRetainOnlyTheOriginalEnrollmentEndpoint() {
        val routes = RouteTestBlob()
        withCall { call ->
            val store = LinkQrEndpointStore(routes)
            assertEquals(LinkQrCommitOutcome.COMMITTED, store.update(response(), peer(), call) { peer() })
            assertEquals(LinkQrCommitOutcome.COMMITTED, store.update(response().copy(
                result = response().result + ("addresses" to emptyList<String>())), peer(), call) { peer() })
            assertEquals(listOf(peer().host), LinkQrEndpointStore(routes).addressesFor(peer()))
        }
    }

    private fun authority() = LinkQrForegroundAuthority(LinkQrPeerStore(RouteTestBlob(), object : LinkQrSealer {
        override fun seal(plaintext: ByteArray) = plaintext.copyOf()
        override fun unseal(sealed: ByteArray) = sealed.copyOf()
    }), peer().clientPin)

    private fun withCall(block: (LinkQrForegroundCall) -> Unit) {
        val authority = authority()
        val call = authority.foregroundCall(authority.enterForeground())!!
        try { block(call) } finally { authority.leaveForeground() }
    }

    private fun peer() = LinkQrPeerRecord("192.168.1.177", 8754, 8755, "a".repeat(64), "c".repeat(64),
        "b".repeat(32), "Node", setOf("herdr.read"))
    private fun response(): LinkQrResponse {
        val id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val json = """{"v":1,"id":"$id","ok":true,"result":{"schema":"omarchy-link.endpoints.v1","desktop_id":"${"b".repeat(32)}","desktop_name":"Node","server_pin":"${"a".repeat(64)}","addresses":["192.168.1.177","100.96.1.2"],"port":8754,"bootstrap":8755}}"""
        return LinkQrFrameCodec.decodeResponse(json.toByteArray(), id)
    }
}
