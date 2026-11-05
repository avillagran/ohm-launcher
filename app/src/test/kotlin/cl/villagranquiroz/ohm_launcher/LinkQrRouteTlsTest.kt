package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.DataInputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.*

/** Actual loopback mTLS with ephemeral synthetic identities; not a phone/desktop E2E. */
class LinkQrRouteTlsTest {
    @Test fun refusedAddressFallsBackWithTheSamePinnedPeer() {
        Fixture().use { fixture ->
            withCall(fixture) { peer, call ->
                val response = LinkQrTlsClient.forLoopbackTests(fixture.client, 2500).readPeer(
                    peer, "link.status", emptyMap(), call, listOf("127.0.0.2", "127.0.0.1"))
                assertTrue(response.ok)
                assertEquals(peer.desktopId, LinkQrAuthenticatedStatus.fromLinkStatus(response).desktopId)
                assertEquals(1, fixture.requests.get())
            }
        }
    }

    @Test fun protocolDenialIsAuthoritativeAndNotRetried() {
        Fixture(mode = "denied").use { denied ->
            Fixture("127.0.0.2", denied.peer().apiPort, denied.client, denied.server).use { alternate ->
                withCall(denied) { peer, call ->
                    val response = LinkQrTlsClient.forLoopbackTests(denied.client, 2000).readPeer(
                        peer, "link.status", emptyMap(), call, listOf("127.0.0.1", "127.0.0.2"))
                    assertFalse(response.ok)
                    assertEquals(1, denied.requests.get())
                    assertEquals(0, alternate.connections.get())
                }
            }
        }
    }

    @Test fun wrongPinReachesHandshakeButNeverTriesTheNextAddress() {
        Fixture().use { wrong ->
            Fixture("127.0.0.2", wrong.peer().apiPort, wrong.client).use { expected ->
                withCall(expected) { peer, call ->
                    val failure = runCatching { LinkQrTlsClient.forLoopbackTests(expected.client, 2000).readPeer(
                        peer, "link.status", emptyMap(), call, listOf("127.0.0.1", "127.0.0.2")) }.exceptionOrNull()
                    assertTrue(failure.toString(), failure is SSLException)
                    assertEquals(1, wrong.connections.get())
                    assertEquals(0, wrong.requests.get())
                    assertEquals(0, expected.connections.get())
                }
            }
        }
    }

    @Test fun changedDesktopIdentityCannotBeHiddenByFailover() {
        Fixture(mode = "wrong_id").use { wrong ->
            Fixture("127.0.0.2", wrong.peer().apiPort, wrong.client, wrong.server).use { alternate ->
                withCall(wrong) { peer, call ->
                    assertTrue(runCatching { LinkQrTlsClient.forLoopbackTests(wrong.client, 2000).readPeer(
                        peer, "link.status", emptyMap(), call, listOf("127.0.0.1", "127.0.0.2")) }.exceptionOrNull() is IllegalArgumentException)
                    assertEquals(1, wrong.requests.get())
                    assertEquals(0, alternate.connections.get())
                }
            }
        }
    }

    @Test fun routingRejectsWritesAndPairingBeforeConnecting() {
        Fixture().use { fixture ->
            withCall(fixture) { peer, call ->
                for (operation in listOf("themes.select", "link.forget", "pair.begin", "herdr.control.start")) {
                    assertTrue(runCatching { LinkQrTlsClient.forLoopbackTests(fixture.client, 2000).readPeer(
                        peer, operation, emptyMap(), call, listOf("127.0.0.1")) }.exceptionOrNull() is IllegalArgumentException)
                }
                assertEquals(0, fixture.connections.get())
                assertEquals(0, fixture.requests.get())
            }
        }
    }

