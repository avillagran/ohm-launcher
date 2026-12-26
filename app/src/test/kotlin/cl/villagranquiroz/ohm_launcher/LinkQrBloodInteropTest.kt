package cl.villagranquiroz.ohm_launcher

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.math.BigInteger
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Opt-in: the real Kotlin client against the desktop daemon, on loopback with synthetic identities.
 * Runs only inside android-sandbox with OHM_LINK_DAEMON_BIN set. State lives in the container's
 * throwaway /tmp, so nothing here deletes files. Each subclass needs its own JVM (forkEvery = 1)
 * because the TLS version is fixed process-wide. See docs/link-interop-testing.md.
 */
abstract class LinkQrBloodInteropTest(private val tls: String) {
    @Test fun versionOneQrPairsAndServesTheApi() = Daemon().use { it.pairAndUse(version = 1, singlePort = false) }

    @Test fun compactQrPairsAndServesTheApi() = Daemon().use { it.pairAndUse(version = 3, singlePort = false) }

    @Test fun compactSinglePortQrPairsAndServesTheApi() = Daemon().use { it.pairAndUse(version = 3, singlePort = true) }

    /** The PC forgets the phone; the phone must be able to drop its record and pair again. */
    @Test fun phoneForgottenByThePcCanPairAgain() = Daemon().use { daemon ->
        val phone = Phone()
        daemon.withPairedPhone(phone) { _, peer, call ->
            assertEquals(LinkQrCommitOutcome.COMMITTED, phone.peers.save(peer))
            assertEquals(true, daemon.admin(mapOf("op" to "peer.revoke", "client_pin" to phone.pin))["ok"])
            assertTrue(runCatching { phone.client.readPeer(peer, "link.status", emptyMap(), call, listOf(LOOPBACK)) }
                .let { it.isFailure || !it.getOrThrow().ok })
        }
        val authority = LinkQrForegroundAuthority(phone.peers, phone.pin)
        assertTrue(authority.forgetLocal(authority.enterForeground())!!.deletion.get(5, TimeUnit.SECONDS))
        assertNull(phone.peers.load())
        daemon.withPairedPhone(phone) { _, peer, call ->
            assertEquals(LinkQrCommitOutcome.COMMITTED, phone.peers.save(peer))
            assertTrue(phone.client.readPeer(peer, "link.status", emptyMap(), call, listOf(LOOPBACK)).ok)
        }
    }

    @Test fun themesAndLargeBackgroundArriveIntact() = Daemon().use { daemon ->
        daemon.withPairedPhone { phone, peer, call ->
            val catalog = phone.catalog(peer, call)
            assertEquals("synthetic", catalog.current)
            val theme = catalog.themes.single()
            assertEquals("#3d7bff", theme.palette.colors["accent"])
            val background = theme.background!!
            assertEquals(daemon.background.size.toLong(), background.size)
            assertArrayEquals(daemon.background, LinkQrThemesCodec.downloadAsset(phone.client, peer, background, call, listOf(LOOPBACK)))
        }
    }

    @Test fun backgroundDownloadSurvivesADaemonRestart() = Daemon().use { daemon ->
        daemon.withPairedPhone { phone, peer, call ->
            val background = phone.catalog(peer, call).themes.single().background!!
            val first = phone.client.readPeer(peer, "themes.asset",
                mapOf("sha256" to background.sha256, "offset" to 0, "length" to 65_536), call, listOf(LOOPBACK))
            assertTrue("first chunk", first.ok)
            daemon.restart()
            assertArrayEquals(daemon.background, LinkQrThemesCodec.downloadAsset(phone.client, peer, background, call, listOf(LOOPBACK)))
        }
    }

    @Test fun unenrolledCertificateOnlyReachesPairing() = Daemon().use { daemon ->
        val phone = Phone()
        val qr = daemon.newQr()
        for (port in listOf(daemon.port, daemon.api)) phone.inForeground { call ->
            val outcome = runCatching { phone.client.exchange(LOOPBACK, port, qr.pin, "link.status", emptyMap(), call) }
            assertTrue("port ${daemon.name(port)}", outcome.isFailure || !outcome.getOrThrow().ok)
        }
    }

