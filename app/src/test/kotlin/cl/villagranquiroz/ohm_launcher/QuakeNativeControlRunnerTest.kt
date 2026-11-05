package cl.villagranquiroz.ohm_launcher

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.DataInputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Runner lifecycle plus production route policy (loopback rejected, failover on connect refusal). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QuakeNativeControlRunnerTest {
    private val directUi: (Runnable) -> Unit = { it.run() }

    private class FakeTransport : QuakeNativeControlTransport {
        val polls = ArrayDeque<QuakeNativePoll>()
        var releases = 0; var closes = 0; var ready = true
        override val streamId = "a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d"
        override val isInputReady get() = ready
        override fun sendInput(bytes: ByteArray) = ready
        override fun confirmRenderedFrame(sequence: BigInteger, wireSha256: String) = ready
        override fun poll(): QuakeNativePoll = polls.removeFirstOrNull() ?: QuakeNativePoll.Idle
        override fun release(): QuakeNativeTerminalRecord.Closed { releases++; return QuakeNativeTerminalRecord.Closed("quarantined") }
        override fun close() { closes++; ready = false }
    }

    private fun endedWithin(session: QuakeNativeControlSession, millis: Long): Boolean {
        val deadline = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < deadline) {
            if (session.isEnded) return true
            Thread.sleep(2)
        }
        return session.isEnded
    }

    @Test fun runnerStopsAtSourceCloseWithoutReplay() {
        val transport = FakeTransport()
        repeat(3) { transport.polls += QuakeNativePoll.Idle }
        transport.polls += QuakeNativePoll.Record(("{\"type\":\"terminal.closed\",\"status\":\"quarantined\"}\n").toByteArray())
        val view = QuakeRemoteTerminalView(RuntimeEnvironment.getApplication())
        val ended = mutableListOf<QuakeNativeControlSession.EndReason>()
        val session = QuakeNativeControlSession(transport, view, directUi) { ended += it }
        val threads = mutableListOf<Thread>()
        QuakeNativeControlRunner(session, 2) { runnable -> Thread(runnable).also(threads::add) }.use { runner ->
            assertTrue(endedWithin(session, 2000))
            runner.close()
        }
        assertEquals(listOf(QuakeNativeControlSession.EndReason.SOURCE_CLOSED), ended)
        assertEquals(0, transport.releases)
        assertEquals(1, transport.closes)
        assertTrue(threads.single().isAlive.not())
    }

    @Test fun closeJoinsAnIdleRunnerAndReleasesExactlyOnce() {
        val transport = FakeTransport()
        val view = QuakeRemoteTerminalView(RuntimeEnvironment.getApplication())
        val ended = mutableListOf<QuakeNativeControlSession.EndReason>()
        val session = QuakeNativeControlSession(transport, view, directUi) { ended += it }
        val threads = mutableListOf<Thread>()
        val runner = QuakeNativeControlRunner(session, 50) { runnable -> Thread(runnable).also(threads::add) }
        runner.close()
        assertTrue(session.isEnded)
        assertEquals(listOf(QuakeNativeControlSession.EndReason.RELEASED), ended)
        assertEquals(1, transport.releases)
        assertEquals(1, transport.closes)
        assertFalse(threads.single().isAlive)
    }

    @Test fun productionOpenRejectsLoopbackDuplicateAndPublicRoutesBeforeConnecting() {
        val identity = Identity(false)
        val target = target()
        val foreground = foreground(identity)
        for (routes in listOf(
            listOf("127.0.0.1"), listOf("10.0.0.1", "10.0.0.1"), listOf("8.8.8.8"), listOf("desktop.lan"))) {
            val failure = runCatching {
                QuakeNativeControlClient.open(identity, routes, 9, "a".repeat(64), foreground, 500, target, 80, 24)
            }.exceptionOrNull()
            assertTrue("routes=$routes -> $failure", failure is IllegalArgumentException)
        }
    }

    @Test fun loopbackFailoverUsesNextAddressOnlyAfterConnectRefusal() {
        TlsFixture(address = "127.0.0.2").use { server ->
            val port = server.port
            val freeHolder = java.net.ServerSocket()
            freeHolder.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            freeHolder.close() // 127.0.0.1:port is now closed; 127.0.0.2:port serves TLS.
            val (client, first) = QuakeNativeControlClient.openForLoopbackTests(server.clientIdentity,
                listOf("127.0.0.1", "127.0.0.2"), port, server.serverPin, foreground(server.clientIdentity),
                3000, target(), 80, 24)
            try {
                assertEquals(BigInteger.ONE, first.sequence)
                assertEquals(1, server.connections.get())
                assertEquals(listOf("open"), server.operations.toList())
            } finally { client.close() }
        }
    }

    private fun target() = LinkQrHerdrAgent("b".repeat(32), "a".repeat(32), "session", "Synthetic Agent", "idle",
        false, "owner", 1, emptyList())

    private fun foreground(identity: LinkQrClientIdentity): LinkQrForegroundCall {
        val store = LinkQrPeerStore(Blob(), object : LinkQrSealer {
            override fun seal(plaintext: ByteArray) = plaintext.copyOf()
            override fun unseal(sealed: ByteArray) = sealed.copyOf()
        })
        val authority = LinkQrForegroundAuthority(store, fingerprint(identity.certificate()))
        return authority.foregroundCall(authority.enterForeground())!!
    }

    private class TlsFixture(address: String) : AutoCloseable {
        val clientIdentity = Identity(false)
        private val serverIdentity = Identity(true)
        val serverPin = fingerprint(serverIdentity.certificate())
        val connections = AtomicInteger()
        val operations = java.util.Collections.synchronizedList(mutableListOf<String>())
        private val listener: SSLServerSocket
        private val executor = Executors.newSingleThreadExecutor()
        val port: Int get() = listener.localPort
        init {
            val trust = object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = error("unused")
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                    require(chain.isNotEmpty() && fingerprint(chain[0]) == fingerprint(clientIdentity.certificate()))
                }
            }
            val context = SSLContext.getInstance("TLS").apply { init(serverIdentity.keyManagers(), arrayOf(trust), null) }
            listener = (context.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
                bind(InetSocketAddress(InetAddress.getByName(address), 0)); needClientAuth = true; soTimeout = 3500
            }
            executor.submit {
                listener.accept().use { accepted ->
                    connections.incrementAndGet()
                    val socket = accepted as SSLSocket
                    socket.soTimeout = 3000; socket.startHandshake()
                    val input = DataInputStream(socket.inputStream)
                    val length = input.readInt(); require(length in 1..LinkQrProtocol.MAX_FRAME_BYTES)
                    val raw = ByteArray(length); input.readFully(raw)
                    val request = LinkQrStrictJson.parseObject(String(raw, Charsets.UTF_8))
                    require(request["op"] == "herdr.control.start")
                    operations += "open"
                    val frame = ("{\"type\":\"terminal.frame\",\"seq\":1,\"encoding\":\"ansi\",\"width\":80,\"height\":24," +
                        "\"full\":true,\"bytes\":\"G1syShtbSA==\"}\n").toByteArray()
                    val reply = LinkQrJsonWriter.encode(mapOf("v" to 1, "id" to request["id"], "ok" to true,
                        "result" to mapOf("stream" to "a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d",
                            "record" to LinkQrStandardBase64.encode(frame))))
                    LinkQrFrameCodec.write(socket.outputStream, reply.toByteArray())
                }
            }
        }
        override fun close() { listener.close(); executor.shutdownNow(); assertTrue(executor.awaitTermination(4, TimeUnit.SECONDS)) }
    }

    private class Identity(server: Boolean) : LinkQrClientIdentity {
        private val key = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        private val name = X500Name(if (server) "CN=synthetic-open-server" else "CN=synthetic-open-client")
        private val leaf = JcaX509CertificateConverter().getCertificate(JcaX509v3CertificateBuilder(name,
            BigInteger.ONE, Date(System.currentTimeMillis() - 60000), Date(System.currentTimeMillis() + 300000), name, key.public)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(if (server) KeyPurposeId.id_kp_serverAuth else KeyPurposeId.id_kp_clientAuth))
            .build(JcaContentSignerBuilder("SHA256withECDSA").build(key.private)))
        override fun certificate(): X509Certificate = leaf
        override fun keyManagers(): Array<KeyManager> {
            val password = "synthetic-open".toCharArray(); val store = KeyStore.getInstance("PKCS12")
            store.load(null); store.setKeyEntry("fixture", key.private, password, arrayOf(leaf))
            return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }.keyManagers
        }
    }

    private class Blob : LinkQrAtomicBlobStorage {
        private var bytes: ByteArray? = null; private val fences = mutableSetOf<String>()
        override fun read() = bytes?.copyOf()
        override fun writeAtomically(bytes: ByteArray, commitIfCurrent: (() -> LinkQrCommitOutcome) -> LinkQrCommitOutcome) =
            commitIfCurrent { this.bytes = bytes.copyOf(); LinkQrCommitOutcome.COMMITTED }
        override fun delete(): Boolean { bytes = null; return true }
        override fun acquireExclusiveMutationLock() = AutoCloseable { }
        override fun addQuarantineFence(token: String) = fences.add(token)
        override fun removeQuarantineFence(token: String) = fences.remove(token)
        override fun hasQuarantineFences() = fences.isNotEmpty()
        override fun clearQuarantineFences(): Boolean { fences.clear(); return true }
    }

    private companion object {
        fun fingerprint(certificate: X509Certificate) =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }
    }
}
