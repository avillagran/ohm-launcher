package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.inputmethod.EditorInfo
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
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
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

private fun frameRaw(sequence: Int, full: Boolean): ByteArray =
    ("""{"type":"terminal.frame","seq":$sequence,"encoding":"ansi","width":80,"height":24,"full":$full,"bytes":"G1syShtbSA=="}""" + "\n").toByteArray()
private fun closedRaw(): ByteArray = ("{\"type\":\"terminal.closed\",\"status\":\"quarantined\"}" + "\n").toByteArray()

/** Session adapter against scripted fakes plus one real loopback mTLS/native-record loop. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QuakeNativeControlSessionTest {
    private val directUi: (Runnable) -> Unit = { it.run() }

    private fun frame(sequence: Int = 1, full: Boolean = true): QuakeNativeTerminalRecord.Frame =
        QuakeNativeTerminalCodec.decode(frameRaw(sequence, full)) as QuakeNativeTerminalRecord.Frame

    private class FakeTransport : QuakeNativeControlTransport {
        val polls = ArrayDeque<Any>()
        var releases = 0; var closes = 0; var ready = true
        val sent = mutableListOf<ByteArray>()
        val confirmed = mutableListOf<Pair<BigInteger, String>>()
        override val streamId = "a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d"
        override val isInputReady get() = ready
        override fun sendInput(bytes: ByteArray): Boolean { if (!ready) return false; sent += bytes.copyOf(); return true }
        override fun confirmRenderedFrame(sequence: BigInteger, wireSha256: String): Boolean {
            confirmed += sequence to wireSha256; return ready
        }
        override fun poll(): QuakeNativePoll = when (val next = polls.removeFirst()) {
            is QuakeNativePoll -> next
            is Throwable -> throw next
            else -> error("bad fixture script")
        }
        override fun release(): QuakeNativeTerminalRecord.Closed { releases++; return QuakeNativeTerminalRecord.Closed("quarantined") }
        override fun close() { closes++; ready = false }
    }

    private class ViewFixture(activity: Activity) {
        val view = QuakeRemoteTerminalView(activity)
        init {
            activity.setContentView(view)
            val root = ReflectionHelpers.callInstanceMethod<Any>(activity.window.decorView, "getViewRootImpl")
            ReflectionHelpers.callInstanceMethod<Void>(root, "handleAppVisibility", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
            view.layout(0, 0, 800, 600)
        }
        fun draw() = view.draw(Canvas(Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)))
        fun type(text: String) = view.onCreateInputConnection(EditorInfo()).commitText(text, 1)
    }

    private fun withView(block: (ViewFixture) -> Unit) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try { block(ViewFixture(activity)) } finally { activity.finish() }
    }

    @Test fun sourceClosedEndsSessionWithoutReleaseOrReplay() = withView { fixture ->
        val transport = FakeTransport()
        transport.polls += QuakeNativePoll.Idle
        transport.polls += QuakeNativePoll.Record(frameRaw(2, false))
        transport.polls += QuakeNativePoll.Record(closedRaw())
        val ended = mutableListOf<QuakeNativeControlSession.EndReason>()
        val session = QuakeNativeControlSession(transport, fixture.view, directUi) { ended += it }
        assertFalse(fixture.type("before begin"))
        assertTrue(session.begin(frame()))
        assertFalse("Draw confirmation is required before input", fixture.type("too early"))
        assertTrue(transport.sent.isEmpty())
        fixture.draw()
        assertEquals(listOf(BigInteger.ONE to frame().wireSha256), transport.confirmed)
        assertTrue(fixture.type("hola λ"))
        assertEquals(1, transport.sent.size)
        assertTrue(session.pollOnce())
        assertTrue(session.pollOnce())
        assertFalse(session.pollOnce())
        assertTrue(session.isEnded)
        assertEquals(listOf(QuakeNativeControlSession.EndReason.SOURCE_CLOSED), ended)
        assertEquals("Source quarantine must not be released again", 0, transport.releases)
        assertEquals(1, transport.closes)
        session.close()
        assertEquals(0, transport.releases)
        assertEquals(1, transport.closes)
        assertFalse(fixture.type("after close"))
    }

    @Test fun pollFailureEndsWithoutReplayAndNormalCloseReleasesExactlyOnce() = withView { fixture ->
        val transport = FakeTransport()
        transport.polls += IllegalStateException("synthetic transport failure")
        val ended = mutableListOf<QuakeNativeControlSession.EndReason>()
        val session = QuakeNativeControlSession(transport, fixture.view, directUi) { ended += it }
        assertTrue(session.begin(frame()))
        fixture.draw()
        assertTrue(fixture.type("first"))
        assertFalse(session.pollOnce())
        assertTrue(session.isEnded)
        assertEquals(listOf(QuakeNativeControlSession.EndReason.TRANSPORT_FAILED), ended)
        assertEquals(0, transport.releases)
        assertEquals(1, transport.closes)
        assertEquals(1, transport.sent.size)
        session.close()
        assertEquals(0, transport.releases)
        assertFalse(fixture.type("no replay"))

        val second = FakeTransport()
        val secondEnd = mutableListOf<QuakeNativeControlSession.EndReason>()
        val closing = QuakeNativeControlSession(second, fixture.view, directUi) { secondEnd += it }
        assertTrue(closing.begin(frame()))
        fixture.draw()
        closing.close()
        assertTrue(closing.isEnded)
        assertEquals(listOf(QuakeNativeControlSession.EndReason.RELEASED), secondEnd)
        assertEquals(1, second.releases)
        assertEquals(1, second.closes)
    }

    @Test fun refusedFirstFrameEndsWithoutRelease() = withView { fixture ->
        val transport = FakeTransport()
        fixture.view.closeInput()
        val ended = mutableListOf<QuakeNativeControlSession.EndReason>()
        val session = QuakeNativeControlSession(transport, fixture.view, directUi) { ended += it }
        // A non-full first frame can never establish the authoritative viewport.
        assertFalse(session.begin(frame(1, false)))
        assertTrue(session.isEnded)
        assertEquals(listOf(QuakeNativeControlSession.EndReason.TRANSPORT_FAILED), ended)
        assertEquals(0, transport.releases)
    }

    @Test fun actualTlsLoopConfirmsDigestDeliversInputAndEndsOnSourceClose() {
        TlsFixture().use { server ->
            withView { fixture ->
                val (client, first) = QuakeNativeControlClient.openForLoopbackTests(
                    server.clientIdentity, "127.0.0.1", server.port, server.serverPin, server.foreground(),
                    3000, target(), 80, 24)
                val ended = mutableListOf<QuakeNativeControlSession.EndReason>()
                val session = QuakeNativeControlSession(client, fixture.view, directUi) { ended += it }
                assertTrue(session.begin(first))
                fixture.draw()
                assertTrue(fixture.type("exact-λ😀\r"))
                assertTrue(session.pollOnce())
                assertTrue(session.pollOnce())
                assertFalse(session.pollOnce())
                assertTrue(session.isEnded)
                assertEquals(listOf(QuakeNativeControlSession.EndReason.SOURCE_CLOSED), ended)
                session.close()
                assertEquals(
                    listOf("open", "confirm:${first.sequence}:${first.wireSha256}", "input:exact-λ😀\r", "poll", "poll", "poll"),
                    server.operations.toList()
                )
                assertFalse("Source-closed session never releases", server.operations.any { it == "release" })
                assertFalse(fixture.type("after source close"))
                client.close()
            }
        }
    }

    private fun target() = LinkQrHerdrAgent("b".repeat(32), "a".repeat(32), "session", "Synthetic Agent", "idle",
        false, "owner", 1, emptyList())

    private class TlsFixture : AutoCloseable {
        val clientIdentity = Identity(false)
        private val serverIdentity = Identity(true)
        val serverPin = Companion.fingerprint(serverIdentity.certificate())
        val operations = java.util.Collections.synchronizedList(mutableListOf<String>())
        private val listener: SSLServerSocket
        private val executor = Executors.newSingleThreadExecutor()
        private var stream = ""
        val port: Int get() = listener.localPort
        init {
            val trust = object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = error("unused")
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                    require(chain.isNotEmpty() && Companion.fingerprint(chain[0]) == Companion.fingerprint(clientIdentity.certificate()))
                }
            }
            val context = SSLContext.getInstance("TLS").apply { init(serverIdentity.keyManagers(), arrayOf(trust), null) }
            listener = (context.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0)); needClientAuth = true; soTimeout = 3500
            }
            executor.submit { serve() }
        }
        private fun serve() {
            listener.accept().use { accepted ->
                val socket = accepted as SSLSocket
                socket.soTimeout = 3000; socket.startHandshake()
                val input = DataInputStream(socket.inputStream)
                var polls = 0
                while (true) {
                    val length = input.readInt(); require(length in 1..LinkQrProtocol.MAX_FRAME_BYTES)
                    val raw = ByteArray(length); input.readFully(raw)
                    val request = LinkQrStrictJson.parseObject(String(raw, Charsets.UTF_8)); val id = request["id"] as String
                    val params = request["params"] as Map<*, *>; val operation = request["op"] as String
                    fun reply(result: Map<String, Any?>) = LinkQrFrameCodec.write(socket.outputStream,
                        LinkQrJsonWriter.encode(mapOf("v" to 1, "id" to id, "ok" to true, "result" to result)).toByteArray())
                    when (operation) {
                        "herdr.control.start" -> {
                            stream = "a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d"
                            operations += "open"
                            reply(mapOf("stream" to stream, "record" to LinkQrStandardBase64.encode(frameRaw(1, true))))
                        }
                        "herdr.control.step" if params["action"] == "confirm" -> {
                            operations += "confirm:${params["sequence"]}:${params["sha256"]}"
                            reply(mapOf("stream" to stream, "state" to "frame_confirmed"))
                        }
                        "herdr.control.step" if params["action"] == "input" -> {
                            operations += "input:" + String(LinkQrStandardBase64.decode(params["bytes"] as String), Charsets.UTF_8)
                            reply(mapOf("stream" to stream, "state" to "awaiting_receipt", "sequence" to "1"))
                        }
                        "herdr.control.step" if params["action"] == "poll" -> {
                            operations += "poll"; polls++
                            when (polls) {
                                1 -> reply(mapOf("stream" to stream, "record" to null, "state" to "idle"))
                                2 -> reply(mapOf("stream" to stream, "record" to LinkQrStandardBase64.encode(frameRaw(2, false))))
                                else -> reply(mapOf("stream" to stream, "record" to LinkQrStandardBase64.encode(closedRaw())))
                            }
                        }
                        "herdr.control.release" -> {
                            operations += "release"
                            reply(mapOf("stream" to stream, "record" to LinkQrStandardBase64.encode(closedRaw()))); return
                        }
                        else -> error("unsupported fixture op: $operation")
                    }
                }
            }
        }
        fun foreground(): LinkQrForegroundCall {
            val store = LinkQrPeerStore(Blob(), object : LinkQrSealer {
                override fun seal(plaintext: ByteArray) = plaintext.copyOf()
                override fun unseal(sealed: ByteArray) = sealed.copyOf()
            })
            val authority = LinkQrForegroundAuthority(store, Companion.fingerprint(clientIdentity.certificate()))
            return authority.foregroundCall(authority.enterForeground())!!
        }
        override fun close() { listener.close(); executor.shutdownNow(); assertTrue(executor.awaitTermination(4, TimeUnit.SECONDS)) }
    }

    private class Identity(server: Boolean) : LinkQrClientIdentity {
        private val key = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        private val name = X500Name(if (server) "CN=synthetic-session-server" else "CN=synthetic-session-client")
        private val leaf = JcaX509CertificateConverter().getCertificate(JcaX509v3CertificateBuilder(name,
            BigInteger.ONE, Date(System.currentTimeMillis() - 60000), Date(System.currentTimeMillis() + 300000), name, key.public)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(if (server) KeyPurposeId.id_kp_serverAuth else KeyPurposeId.id_kp_clientAuth))
            .build(JcaContentSignerBuilder("SHA256withECDSA").build(key.private)))
        override fun certificate(): X509Certificate = leaf
        override fun keyManagers(): Array<KeyManager> {
            val password = "synthetic-session".toCharArray(); val store = KeyStore.getInstance("PKCS12")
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