    @Test fun wrongSecretAndWrongServerPinAreRejected() = Daemon().use { daemon ->
        val phone = Phone()
        val qr = daemon.newQr()
        phone.inForeground { call ->
            val wrong = phone.begin(call, daemon.port, qr.copy(secret = "0".repeat(64)), emptyList())
            assertFalse(wrong.ok)
            assertTrue(runCatching { phone.begin(call, daemon.port, qr.copy(pin = "0".repeat(64)), emptyList()) }.isFailure)
        }
    }

    private fun Daemon.pairAndUse(version: Int, singlePort: Boolean) {
        val apiPort = if (singlePort) port else api
        val pairPort = if (singlePort) port else pair
        val phone = Phone()
        val qr = newQr(version, singlePort)
        assertEquals("Negotiated TLS", tls, phone.negotiatedProtocol(pairPort))
        phone.inForeground { call ->
            val grants = listOf("themes.read", "t3.envs")
            val begin = phone.begin(call, pairPort, qr, grants)
            assertTrue("pair.begin", begin.ok)
            val attempt = begin.result["attempt"] as String
            val waiting = phone.client.pairStatus(call, LOOPBACK, pairPort, qr.pin, attempt)
            assertTrue("pair.status before approval", waiting.ok)
            assertEquals("pending", waiting.result["state"])
            assertEquals(true, admin(mapOf("op" to "pair.approve", "attempt" to attempt,
                "code" to begin.result["code"], "grants" to listOf("themes.read")))["ok"])
            val approved = phone.client.pairStatus(call, LOOPBACK, pairPort, qr.pin, attempt)
            assertTrue("pair.status after approval", approved.ok)
            assertEquals("approved", approved.result["state"])
            assertEquals(listOf("themes.read"), approved.result["grants"])

            val peer = LinkQrPeerRecord(QR_HOST, apiPort, pairPort, qr.pin, phone.pin,
                approved.result["desktop_id"] as String, approved.result["desktop_name"] as String, setOf("themes.read"))
            assertEquals(LinkQrCommitOutcome.COMMITTED, phone.peers.save(peer))
            val status = phone.client.readPeer(peer, "link.status", emptyMap(), call, listOf(LOOPBACK))
            assertTrue("link.status", status.ok)
            assertEquals(setOf("themes.read"), LinkQrAuthenticatedStatus.fromLinkStatus(status).grants)

            assertEquals(true, admin(mapOf("op" to "link.endpoints.configure", "addresses" to listOf(QR_HOST)))["ok"])
            val routes = LinkQrEndpointStore(Blob())
            assertTrue("link.endpoints", phone.client.refreshEndpointRoutes(call, peer, routes, { phone.peers.load() }, listOf(LOOPBACK)))
            assertEquals(listOf(QR_HOST), routes.addressesFor(peer))

            assertTrue("link.forget", phone.client.exchange(LOOPBACK, apiPort, qr.pin, "link.forget", emptyMap(), call).ok)
            val after = runCatching { phone.client.readPeer(peer, "link.status", emptyMap(), call, listOf(LOOPBACK)) }
            assertTrue("A forgotten phone must lose the API", after.isFailure || !after.getOrThrow().ok)
        }
    }

    /** Pairs through the compact QR on the shared port. */
    private fun Daemon.withPairedPhone(phone: Phone = Phone(), block: (Phone, LinkQrPeerRecord, LinkQrForegroundCall) -> Unit) {
        val qr = newQr(version = 3, singlePort = true)
        phone.inForeground { call ->
            val begin = phone.begin(call, port, qr, listOf("themes.read"))
            assertTrue("pair.begin", begin.ok)
            val attempt = begin.result["attempt"] as String
            assertEquals(true, admin(mapOf("op" to "pair.approve", "attempt" to attempt,
                "code" to begin.result["code"], "grants" to listOf("themes.read")))["ok"])
            val approved = phone.client.pairStatus(call, LOOPBACK, port, qr.pin, attempt)
            assertEquals("approved", approved.result["state"])
            block(phone, LinkQrPeerRecord(QR_HOST, port, port, qr.pin, phone.pin, approved.result["desktop_id"] as String,
                approved.result["desktop_name"] as String, setOf("themes.read")), call)
        }
    }