    @Test fun allRouteAttemptsShareOneDeadline() {
        Fixture(mode = "drop", delayMillis = 350).use { first ->
            Fixture("127.0.0.2", first.peer().apiPort, first.client, first.server,
                mode = "drop", delayMillis = 1000).use { alternate ->
                withCall(first) { peer, call ->
                    val workers = java.util.concurrent.CountDownLatch(2)
                    val client = LinkQrTlsClient.forLoopbackTests(first.client, 700,
                        LinkQrTlsIoTestHooks(afterIoWorkerFinished = { workers.countDown() }))
                    val started = System.nanoTime()
                    val failure = runCatching { client.readPeer(peer, "link.status", emptyMap(), call,
                        listOf("127.0.0.1", "127.0.0.2")) }.exceptionOrNull()
                    val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    assertTrue(failure.toString(), failure is java.net.SocketTimeoutException)
                    assertTrue("elapsed=$elapsed", elapsed in 550..1000)
                    assertEquals(1, first.requests.get())
                    assertEquals(1, alternate.requests.get())
                    assertTrue(workers.await(2, TimeUnit.SECONDS))
                }
            }
        }
    }

    @Test fun authenticatedMetadataRefreshPopulatesOnlyTheRouteSidecar() {
        Fixture(mode = "endpoints").use { fixture ->
            withCall(fixture) { peer, call ->
                val blob = Blob()
                val store = LinkQrEndpointStore(blob)
                assertTrue(LinkQrTlsClient.forLoopbackTests(fixture.client, 2000).refreshEndpointRoutes(
                    call, peer, store, { peer }, listOf("127.0.0.1")))
                assertEquals(listOf("192.168.1.177", "100.96.1.2"), LinkQrEndpointStore(blob).addressesFor(peer))
                assertFalse(String(blob.read()!!).contains("grants"))
                assertEquals(1, fixture.requests.get())
            }
        }
    }

    @Test fun deniedMetadataRefreshDoesNotCreateStoredRoutes() {
        Fixture(mode = "denied").use { fixture ->
            withCall(fixture) { peer, call ->
                val blob = Blob()
                assertFalse(LinkQrTlsClient.forLoopbackTests(fixture.client, 2000).refreshEndpointRoutes(
                    call, peer, LinkQrEndpointStore(blob), { peer }, listOf("127.0.0.1")))
                assertNull(blob.read())
                assertEquals(1, fixture.requests.get())
            }
        }
    }

    @Test fun peerChangedDuringMetadataReadCannotPublishRoutes() {
        Fixture(mode = "endpoints").use { fixture ->
            withCall(fixture) { peer, call ->
                val blob = Blob()
                var checks = 0
                assertNotNull(runCatching { LinkQrTlsClient.forLoopbackTests(fixture.client, 2000).refreshEndpointRoutes(
                    call, peer, LinkQrEndpointStore(blob), {
                        if (++checks == 1) peer else peer.copy(desktopId = "d".repeat(32))
                    }, listOf("127.0.0.1")) }.exceptionOrNull())
                assertNull(blob.read())
                assertEquals(1, fixture.requests.get())
            }
        }
    }

    private fun withCall(fixture: Fixture, block: (LinkQrPeerRecord, LinkQrForegroundCall) -> Unit) {
        val trust = Blob()
        val store = LinkQrPeerStore(trust, object : LinkQrSealer {
            override fun seal(plaintext: ByteArray) = plaintext.copyOf()
            override fun unseal(sealed: ByteArray) = sealed.copyOf()
        })
        val peer = fixture.peer()
        assertEquals(LinkQrCommitOutcome.COMMITTED, store.save(peer))
        val before = trust.read()!!.copyOf()
        val authority = LinkQrForegroundAuthority(store, peer.clientPin)
        val call = authority.foregroundCall(authority.enterForeground())!!
        try {
            block(peer, call)
            assertArrayEquals("Read routing must not modify sealed trust", before, trust.read())
        } finally { authority.leaveForeground() }
    }

    private class Blob : LinkQrAtomicBlobStorage {
        private var bytes: ByteArray? = null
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

