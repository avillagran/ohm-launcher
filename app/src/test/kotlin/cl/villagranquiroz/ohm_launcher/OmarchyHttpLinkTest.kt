package cl.villagranquiroz.ohm_launcher

import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OmarchyHttpLinkTest {
    private val endpoint = OmarchyCallbackEndpoint("192.0.2.20", 8753)
    private val ack = """{"connected":true,"peerIp":"192.0.2.20","peerPort":8753}"""

    @Test
    fun scannedPayloadPersistsTokenBeforeAckAndRecreationRequiresItsOwnAck() {
        val directory = Files.createTempDirectory("ohm-qr-http-").toFile()
        try {
            val file = directory.resolve("settings.json")
            val native = OmarchyQrPayload.nativeUri("http://192.168.50.10:8753/pair?token=synthetic-qr&id=desk")!!
            val scanned = OmarchyPeerUri.parse(native)!!
            val store = LauncherSettingsStore(file)
            val flow = OmarchyHttpLink()
            val attempt = flow.begin(scanned)
            assertNull(flow.result)
            store.updatePeer(scanned)
            assertEquals("synthetic-qr", LauncherSettingsStore(file).read().omarchyPeer!!.token)
            withReply(200, ack) { transport, request ->
                val result = OmarchyPeerClient().notifyResult(transport.copy(token = scanned.token), endpoint.ip,
                    endpoint.port, "Synthetic phone", "synthetic-callback")
                assertTrue(flow.finish(attempt, result))
                assertEquals(OmarchyHttpResult.CONNECTED, flow.result)
                assertTrue(request.get().contains("X-Omarchy-Link-Token: synthetic-qr", ignoreCase = true))
                val body = JSONObject(request.get().substringAfter("\n\n"))
                assertEquals("synthetic-callback", body.getString("apiToken"))
            }
            val restored = LauncherSettingsStore(file).read().omarchyPeer!!
            val recreated = OmarchyHttpLink()
            val newAttempt = recreated.begin(restored)
            assertNull(recreated.result)
            assertFalse(recreated.finish(attempt, OmarchyHttpResult.CONNECTED))
            assertTrue(recreated.finish(newAttempt, OmarchyHttpResult.CONNECTED))
        } finally { directory.deleteTreeNoFollow() }
    }

    @Test
    fun registrationRequiresCanonicalConnectedAckForThisPhone() {
        for ((body, expected) in listOf(
            ack to OmarchyHttpResult.CONNECTED,
            "{}" to OmarchyHttpResult.INVALID_RESPONSE,
            "not-json" to OmarchyHttpResult.INVALID_RESPONSE,
            """{"ok":true}""" to OmarchyHttpResult.INVALID_RESPONSE,
            """{"connected":false}""" to OmarchyHttpResult.DISCONNECTED,
            """{"connected":true,"peerIp":"192.0.2.99","peerPort":8753}""" to OmarchyHttpResult.DISCONNECTED,
            """{"connected":true,"peerIp":"192.0.2.20","peerPort":"8753"}""" to OmarchyHttpResult.INVALID_RESPONSE,
        )) withReply(200, body) { peer, _ ->
            assertEquals(expected, OmarchyPeerClient().notifyResult(peer, endpoint.ip, endpoint.port, "Fixture", "synthetic-api"))
        }
    }

    @Test
    fun unauthorizedDoesNotBecomeConnectedAndRequiresNewQrRatherThanAutoRetry() {
        withReply(401, """{"error":"unauthorized"}""") { peer, _ ->
            val flow = OmarchyHttpLink()
            val attempt = flow.begin(peer)
            flow.finish(attempt, OmarchyPeerClient().notifyResult(peer, endpoint.ip, endpoint.port, "Fixture", "synthetic-api"))
            assertEquals(OmarchyHttpResult.UNAUTHORIZED, flow.result)
            assertFalse(flow.nextCheck(attempt))
            assertTrue(flow.result.message(true).contains("QR"))
            assertTrue(flow.result.message(false).contains("QR"))
        }
    }

    @Test
    fun lateAckOrProbeCannotReplaceNewQrEvenWhenHostAndIdAreEqual() {
        val flow = OmarchyHttpLink()
        val peer = OmarchyPeer("desk.local", 8753, "desk", "first")
        val old = flow.begin(peer)
        val fresh = flow.begin(peer.copy(token = "rotated"))
        assertFalse(flow.finish(old, OmarchyHttpResult.CONNECTED))
        assertNull(flow.result)
        assertTrue(flow.finish(fresh, OmarchyHttpResult.CONNECTED))
        assertFalse(flow.finish(old, OmarchyHttpResult.DISCONNECTED))
        assertEquals(OmarchyHttpResult.CONNECTED, flow.result)
        flow.clear()
        assertFalse(flow.finish(fresh, OmarchyHttpResult.CONNECTED))
    }

    @Test
    fun offlineRetryIsBoundedAndNeverDeletesPersistedPeer() {
        val flow = OmarchyHttpLink()
        val peer = OmarchyPeer("desk.local", 8753, "desk", "synthetic-token")
        val source = PeerConfigEditor.store("{}", peer)
        val attempt = flow.begin(peer)
        flow.finish(attempt, OmarchyHttpResult.UNREACHABLE)
        repeat(3) { assertTrue(flow.nextCheck(attempt)) }
        assertFalse(flow.nextCheck(attempt))
        assertEquals(peer, PeerConfigEditor.read(source))
        flow.finish(attempt, OmarchyHttpResult.CONNECTED)
        assertTrue(flow.nextCheck(attempt))
        flow.finish(attempt, OmarchyHttpResult.DISCONNECTED)
        assertTrue(flow.nextCheck(attempt))
    }

    @Test
    fun connectionRefusedAndServerFailureAreVisibleOfflineResults() {
        val server = ServerSocket(0)
        val peer = OmarchyPeer("127.0.0.1", server.localPort, "fixture")
        server.close()
        val result = OmarchyPeerClient(100, 100).notifyResult(peer, endpoint.ip, endpoint.port, "Fixture", "synthetic-api")
        assertEquals(OmarchyHttpResult.UNREACHABLE, result)
        assertTrue(result.message(true).contains("no responde"))
        withReply(503, "{}") { available, _ ->
            assertEquals(OmarchyHttpResult.UNREACHABLE, OmarchyPeerClient().probeResult(available, endpoint))
        }
    }

    @Test
    fun probeDistinguishesRevokedTokenAnotherPhoneAndExplicitDisconnect() {
        for ((code, body, expected) in listOf(
            Triple(200, ack, OmarchyHttpResult.CONNECTED),
            Triple(401, "{}", OmarchyHttpResult.UNAUTHORIZED),
            Triple(200, """{"connected":false}""", OmarchyHttpResult.DISCONNECTED),
            Triple(200, """{"connected":true,"peerIp":"192.0.2.99","peerPort":8753}""", OmarchyHttpResult.DISCONNECTED),
        )) withReply(code, body) { peer, _ ->
            assertEquals(expected, OmarchyPeerClient().probeResult(peer, endpoint))
        }
    }

    @Test
    fun callbackRequiresActualBindIpv4RouteAndNoFallbackPortOrLoopback() {
        val unknown = OmarchyPeer("unresolved.invalid", 8753, "fixture")
        assertNull(OmarchyCallbackEndpoint.resolve(unknown, false, 8753))
        assertNull(OmarchyCallbackEndpoint.resolve(unknown, true, 0))
        for (address in listOf("127.0.0.1", "0.0.0.0", "224.0.0.1", "169.254.1.2", "::1", "2001:db8::1"))
            assertNull(OmarchyCallbackEndpoint.validated(InetAddress.getByName(address), 8753))
        assertEquals(endpoint, OmarchyCallbackEndpoint.validated(InetAddress.getByName(endpoint.ip), endpoint.port))
    }

    @Test
    fun pendingAndNonRetryableFailuresNeverScheduleConnectedProbe() {
        val flow = OmarchyHttpLink()
        val attempt = flow.begin(OmarchyPeer("desk", 8753, "desk"))
        assertFalse(flow.nextCheck(attempt))
        for (result in listOf(OmarchyHttpResult.ENDPOINT_UNAVAILABLE, OmarchyHttpResult.INVALID_RESPONSE, OmarchyHttpResult.SAVE_FAILED)) {
            flow.finish(attempt, result)
            assertFalse(flow.nextCheck(attempt))
            assertNotEquals(OmarchyHttpResult.CONNECTED, flow.result)
            assertTrue(flow.result.message(true).isNotBlank())
        }
    }

    @Test
    fun clipboardNeedsAckExplicitOptInDirectAndCurrentCredential() {
        val gate = OmarchyClipboardGate()
        val owner = Any()
        gate.claim(owner)
        val peer = OmarchyPeer("desk", 8753, "desk", "synthetic-token")
        for ((ack, consent, direct) in listOf(Triple(false, true, true), Triple(true, false, true), Triple(true, true, false))) {
            gate.update(owner, peer, ack, consent, direct)
            assertNull(gate.permit)
        }
        gate.update(owner, peer.copy(token = ""), true, true, true)
        assertNull(gate.permit)
        gate.update(owner, peer, true, true, true)
        val permit = gate.permit!!
        gate.update(owner, peer.copy(token = "rotated"), false, false, true)
        assertFalse(gate.isCurrent(permit))
        assertNull(gate.permit)
    }

    @Test
    fun oldActivityAndQueuedClipboardCallbackCannotRevokeOrUseNewPermit() {
        val gate = OmarchyClipboardGate()
        val oldOwner = Any()
        val newOwner = Any()
        val peer = OmarchyPeer("desk", 8753, "desk", "synthetic-token")
        gate.claim(oldOwner)
        gate.update(oldOwner, peer, true, true, true)
        val oldPermit = gate.permit!!
        gate.claim(newOwner)
        gate.update(newOwner, peer, true, true, true)
        val newPermit = gate.permit!!
        gate.clear(oldOwner)
        assertFalse(gate.update(oldOwner, peer, true, true, true))
        assertTrue(gate.isCurrent(newPermit))
        assertFalse(gate.isCurrent(oldPermit))
        gate.clear(newOwner)
        assertNull(gate.permit)
    }

    @Test
    fun staleStyleEditorCannotUndoQrTokenRotationOrClipboardRevocation() {
        val directory = Files.createTempDirectory("ohm-peer-rotation-").toFile()
        try {
            val file = directory.resolve("settings.json")
            val store = LauncherSettingsStore(file)
            val first = OmarchyPeer("desk", 8753, "desk", "first")
            store.updatePeer(first)
            store.updateRaw { it.put("omarchyClipboardSyncEnabled", true) }
            val stale = store.read()
            val next = first.copy(token = "next")
            store.updatePeer(next)
            store.write(stale.copy(textScale = 1.1))
            val recreated = LauncherSettingsStore(file).read()
            assertEquals(next, recreated.omarchyPeer)
            assertFalse(recreated.omarchyClipboardSyncEnabled)
            assertEquals(1.1, recreated.textScale, 0.0)
        } finally { directory.deleteTreeNoFollow() }
    }

    private fun withReply(code: Int, body: String, call: (OmarchyPeer, AtomicReference<String>) -> Unit) {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 2000
            val captured = AtomicReference("")
            val failure = AtomicReference<Throwable?>()
            val thread = Thread {
                try { server.accept().use { socket ->
                    socket.soTimeout = 2000
                    val input = BufferedInputStream(socket.getInputStream())
                    val headers = mutableListOf<String>()
                    while (true) {
                        val line = buildString {
                            while (true) { val b = input.read(); if (b < 0 || b == 10) break; if (b != 13) append(b.toChar()) }
                        }
                        if (line.isEmpty()) break
                        headers.add(line)
                    }
                    val length = headers.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                    val bytes = ByteArray(length)
                    var offset = 0
                    while (offset < length) { val read = input.read(bytes, offset, length - offset); check(read > 0); offset += read }
                    captured.set(headers.joinToString("\n") + "\n\n" + bytes.toString(Charsets.UTF_8))
                    val reply = body.toByteArray(Charsets.UTF_8)
                    socket.getOutputStream().write("HTTP/1.1 $code Fixture\r\nContent-Length: ${reply.size}\r\nConnection: close\r\n\r\n".toByteArray() + reply)
                } } catch (error: Throwable) { failure.set(error) }
            }.apply { isDaemon = true; start() }
            try { call(OmarchyPeer("127.0.0.1", server.localPort, "fixture"), captured) }
            finally { thread.join(2500) }
            assertFalse("Fixture thread still running", thread.isAlive)
            failure.get()?.let { throw AssertionError("Synthetic HTTP fixture failed", it) }
        }
    }
}
