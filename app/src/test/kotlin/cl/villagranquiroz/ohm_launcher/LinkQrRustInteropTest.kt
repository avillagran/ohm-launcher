package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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
import java.io.File
import java.math.BigInteger
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory

/** Opt-in real Kotlin client -> Rust Gateway mTLS; disposable synthetic consent, not device acceptance. */
class LinkQrRustInteropTest {
    @Test fun realRustEndpointsDenialPublicationWithdrawalAndRevocation() {
        val executable = System.getenv("OHM_RUST_INTEROP_BIN")
        assumeTrue("Requires an explicitly frozen Rust test executable", executable != null)
        val binary = File(executable!!)
        val adminBinary = File(requireNotNull(System.getenv("OHM_RUST_ADMIN_BIN")))
        assertEquals(System.getenv("OHM_RUST_INTEROP_SHA256"), digest(binary))
        assertEquals(System.getenv("OHM_RUST_ADMIN_SHA256"), digest(adminBinary))
        val root = Files.createTempDirectory(File(requireNotNull(System.getenv("TMPDIR"))).toPath(), "ohm-rust-interop-").toFile()
        val log = root.resolve("rust.log")
        var child: Process? = null
        var authority: LinkQrForegroundAuthority? = null
        try {
            val builder = ProcessBuilder(binary.absolutePath, "--ignored", "--exact",
                "interop_fixture::kotlin_endpoints_fixture", "--nocapture")
                .redirectErrorStream(true).redirectOutput(log)
            builder.environment()["OHM_INTEROP_ROOT"] = root.absolutePath
            child = builder.start() // Ownership begins before any fallible discovery/readback.
            val ready = root.resolve("ready.json")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            while (!ready.exists() && child.isAlive && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue("Rust fixture did not publish private readiness", ready.isFile)
            val fields = LinkQrStrictJson.parseObject(ready.readText())
            fun number(key: String) = (fields[key] as LinkQrStrictJson.NumberToken).raw.toInt()
            val identity = Identity()
            val peer = LinkQrPeerRecord("192.168.1.9", number("port"), number("bootstrap"),
                fields["server_pin"] as String, identity.pin(), fields["desktop_id"] as String,
                fields["desktop_name"] as String, emptySet())
            val trust = Blob()
            val peers = LinkQrPeerStore(trust, object : LinkQrSealer {
                override fun seal(plaintext: ByteArray) = plaintext.copyOf()
                override fun unseal(sealed: ByteArray) = sealed.copyOf()
            })
            authority = LinkQrForegroundAuthority(peers, identity.pin())
            val call = authority.foregroundCall(authority.enterForeground())!!
            val client = LinkQrTlsClient.forLoopbackTests(identity, 3000)
            val begin = client.exchange("127.0.0.1", peer.bootstrapPort, peer.serverPin, "pair.begin", mapOf(
                "ticket" to fields["ticket"], "secret" to (fields["secret"] as String).toCharArray(),
                "name" to "Synthetic Kotlin Interop", "grants" to emptyList<String>()), call)
            assertTrue("Real Rust pairing envelope must decode", begin.ok)
            assertEquals("pending", begin.result["state"])
            fun admin(payload: Map<String, Any?>): Map<String, Any?> {
                val process = ProcessBuilder(adminBinary.absolutePath, "admin", "--runtime", root.resolve("runtime").absolutePath)
                    .redirectError(root.resolve("admin.log")).start()
                try {
                    process.outputStream.use { it.write(LinkQrJsonWriter.encode(payload).toByteArray()) }
                    assertTrue("Admin CLI exceeded deadline", process.waitFor(3, TimeUnit.SECONDS))
                    assertEquals("Admin CLI failed", 0, process.exitValue())
                    val bytes = process.inputStream.readBytes()
                    require(bytes.size in 1..8192)
                    return LinkQrStrictJson.parseObject(bytes.toString(Charsets.UTF_8)).also { assertEquals(true, it["ok"]) }
                } finally {
                    if (process.isAlive) process.destroyForcibly()
                    assertTrue("Admin child was not reaped", process.waitFor(3, TimeUnit.SECONDS))
                }
            }
            val pending = (admin(mapOf("op" to "pair.pending"))["result"] as Map<*, *>)["pending"] as Map<*, *>
            assertEquals("Synthetic Kotlin Interop", pending["name"])
            assertEquals(identity.pin(), pending["client_pin"])
            assertEquals(begin.result["attempt"], pending["attempt"])
            assertEquals(begin.result["code"], pending["code"])
            admin(mapOf("op" to "pair.approve", "attempt" to pending["attempt"], "code" to pending["code"], "grants" to emptyList<String>()))
            val paired = client.exchange("127.0.0.1", peer.bootstrapPort, peer.serverPin, "pair.status",
                mapOf("attempt" to pending["attempt"]), call)
            assertTrue(paired.ok)
            assertEquals("approved", paired.result["state"])
            assertEquals(LinkQrCommitOutcome.COMMITTED, peers.save(peer))
            val beforeTrust = trust.read()!!.copyOf()
            val status = client.readPeer(peer, "link.status", emptyMap(), call, listOf("127.0.0.1"))
            assertEquals(peer.clientPin, LinkQrAuthenticatedStatus.fromLinkStatus(status).clientPin)
            val routes = Blob()
            val routeStore = LinkQrEndpointStore(routes)
            val denied = client.readPeer(peer, "link.endpoints", emptyMap(), call, listOf("127.0.0.1"))
            assertFalse(denied.ok)
            // The production client validates the safe wire code, then hides denial details.
            assertNull(denied.error)
            assertTrue(denied.result.isEmpty())
            assertFalse(client.refreshEndpointRoutes(call, peer, routeStore, { peers.load() }, listOf("127.0.0.1")))
            assertNull(routes.read())
            admin(mapOf("op" to "link.endpoints.configure", "addresses" to listOf("192.168.1.9", "100.64.0.2")))
            assertTrue(client.refreshEndpointRoutes(call, peer, routeStore, { peers.load() }, listOf("127.0.0.1")))
            assertEquals(listOf("192.168.1.9", "100.64.0.2"), LinkQrEndpointStore(routes).addressesFor(peer))
            admin(mapOf("op" to "link.endpoints.configure", "addresses" to emptyList<String>()))
            assertTrue(client.refreshEndpointRoutes(call, peer, routeStore, { peers.load() }, listOf("127.0.0.1")))
            assertEquals(listOf(peer.host), LinkQrEndpointStore(routes).addressesFor(peer))
            assertArrayEquals("Metadata cannot modify sealed trust", beforeTrust, trust.read())
            assertEquals(peer, peers.load())
            admin(mapOf("op" to "peer.revoke", "client_pin" to peer.clientPin))
            val registry = (admin(mapOf("op" to "peer.list"))["result"] as Map<*, *>)["peers"] as List<*>
            assertTrue(registry.isEmpty())
            assertNotNull("Revoked certificate must not reach the API", runCatching {
                client.readPeer(peer, "link.status", emptyMap(), call, listOf("127.0.0.1"))
            }.exceptionOrNull())
            root.resolve("stop").writeText("stop")
            assertTrue("Rust fixture did not stop", child.waitFor(5, TimeUnit.SECONDS))
            assertEquals("Rust fixture failed", 0, child.exitValue())
        } finally {
            authority?.leaveForeground()
            child?.let {
                if (it.isAlive) it.destroyForcibly()
                check(it.waitFor(5, TimeUnit.SECONDS)) { "Rust fixture child was not reaped" }
            }
            check(root.deleteTreeNoFollow()) { "Failed to remove ephemeral identity/runtime state" }
            check(!root.exists()) { "Ephemeral fixture root remains" }
        }
        assertEquals(System.getenv("OHM_RUST_INTEROP_SHA256"), digest(binary))
        assertEquals(System.getenv("OHM_RUST_ADMIN_SHA256"), digest(adminBinary))
    }

    private fun digest(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private class Identity : LinkQrClientIdentity {
        private val key = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        private val name = X500Name("CN=synthetic-kotlin-interop")
        private val leaf = JcaX509CertificateConverter().getCertificate(JcaX509v3CertificateBuilder(name,
            BigInteger.ONE, Date(System.currentTimeMillis() - 60000), Date(System.currentTimeMillis() + 300000), name, key.public)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_clientAuth))
            .build(JcaContentSignerBuilder("SHA256withECDSA").build(key.private)))
        override fun certificate(): X509Certificate = leaf
        fun pin() = MessageDigest.getInstance("SHA-256").digest(leaf.encoded).joinToString("") { "%02x".format(it) }
        override fun keyManagers(): Array<KeyManager> {
            val password = "synthetic-fixture".toCharArray()
            val store = KeyStore.getInstance("PKCS12").apply { load(null); setKeyEntry("fixture", key.private, password, arrayOf(leaf)) }
            return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }.keyManagers
        }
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
}