    private data class Qr(val pin: String, val ticket: String, val secret: String)

    private class Daemon : AutoCloseable {
        private val binary: String
        private val root: File
        private val runtime: File
        private val state: File
        private var process: Process
        var port = 0; private set
        var api = 0; private set
        var pair = 0; private set
        /** A decodable PNG of noise, so it stays large enough to need several sessions. */
        val background: ByteArray = java.io.ByteArrayOutputStream().also { out ->
            val random = java.util.Random(8420)
            val image = java.awt.image.BufferedImage(720, 720, java.awt.image.BufferedImage.TYPE_INT_RGB)
            for (y in 0 until 720) for (x in 0 until 720) image.setRGB(x, y, random.nextInt())
            check(javax.imageio.ImageIO.write(image, "png", out))
        }.toByteArray().also { check(it.size > 16 * 65_536) }

        init {
            val path = System.getenv("OHM_LINK_DAEMON_BIN")
            assumeTrue("Requires OHM_LINK_DAEMON_BIN inside android-sandbox", path != null && System.getenv("ANDROID_SANDBOX") == "1")
            binary = path!!
            root = Files.createTempDirectory(File("/tmp").toPath(), "ohm-link-interop-").toFile()
            runtime = root.resolve("runtime").apply { check(mkdir()) }
            state = root.resolve("state").apply { check(mkdir()) }
            for (dir in listOf(runtime, state)) Files.setPosixFilePermissions(dir.toPath(),
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))
            // Stand-in for qrencode: keeps the QR text, which the daemon passes only through stdin.
            root.resolve("bin").apply { check(mkdir()) }.resolve("qrencode").apply {
                writeText("#!/bin/sh\ncat > '$root/qr.tmp'\nout=\nwhile [ \$# -gt 0 ]; do [ \"\$1\" = -o ] && out=\$2; shift; done\n" +
                    "[ -z \"\$out\" ] || [ \"\$out\" = - ] || cp '$root/qr.tmp' \"\$out\"\nmv '$root/qr.tmp' '$root/qr.txt'\n")
                check(setExecutable(true))
            }
            val theme = root.resolve("omarchy/themes/synthetic").apply { check(resolve("backgrounds").mkdirs()) }
            theme.resolve("colors.toml").writeText("mode = \"dark\"\naccent = \"#3d7bff\"\nbackground = \"#0a0b0c\"\nforeground = \"#d6d4cd\"\n")
            theme.resolve("backgrounds/1-synthetic.png").writeBytes(background)
            root.resolve("home/.local/state/omarchy/current").apply { check(mkdirs()) }.resolve("theme.name").writeText("synthetic\n")
            process = serve()
        }

        /** Same state and ports, as systemd would restart it. */
        fun restart() {
            close()
            process = serve()
        }

        private fun serve(): Process {
            val process = command("serve", "--state", state.path, "--runtime", runtime.path, "--bind", LOOPBACK,
                "--port", "$port", "--api-port", "$api", "--pair-port", "$pair")
                .redirectError(ProcessBuilder.Redirect.appendTo(root.resolve("daemon.log"))).start()
            val ports = LinkQrStrictJson.parseObject(process.inputStream.bufferedReader().readLine()
                ?: error("Daemon did not start: ${root.resolve("daemon.log").readText()}"))
            fun number(key: String) = (ports[key] as LinkQrStrictJson.NumberToken).raw.toInt()
            port = number("port"); api = number("api"); pair = number("pair")
            return process
        }

        fun name(value: Int) = when (value) { port -> "single"; api -> "api"; else -> "pair" }

        fun newQr(version: Int = 1, singlePort: Boolean = false): Qr {
            val request = mutableMapOf<String, Any?>("op" to "qr.create", "host" to QR_HOST)
            if (version != 1) request["version"] = version
            if (singlePort) request["single_port"] = true
            val reply = admin(request)
            assertEquals("qr.create", true, reply["ok"])
            val text = root.resolve("qr.txt").readText().trim()
            return LinkPairQr.parse(text).use {
                assertEquals(QR_HOST, it.host)
                assertEquals(if (singlePort) port to port else api to pair, it.port to it.bootstrapPort)
                Qr(it.serverPin, it.ticket, String(it.consumeSecretCharsForAttempt()!!))
            }
        }

