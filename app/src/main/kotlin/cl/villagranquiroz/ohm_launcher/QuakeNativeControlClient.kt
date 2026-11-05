package cl.villagranquiroz.ohm_launcher

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Transport boundary the session adapter drives; fakes implement it in tests. */
internal interface QuakeNativeControlTransport : QuakeRemoteInputChannel, AutoCloseable {
    val streamId: String
    /** Exact source record, an honest quiet poll, or a thrown failure. Never replayed. */
    fun poll(): QuakeNativePoll
    /** One release attempt; throws on refusal/uncertainty and fences this connection. */
    fun release(): QuakeNativeTerminalRecord.Closed
}

internal sealed class QuakeNativePoll {
    data class Record(val raw: ByteArray) : QuakeNativePoll()
    object Idle : QuakeNativePoll()
}

/** One pinned authenticated native control connection. It does not create, reconnect,
 * approve, restore, replay or substitute a source owner/PTY; a positive input
 * response means only admission to that exact connection's writer.
 */
internal class QuakeNativeControlClient internal constructor(
    private val socket: SSLSocket,
    private val reader: InputStream,
    private val writer: OutputStream,
    override val streamId: String
) : QuakeNativeControlTransport {
    private val guard = Any()
    private var closed = false
    private var releaseReturned = false
    private var frameConfirmed = false
    private var inputSequence = BigInteger.ZERO

    override val isInputReady: Boolean
        get() = synchronized(guard) { !closed && !releaseReturned && frameConfirmed }

    /** A false result permanently fences this exact connection; no retry uses it. */
    override fun confirmRenderedFrame(sequence: BigInteger, wireSha256: String): Boolean = synchronized(guard) {
        if (closed || releaseReturned || sequence.signum() <= 0 || sequence.bitLength() > 64 ||
            !wireSha256.matches(Regex("[0-9a-f]{64}"))) {
            invalidate(); return false
        }
        val response = exchangeLocked("herdr.control.step", mapOf("stream" to streamId, "action" to "confirm",
            "sequence" to sequence.toString(), "sha256" to wireSha256))
        val accepted = response.ok && response.result.keys == setOf("stream", "state") &&
            response.result["stream"] == streamId && response.result["state"] == "frame_confirmed"
        if (accepted) frameConfirmed = true else invalidate()
        accepted
    }

    override fun sendInput(bytes: ByteArray): Boolean = synchronized(guard) {
        if (bytes.isEmpty() || bytes.size > LinkQrControlParams.MAX_INPUT_BYTES) return false
        if (!isInputReady) {
            invalidate(); return false
        }
        val expected = inputSequence.add(BigInteger.ONE)
        val response = exchangeLocked("herdr.control.step", mapOf("stream" to streamId, "action" to "input",
            "bytes" to LinkQrStandardBase64.encode(bytes)))
        val accepted = response.ok && response.result.keys == setOf("stream", "state", "sequence") &&
            response.result["stream"] == streamId && response.result["state"] == "awaiting_receipt" &&
            (response.result["sequence"] as? String) == expected.toString()
        if (accepted) inputSequence = expected else invalidate()
        accepted
    }

    override fun poll(): QuakeNativePoll = synchronized(guard) {
        if (closed || releaseReturned) { invalidate(); throw IllegalStateException("Native terminal is closed") }
        val response = exchangeLocked("herdr.control.step", mapOf("stream" to streamId, "action" to "poll"))
        val value = response.result["record"]
        if (response.ok && response.result.keys == setOf("stream", "record", "state") &&
            response.result["stream"] == streamId && value == null && response.result["state"] == "idle") {
            return QuakeNativePoll.Idle
        }
        if (response.ok && response.result.keys == setOf("stream", "record") &&
            response.result["stream"] == streamId && value is String) {
            val raw = runCatching { LinkQrStandardBase64.decode(value, LinkQrProtocol.MAX_FRAME_BYTES) }.getOrNull()
            if (raw != null && raw.isNotEmpty()) return QuakeNativePoll.Record(raw)
        }
        invalidate(); throw IllegalStateException("Native poll failed")
    }

    override fun release(): QuakeNativeTerminalRecord.Closed = synchronized(guard) {
        if (closed || releaseReturned) throw IllegalStateException("Native terminal is closed")
        releaseReturned = true
        try {
            val response = exchangeLocked("herdr.control.release", mapOf("stream" to streamId))
            val encoded = response.result["record"] as? String
            if (!response.ok || response.result["stream"] != streamId || encoded == null) throw IllegalStateException("Native release failed")
            val record = QuakeNativeTerminalCodec.decode(LinkQrStandardBase64.decode(encoded))
            if (record !is QuakeNativeTerminalRecord.Closed) throw IllegalStateException("Invalid native close record")
            record
        } catch (failure: Throwable) {
            invalidate(); throw failure
        }
    }

    override fun close() {
        val owned = synchronized(guard) {
            if (closed) return
            closed = true
            socket
        }
        owned.close()
    }

    private fun invalidate() {
        closed = true
        frameConfirmed = false
    }

    private fun exchangeLocked(operation: String, params: Map<String, Any?>): LinkQrResponse {
        val request = LinkQrProtocol.request(operation, params)
        val payload = LinkQrFrameCodec.encodeRequest(request)
        LinkQrFrameCodec.write(writer, payload)
        payload.fill(0)
        return LinkQrFrameCodec.read(reader, request.id)
    }

    companion object {
        private val HEX64 = Regex("[0-9a-f]{64}")
        /** Production open: private-literal routes only, one deadline across them.
         * Connect-level failures fail over; a valid denial or protocol failure is
         * authoritative and never retried on another address. */
        fun open(
            identity: LinkQrClientIdentity, addresses: List<String>, port: Int, serverPin: String,
            foreground: LinkQrForegroundCall, timeoutMillis: Int = 12_000,
            target: LinkQrHerdrAgent, columns: Int, rows: Int
        ): Pair<QuakeNativeControlClient, QuakeNativeTerminalRecord.Frame> =
            openRoutes(identity, addresses, port, serverPin, foreground, timeoutMillis, target, columns, rows, false)

        internal fun openForLoopbackTests(
            identity: LinkQrClientIdentity, host: String, port: Int, serverPin: String,
            foreground: LinkQrForegroundCall, timeoutMillis: Int,
            target: LinkQrHerdrAgent, columns: Int, rows: Int
        ): Pair<QuakeNativeControlClient, QuakeNativeTerminalRecord.Frame> =
            openRoutes(identity, listOf(host), port, serverPin, foreground, timeoutMillis, target, columns, rows, true)

        internal fun openForLoopbackTests(
            identity: LinkQrClientIdentity, hosts: List<String>, port: Int, serverPin: String,
            foreground: LinkQrForegroundCall, timeoutMillis: Int,
            target: LinkQrHerdrAgent, columns: Int, rows: Int
        ): Pair<QuakeNativeControlClient, QuakeNativeTerminalRecord.Frame> =
            openRoutes(identity, hosts, port, serverPin, foreground, timeoutMillis, target, columns, rows, true)

        private fun openRoutes(
            identity: LinkQrClientIdentity, addresses: List<String>, port: Int, serverPin: String,
            foreground: LinkQrForegroundCall, timeoutMillis: Int,
            target: LinkQrHerdrAgent, columns: Int, rows: Int, allowLoopback: Boolean
        ): Pair<QuakeNativeControlClient, QuakeNativeTerminalRecord.Frame> {
            require(HEX64.matches(foreground.clientPin)) { "Secure Link identity changed" }
            require(port in 1..65535 && HEX64.matches(serverPin) && timeoutMillis in 100..30_000 &&
                columns in 2..500 && rows in 2..200) { "Invalid native Link endpoint" }
            require(addresses.size in 1..LinkQrEndpoints.MAX_ADDRESSES && addresses.all {
                LinkQrHost.isPrivateLiteral(it) ||
                    (allowLoopback && runCatching { InetAddress.getByName(it).isLoopbackAddress }.getOrDefault(false))
            } && addresses.map { InetAddress.getByName(it).address.toList() }.toSet().size == addresses.size) {
                "Invalid Link routes"
            }
            require(target.instance.matches(Regex("[0-9a-f]{32}")) && target.key.matches(Regex("[0-9a-f]{32}")) &&
                LinkQrUnicode.isWellFormed(target.session) && LinkQrUnicode.codePointCount(target.session) in 1..256 &&
                target.session.none(Char::isISOControl)) { "Invalid Herdr target" }
            val localPin = LinkQrTlsClient.fingerprint(identity.certificate())
            require(MessageDigest.isEqual(localPin.hexToBytes(), foreground.clientPin.hexToBytes())) { "Secure Link identity changed" }
            val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis.toLong())
            var lastFailure: Exception? = null
            for (address in addresses) {
                val remaining = ((deadlineNanos - System.nanoTime()) / 1_000_000L).toInt()
                if (remaining <= 0) throw SocketTimeoutException("Native Link total deadline expired")
                if (!foreground.isCurrent()) throw IllegalStateException("Foreground Link session ended")
                try {
                    return openOnAddress(identity, address, port, serverPin, foreground, remaining, target, columns, rows)
                } catch (failure: Exception) {
                    if (failure !is ConnectException && failure !is NoRouteToHostException &&
                        failure !is SocketTimeoutException && failure !is EOFException) throw failure
                    lastFailure = failure
                }
            }
            throw lastFailure ?: IllegalStateException("No Link route available")
        }

        private fun openOnAddress(
            identity: LinkQrClientIdentity, host: String, port: Int, serverPin: String,
            foreground: LinkQrForegroundCall, timeoutMillis: Int,
            target: LinkQrHerdrAgent, columns: Int, rows: Int
        ): Pair<QuakeNativeControlClient, QuakeNativeTerminalRecord.Frame> {
            val context = SSLContext.getInstance("TLS")
            context.init(identity.keyManagers(), arrayOf(object : X509TrustManager {
                private val expected = serverPin.hexToBytes()
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                    require(chain.isNotEmpty()) { "Untrusted Link server" }
                    val leaf = chain[0]; leaf.checkValidity()
                    require(MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(leaf.encoded))) { "Untrusted Link server" }
                }
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) { throw UnsupportedOperationException("Client trust is unused") }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }), SecureRandom())
            val socket = context.socketFactory.createSocket() as SSLSocket
            try {
                socket.connect(InetSocketAddress(InetAddress.getByName(host), port), timeoutMillis.coerceAtMost(1500))
                socket.soTimeout = timeoutMillis
                socket.useClientMode = true
                socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray().also { require(it.isNotEmpty()) }
                socket.startHandshake()
                require(foreground.isCurrent()) { "Foreground Link session ended" }
                val reader = socket.inputStream; val writer = socket.outputStream
                val request = LinkQrProtocol.request("herdr.control.start", mapOf("instance" to target.instance,
                    "session" to target.session, "agent" to target.key, "cols" to columns, "rows" to rows))
                val startPayload = LinkQrFrameCodec.encodeRequest(request)
                LinkQrFrameCodec.write(writer, startPayload)
                startPayload.fill(0)
                val response = LinkQrFrameCodec.read(reader, request.id)
                require(response.ok) { "Native terminal unavailable" }
                require(response.result.keys == setOf("stream", "record")) { "Invalid native terminal start" }
                val stream = response.result["stream"] as? String
                require(stream != null && LinkQrProtocol.isUuidV4(stream)) { "Invalid native terminal stream" }
                val raw = LinkQrStandardBase64.decode(
                    response.result["record"] as? String ?: throw IllegalArgumentException("Invalid native terminal frame"),
                    LinkQrProtocol.MAX_FRAME_BYTES
                )
                val frame = QuakeNativeTerminalCodec.decode(raw)
                require(frame is QuakeNativeTerminalRecord.Frame && frame.full && frame.columns == columns && frame.rows == rows) { "Invalid native terminal frame" }
                return QuakeNativeControlClient(socket, reader, writer, stream) to frame
            } catch (failure: Throwable) {
                runCatching { socket.close() }
                throw failure
            }
        }

        private fun String.hexToBytes(): ByteArray =
            ByteArray(length / 2) { substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}