    private class Identity(server: Boolean) : LinkQrClientIdentity {
        private val key = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        private val name = X500Name(if (server) "CN=synthetic-server" else "CN=synthetic-client")
        private val leaf = JcaX509CertificateConverter().getCertificate(JcaX509v3CertificateBuilder(name,
            BigInteger.ONE, Date(System.currentTimeMillis() - 60000), Date(System.currentTimeMillis() + 300000), name, key.public)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(
                if (server) KeyPurposeId.id_kp_serverAuth else KeyPurposeId.id_kp_clientAuth))
            .build(JcaContentSignerBuilder("SHA256withECDSA").build(key.private)))
        override fun certificate(): X509Certificate = leaf
        override fun keyManagers(): Array<KeyManager> {
            val password = "synthetic-fixture".toCharArray()
            val store = KeyStore.getInstance("PKCS12").apply { load(null); setKeyEntry("fixture", key.private, password, arrayOf(leaf)) }
            return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }.keyManagers
        }
    }

    private class Fixture(address: String = "127.0.0.1", port: Int = 0,
        val client: LinkQrClientIdentity = Identity(false), val server: LinkQrClientIdentity = Identity(true),
        private val mode: String = "status", private val delayMillis: Long = 0) : AutoCloseable {
        val requests = AtomicInteger()
        val connections = AtomicInteger()
        private val worker = Executors.newSingleThreadExecutor()
        private val listener: SSLServerSocket
        private val future: java.util.concurrent.Future<*>
        init {
            val trustedClient = LinkQrTlsClient.fingerprint(client.certificate())
            val trust = object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = error("unused")
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                    require(chain.isNotEmpty() && LinkQrTlsClient.fingerprint(chain[0]) == trustedClient)
                }
            }
            val context = SSLContext.getInstance("TLS").apply { init(server.keyManagers(), arrayOf(trust), null) }
            listener = (context.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
                bind(InetSocketAddress(InetAddress.getByName(address), port)); needClientAuth = true; soTimeout = 3500
            }
            future = worker.submit {
                listener.accept().use { accepted ->
                    connections.incrementAndGet()
                    val socket = accepted as SSLSocket
                    socket.soTimeout = 3000
                    socket.startHandshake()
                    val input = DataInputStream(socket.inputStream)
                    val length = input.readInt()
                    require(length in 1..LinkQrProtocol.MAX_FRAME_BYTES)
                    val bytes = ByteArray(length)
                    input.readFully(bytes)
                    val request = LinkQrStrictJson.parseObject(String(bytes, Charsets.UTF_8))
                    requests.incrementAndGet()
                    if (delayMillis > 0) try { Thread.sleep(delayMillis) } catch (_: InterruptedException) {
                        if (listener.isClosed) return@submit else throw IllegalStateException("Unexpected fixture interruption")
                    }
                    if (mode == "drop") return@use
                    val peer = peer()
                    val result = if (mode == "endpoints") mapOf("schema" to "omarchy-link.endpoints.v1",
                        "desktop_id" to peer.desktopId, "desktop_name" to peer.desktopName, "server_pin" to peer.serverPin,
                        "port" to peer.apiPort, "bootstrap" to peer.bootstrapPort, "addresses" to listOf("192.168.1.177", "100.96.1.2"))
                    else mapOf("desktop_id" to if (mode == "wrong_id") "d".repeat(32) else peer.desktopId,
                        "desktop_name" to peer.desktopName, "client_pin" to peer.clientPin, "grants" to peer.grants.toList())
                    val response = if (mode == "denied") LinkQrJsonWriter.encode(mapOf("v" to 1, "id" to request["id"],
                        "ok" to false, "error" to "not_authorized")) else LinkQrJsonWriter.encode(mapOf("v" to 1,
                        "id" to request["id"], "ok" to true, "result" to result))
                    LinkQrFrameCodec.write(socket.outputStream, response.toByteArray())
                }
            }
        }
        fun peer() = LinkQrPeerRecord("192.168.1.177", listener.localPort,
            if (listener.localPort == 65535) 65534 else listener.localPort + 1,
            LinkQrTlsClient.fingerprint(server.certificate()), LinkQrTlsClient.fingerprint(client.certificate()),
            "b".repeat(32), "Synthetic Node", setOf("herdr.read"))
        override fun close() {
            listener.close()
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(4, TimeUnit.SECONDS))
            if (requests.get() > 0) future.get(1, TimeUnit.SECONDS)
        }
    }
}
