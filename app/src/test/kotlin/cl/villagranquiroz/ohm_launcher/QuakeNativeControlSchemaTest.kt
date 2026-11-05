package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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

/** Synthetic loopback authority checks for the exact native control schema; no real Herdr or consent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class QuakeNativeControlSchemaTest {
    @Test fun positiveNativeFlowUsesStrictFramesAndCorrelatedSingleFlightWriter() {
        Fixture().use { fixture ->
            val target = target()
            val (client, first) = QuakeNativeControlClient.openForLoopbackTests(fixture.clientIdentity,
                "127.0.0.1", fixture.port, fixture.serverPin, fixture.foreground(), 3000, target, 80, 24)
            try {
                assertEquals(BigInteger.ONE, first.sequence)
                assertEquals(80, first.columns); assertEquals(24, first.rows)
                assertTrue(first.wireSha256.matches(Regex("[0-9a-f]{64}")))
                assertEquals("open", fixture.operations.joinToString(","))
                assertTrue(client.confirmRenderedFrame(first.sequence, first.wireSha256))
                assertFalse(client.sendInput(ByteArray(4097)))
                assertTrue(client.sendInput("exact-λ😀\r".toByteArray(Charsets.UTF_8)))
                assertEquals("open,confirm,input", fixture.operations.joinToString(","))
                assertEquals(listOf(
                    "127.0.0.1:" + fixture.port + ":80x24",
                    first.sequence.toString() + ":" + first.wireSha256,
                    "1:exact-λ😀\r"
                ), fixture.observed)
                val closed = client.release()
                assertEquals("quarantined", closed.status)
                assertFalse(client.sendInput(byteArrayOf(65)))
                assertFalse(client.isInputReady)
                assertEquals("open,confirm,input,release", fixture.operations.joinToString(","))
            } finally { client.close() }
        }
    }

    @Test fun startIsNotAReadRouteAndWrongPinNeverConnects() {
        Fixture().use { fixture ->
            val closedPort = Fixture().also { it.close() }.port
            val peer = fixture.peer()
            fixture.withCall { call ->
                assertTrue(runCatching { LinkQrTlsClient.forLoopbackTests(fixture.clientIdentity, 1200).readPeer(
                    peer, "herdr.control.start", emptyMap(), call, listOf("127.0.0.1")) }.exceptionOrNull() is IllegalArgumentException)
            }
            assertEquals(0, fixture.connections.get())
            Fixture(otherServer = true).use { wrong ->
                val target = target()
                val failure = runCatching { QuakeNativeControlClient.openForLoopbackTests(wrong.clientIdentity,
                    "127.0.0.1", closedPort, wrong.serverPin, wrong.foreground(), 1200, target, 80, 24) }.exceptionOrNull()
                assertTrue(failure.toString(), failure is java.net.ConnectException || failure is java.net.SocketTimeoutException ||
                    failure is javax.net.ssl.SSLException || failure is java.io.EOFException)
                assertEquals(0, fixture.connections.get())
                assertEquals(0, wrong.connections.get())
            }
        }
    }

    @Test fun schemaRejectsMalformedBoundaryValuesBeforeIo() {
        val id = UUID_ZERO
        val stream = "a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d"
        val validStart = mapOf("instance" to "a".repeat(32), "session" to "session", "agent" to "b".repeat(32), "cols" to 80, "rows" to 24)
        assertEquals("herdr.control.start", LinkQrProtocol.request("herdr.control.start", validStart, id).operation)
        val invalid = listOf(
            validStart + ("extra" to true), validStart - "agent",
            validStart + ("instance" to "A".repeat(32)), validStart + ("session" to ""),
            validStart + ("cols" to 1), validStart + ("rows" to 201), validStart + ("cols" to 80L),
            mapOf("stream" to stream, "action" to "poll", "extra" to null),
            mapOf("stream" to stream, "action" to "confirm", "sequence" to "0", "sha256" to "a".repeat(64)),
            mapOf("stream" to stream, "action" to "confirm", "sequence" to "1", "sha256" to "A".repeat(64)),
            mapOf("stream" to stream, "action" to "input", "bytes" to "AAA"),
            mapOf("stream" to stream, "action" to "input", "bytes" to "AA=A"),
            mapOf("stream" to stream, "action" to "input", "bytes" to ""),
            mapOf("stream" to stream, "action" to "input", "bytes" to LinkQrStandardBase64.encodeUnchecked(ByteArray(4097))),
            mapOf("stream" to stream), mapOf("stream" to stream, "action" to "unknown"),
            mapOf("stream" to stream.uppercase(), "action" to "poll")
        )
        invalid.forEachIndexed { index, params ->
            val operation = if ("cols" in params || "agent" in params) "herdr.control.start" else "herdr.control.step"
            val result = runCatching { LinkQrProtocol.request(operation, params, id) }
            assertTrue("case $index op=$operation params=$params -> ${result.exceptionOrNull()}", result.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(runCatching { LinkQrProtocol.request("herdr.control.release", mapOf("stream" to stream), id) }.isSuccess)
        assertArrayEquals(byteArrayOf(65), LinkQrStandardBase64.decode(LinkQrStandardBase64.encode(byteArrayOf(65))))
    }

    private class Fixture(otherServer: Boolean = false) : AutoCloseable {
        val clientIdentity = Identity(false)
        private val serverIdentity = Identity(true)
        val serverPin = companionFingerprint(serverIdentity.certificate())
        val connections = AtomicInteger(); val operations = java.util.Collections.synchronizedList(mutableListOf<String>())
        val observed = java.util.Collections.synchronizedList(mutableListOf<String>())
        private val listener: SSLServerSocket; private val executor = Executors.newSingleThreadExecutor()
        val port: Int get() = listener.localPort
        init {
            val trust = object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = error("unused")
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                    require(chain.isNotEmpty() && companionFingerprint(chain[0]) == companionFingerprint(clientIdentity.certificate()))
                }
            }
            val context = SSLContext.getInstance("TLS").apply { init(serverIdentity.keyManagers(), arrayOf(trust), null) }
            listener = (context.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0)); needClientAuth = true; soTimeout = 3500
            }
            executor.submit { serve() }
        }
        private fun serve() {
            listener.accept().use { accepted -> connections.incrementAndGet(); val socket = accepted as SSLSocket
                socket.soTimeout = 3000; socket.startHandshake(); val input = DataInputStream(socket.inputStream)
                var stream = ""
                while (true) {
                    val length = input.readInt(); require(length in 1..LinkQrProtocol.MAX_FRAME_BYTES)
                    val raw = ByteArray(length); input.readFully(raw)
                    val request = LinkQrStrictJson.parseObject(String(raw, Charsets.UTF_8)); val id = request["id"] as String
                    val params = request["params"] as Map<*, *>; val operation = request["op"] as String
                    fun reply(result: Map<String, Any?>) = LinkQrFrameCodec.write(socket.outputStream,
                        LinkQrJsonWriter.encode(mapOf("v" to 1, "id" to id, "ok" to true, "result" to result)).toByteArray())
                    when (operation) {
                        "herdr.control.start" -> { operations.add("open"); stream = "11111111-2222-4333-8444-555555555555"
                            observed.add("127.0.0.1:$port:${(params["cols"] as LinkQrStrictJson.NumberToken).raw}x${(params["rows"] as LinkQrStrictJson.NumberToken).raw}")
                            val record = nativeFrame(); reply(mapOf("stream" to stream, "record" to record)) }
                        "herdr.control.step" if params["action"] == "confirm" -> { operations.add("confirm")
                            observed.add("${params["sequence"]}:${params["sha256"]}"); reply(mapOf("stream" to stream, "state" to "frame_confirmed")) }
                        "herdr.control.step" if params["action"] == "input" -> { operations.add("input")
                            observed.add("1:" + String(LinkQrStandardBase64.decode(params["bytes"] as String), Charsets.UTF_8))
                            reply(mapOf("stream" to stream, "state" to "awaiting_receipt", "sequence" to "1")) }
                        "herdr.control.release" -> { operations.add("release")
                            val closed = "{\"type\":\"terminal.closed\",\"status\":\"quarantined\"}".toByteArray()
                            reply(mapOf("stream" to stream, "record" to LinkQrStandardBase64.encode(closed))); return }
                        else -> error("unsupported fixture op")
                    }
                }
            }
        }
        private fun nativeFrame(): String {
            val body = "{\"bytes\":\"\",\"encoding\":\"ansi\",\"full\":true,\"height\":24,\"seq\":1,\"type\":\"terminal.frame\",\"width\":80}"
            return LinkQrStandardBase64.encode((body + "\n").toByteArray())
        }
        fun peer() = LinkQrPeerRecord("192.168.1.177", port, 65535, serverPin, companionFingerprint(clientIdentity.certificate()),
            "b".repeat(32), "Synthetic Node", setOf("herdr.read"))
        fun foreground(): LinkQrForegroundCall {
            val store = LinkQrPeerStore(Blob(), object : LinkQrSealer {
                override fun seal(plaintext: ByteArray) = plaintext.copyOf()
                override fun unseal(sealed: ByteArray) = sealed.copyOf()
            })
            val authority = LinkQrForegroundAuthority(store, companionFingerprint(clientIdentity.certificate()))
            return authority.foregroundCall(authority.enterForeground())!!
        }
        fun withCall(block: (LinkQrForegroundCall) -> Unit) = block(foreground())
        override fun close() { listener.close(); executor.shutdownNow(); assertTrue(executor.awaitTermination(4, TimeUnit.SECONDS)) }
    }
    private class Identity(server: Boolean) : LinkQrClientIdentity {
        private val key = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        private val name = X500Name(if (server) "CN=synthetic-native-server" else "CN=synthetic-native-client")
        private val leaf = JcaX509CertificateConverter().getCertificate(JcaX509v3CertificateBuilder(name,
            BigInteger.ONE, Date(System.currentTimeMillis() - 60000), Date(System.currentTimeMillis() + 300000), name, key.public)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(if (server) KeyPurposeId.id_kp_serverAuth else KeyPurposeId.id_kp_clientAuth))
            .build(JcaContentSignerBuilder("SHA256withECDSA").build(key.private)))
        override fun certificate(): X509Certificate = leaf
        override fun keyManagers(): Array<KeyManager> {
            val password = "synthetic-native".toCharArray(); val store = KeyStore.getInstance("PKCS12")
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
    private fun target() = LinkQrHerdrAgent("b".repeat(32), "a".repeat(32), "session", "Synthetic Agent", "idle",
        false, "owner", 1, emptyList())
    private companion object {
        const val UUID_ZERO = "00000000-0000-4000-8000-000000000000"
        fun companionFingerprint(certificate: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }
    }
}