        fun admin(payload: Map<String, Any?>): Map<String, Any?> {
            val child = command("admin", "--runtime", runtime.path).redirectError(root.resolve("admin.log")).start()
            child.outputStream.use { it.write(LinkQrJsonWriter.encode(payload).toByteArray()) }
            val reply = child.inputStream.readBytes().toString(Charsets.UTF_8)
            assertTrue("admin timed out", child.waitFor(5, TimeUnit.SECONDS))
            assertTrue("admin ${payload["op"]} gave no reply", reply.isNotBlank())
            return LinkQrStrictJson.parseObject(reply.trim())
        }

        private fun command(vararg args: String) = ProcessBuilder(binary, *args).also {
            it.environment()["PATH"] = root.resolve("bin").path + ":/usr/bin:/bin"
            it.environment()["HOME"] = root.resolve("home").path
            it.environment()["OMARCHY_PATH"] = root.resolve("omarchy").path
        }

        override fun close() {
            process.destroy()
            if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
        }
    }

    private class Phone {
        private val identity = Identity()
        val pin = LinkQrTlsClient.fingerprint(identity.certificate())
        val client = LinkQrTlsClient.forLoopbackTests(identity, 5000)
        val peers = LinkQrPeerStore(Blob(), object : LinkQrSealer {
            override fun seal(plaintext: ByteArray) = plaintext.copyOf()
            override fun unseal(sealed: ByteArray) = sealed.copyOf()
        })

        fun inForeground(block: (LinkQrForegroundCall) -> Unit) {
            val authority = LinkQrForegroundAuthority(peers, pin)
            try { block(authority.foregroundCall(authority.enterForeground())!!) } finally { authority.leaveForeground() }
        }

        fun begin(call: LinkQrForegroundCall, port: Int, qr: Qr, grants: List<String>) =
            client.exchange(LOOPBACK, port, qr.pin, "pair.begin", mapOf("ticket" to qr.ticket,
                "secret" to qr.secret.toCharArray(), "name" to "Synthetic phone", "grants" to grants), call)

        fun catalog(peer: LinkQrPeerRecord, call: LinkQrForegroundCall): LinkQrThemeCatalog =
            LinkQrThemesCodec.parseCatalog(client.readPeer(peer, "themes.catalog", emptyMap(), call, listOf(LOOPBACK)))

        /** Separate probe: the production client does not expose the version it negotiated. */
        fun negotiatedProtocol(port: Int): String {
            val trust = object : X509TrustManager {
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = error("unused")
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val context = SSLContext.getInstance("TLS").apply { init(identity.keyManagers(), arrayOf(trust), null) }
            return (context.socketFactory.createSocket() as SSLSocket).use {
                it.connect(InetSocketAddress(LOOPBACK, port), 3000)
                it.soTimeout = 3000
                it.enabledProtocols = arrayOf("TLSv1.2", "TLSv1.3")
                it.startHandshake()
                it.session.protocol
            }
        }
    }

    private class Identity : LinkQrClientIdentity {
        private val key = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        private val name = X500Name("CN=synthetic-phone")
        private val leaf = JcaX509CertificateConverter().getCertificate(JcaX509v3CertificateBuilder(name,
            BigInteger.ONE, Date(System.currentTimeMillis() - 60_000), Date(System.currentTimeMillis() + 600_000), name, key.public)
            .build(JcaContentSignerBuilder("SHA256withECDSA").build(key.private)))
        override fun certificate(): X509Certificate = leaf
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

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val QR_HOST = "192.168.1.9"
    }
}

class LinkQrBloodInteropTls13Test : LinkQrBloodInteropTest("TLSv1.3")

class LinkQrBloodInteropTls12Test : LinkQrBloodInteropTest("TLSv1.2") {
    companion object {
        @JvmStatic @org.junit.BeforeClass fun disableTls13() {
            if (System.getenv("OHM_LINK_DAEMON_BIN") == null) return
            Security.setProperty("jdk.tls.disabledAlgorithms", Security.getProperty("jdk.tls.disabledAlgorithms") + ", TLSv1.3")
        }
    }
}
