package cl.villagranquiroz.ohm_launcher

import java.io.OutputStream
import java.io.EOFException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.NoRouteToHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Test-only observers around real loopback mTLS I/O. */
internal data class LinkQrTlsIoTestHooks(
    val wrapOutput: ((OutputStream) -> OutputStream)? = null,
    val onResponseBytesRead: ((Int) -> Unit)? = null,
    val afterIoWorkerFinished: (() -> Unit)? = null
)

private class LinkQrDeadlineBudget(timeoutMillis: Int) {
    private val startedAtNanos = System.nanoTime()
    private val budgetNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis.toLong())

    fun remainingNanos(): Long = budgetNanos - (System.nanoTime() - startedAtNanos)

    fun check() {
        if (remainingNanos() <= 0) throw SocketTimeoutException("Secure Link total deadline expired")
    }

    fun remainingMillis(): Int {
        val remaining = remainingNanos()
        if (remaining <= 0) throw SocketTimeoutException("Secure Link total deadline expired")
        return ((remaining + 999_999L) / 1_000_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
    }
}

private class LinkQrTlsSocketOwner : AutoCloseable {
    private val guard = Any()
    private var closeRequested = false
    private var socket: SSLSocket? = null

    fun install(next: SSLSocket): Boolean = synchronized(guard) {
        if (closeRequested) false else {
            socket = next
            true
        }
    }

    override fun close() {
        val current = synchronized(guard) {
            closeRequested = true
            socket.also { socket = null }
        }
        current?.close()
    }
}

private class LinkQrTlsOperation(
    private val budget: LinkQrDeadlineBudget,
    private val foreground: LinkQrForegroundCall,
    private val handle: LinkQrManagedConnection<out AutoCloseable>
) {
    val result = CompletableFuture<LinkQrResponse>()
    private val cancellation = AtomicReference<Throwable?>(null)
    private val worker = AtomicReference<Thread?>(null)

    fun check() {
        cancellation.get()?.let { throw it }
        if (handle.isCloseRequested()) {
            val failure = IllegalStateException("Secure Link connection was superseded")
            cancel(failure)
            throw failure
        }
        if (!foreground.isCurrent()) {
            val failure = IllegalStateException("Foreground Link session ended")
            cancel(failure)
            throw failure
        }
        if (budget.remainingNanos() <= 0) {
            val failure = SocketTimeoutException("Secure Link total deadline expired")
            cancel(failure)
            throw failure
        }
    }

    fun complete(response: LinkQrResponse) {
        if (!handle.completeIfOpen {
                check()
                result.complete(response)
            }) {
            val failure = IllegalStateException("Secure Link connection was superseded")
            cancel(failure)
            throw failure
        }
    }

    fun beforeRead(socket: SSLSocket) {
        check()
        socket.soTimeout = budget.remainingMillis()
    }

    fun remainingMillis(): Int {
        check()
        return budget.remainingMillis()
    }

    fun setWorker(thread: Thread) {
        worker.set(thread)
        if (cancellation.get() != null) thread.interrupt()
    }

    fun clearWorker(thread: Thread) { worker.compareAndSet(thread, null) }

    fun cancel(failure: Throwable) {
        if (cancellation.compareAndSet(null, failure)) {
            result.completeExceptionally(failure)
            worker.get()?.interrupt()
            handle.close()
        }
    }
}

/** One correlated request per connection; every connection has a fresh pinned mTLS context. */
internal class LinkQrTlsClient private constructor(
    private val identity: LinkQrClientIdentity,
    private val timeoutMillis: Int,
    private val allowLoopbackForTests: Boolean,
    private val ioTestHooks: LinkQrTlsIoTestHooks?
) {
    constructor(identity: LinkQrClientIdentity, timeoutMillis: Int = 12_000) : this(identity, timeoutMillis, false, null)

    init { require(timeoutMillis in 100..30_000) { "Invalid Link deadline" } }

    /** Only idempotent reads may fail over; every route retains the same pin and deadline. */
    fun readPeer(peer: LinkQrPeerRecord, operation: String, params: Map<String, Any?>,
        foreground: LinkQrForegroundCall, addresses: List<String> = listOf(peer.host)): LinkQrResponse {
        require(operation in READ_OPERATIONS) { "Link routing is read-only" }
        require(peer.clientPin == foreground.clientPin) { "Secure Link identity changed" }
        LinkQrProtocol.validateParams(operation, params)
        val stablePeer = peer.copy(grants = LinkQrGrantScope.immutable(peer.grants))
        val routes = addresses.toList()
        require(routes.size in 1..LinkQrEndpoints.MAX_ADDRESSES && routes.all {
            LinkQrHost.isPrivateLiteral(it) || (allowLoopbackForTests && numericAddress(it).isLoopbackAddress)
        } && routes.map { numericAddress(it).address.toList() }.toSet().size == routes.size) { "Invalid Link routes" }
        val stableParams = params.toMap()
        val budget = LinkQrDeadlineBudget(timeoutMillis)
        var lastFailure: Exception? = null
        for ((index, host) in routes.withIndex()) {
            budget.check()
            check(foreground.isCurrent()) { "Foreground Link session ended" }
            try {
                val connectTimeout = minOf(1500, (budget.remainingMillis() / (routes.size - index + 1)).coerceAtLeast(1))
                val response = exchangeInternal(host, stablePeer.apiPort, stablePeer.serverPin, operation,
                    stableParams, foreground, budget, connectTimeout)
                if (response.ok && operation == "link.status") {
                    val status = LinkQrAuthenticatedStatus.fromLinkStatus(response)
                    require(status.desktopId == stablePeer.desktopId && status.desktopName == stablePeer.desktopName &&
                        status.clientPin == stablePeer.clientPin && status.grants == stablePeer.grants) { "Secure Link ownership changed" }
                }
                if (response.ok && operation == "link.endpoints") LinkQrEndpoints.parse(response, stablePeer)
                // A valid denial is authoritative. Do not probe another address to bypass it.
                return response
            } catch (failure: Exception) {
                if (failure !is ConnectException && failure !is NoRouteToHostException &&
                    failure !is SocketTimeoutException && failure !is EOFException) throw failure
                lastFailure = failure
            }
        }
        throw lastFailure ?: IllegalStateException("No Link route available")
    }

    fun refreshEndpointRoutes(foreground: LinkQrForegroundCall, peer: LinkQrPeerRecord,
        store: LinkQrEndpointStore, currentPeer: () -> LinkQrPeerRecord?,
        addresses: List<String> = store.addressesFor(peer)): Boolean {
        check(foreground.isCurrent() && currentPeer() == peer) { "Secure Link peer changed" }
        val response = readPeer(peer, "link.endpoints", emptyMap(), foreground, addresses)
        check(foreground.isCurrent() && currentPeer() == peer) { "Secure Link peer changed" }
        // Older approved servers can deny this optional operation without altering stored routes.
        if (!response.ok) return false
        check(store.update(response, peer, foreground, currentPeer) == LinkQrCommitOutcome.COMMITTED) {
            "Secure Link route persistence failed"
        }
        return true
    }

    fun exchange(
        host: String, port: Int, serverPin: String, operation: String, params: Map<String, Any?>,
        foreground: LinkQrForegroundCall
    ): LinkQrResponse = try {
        exchangeInternal(host, port, serverPin, operation, params, foreground)
    } finally { (params["secret"] as? CharArray)?.fill('\u0000') }

    private fun exchangeInternal(
        host: String, port: Int, serverPin: String, operation: String, params: Map<String, Any?>,
        foreground: LinkQrForegroundCall,
        budget: LinkQrDeadlineBudget = LinkQrDeadlineBudget(timeoutMillis),
        connectTimeoutMillis: Int? = null
    ): LinkQrResponse {
        require(port in 1..65535 && HEX64.matches(serverPin)) { "Invalid Link endpoint" }
        val address = numericAddress(host)
        require(LinkQrHost.isPrivateLiteral(host) || (allowLoopbackForTests && address.isLoopbackAddress)) { "Invalid Link endpoint" }
        val request = LinkQrProtocol.request(operation, params)
        val payload = LinkQrFrameCodec.encodeRequest(request)
        var workerOwnsPayload = false
        val socketOwner = LinkQrTlsSocketOwner()
        val handle = LinkQrManagedConnection.tryAcquire { socketOwner }
            ?: run { payload.fill(0); throw IllegalStateException("Secure Link operation capacity is full") }
        try {
            val session = LinkQrTlsOperation(budget, foreground, handle)
            var deadlineTask: ScheduledFuture<*>? = null
            var ioOwnerStarted = false
            var ioTaskSubmitted = false
            try {
                session.check()
                require(foreground.attach(handle)) { "Foreground Link session ended" }
                if (!handle.beginIo()) {
                    session.check()
                    throw IllegalStateException("Secure Link operation was cancelled before I/O")
                }
                ioOwnerStarted = true
                deadlineTask = LinkQrLifecycleDispatcher.scheduleNanos(budget.remainingNanos().coerceAtLeast(0)) {
                    session.cancel(SocketTimeoutException("Secure Link total deadline expired"))
                }
                val ioTask = Runnable {
                    val current = Thread.currentThread()
                    session.setWorker(current)
                    try {
                        session.check()
                        val localPin = fingerprint(identity.certificate())
                        session.check()
                        require(HEX64.matches(foreground.clientPin) &&
                            MessageDigest.isEqual(localPin.hexBytes(), foreground.clientPin.hexBytes())) { "Secure Link identity changed" }
                        val keyManagers = identity.keyManagers()
                        session.check()
                        val context = SSLContext.getInstance("TLS")
                        context.init(keyManagers, arrayOf(PinnedServerTrustManager(serverPin)), SecureRandom())
                        session.check()
                        val tls = context.socketFactory.createSocket() as SSLSocket
                        if (!socketOwner.install(tls)) {
                            try { tls.close() } catch (_: Exception) { }
                            session.check()
                            throw IllegalStateException("Secure Link operation was cancelled before socket setup")
                        }
                        session.check()
                        tls.connect(InetSocketAddress(address, port), minOf(connectTimeoutMillis ?: session.remainingMillis(), session.remainingMillis()))
                        session.check()
                        tls.soTimeout = session.remainingMillis()
                        tls.useClientMode = true
                        val protocols = tls.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
                        require(protocols.isNotEmpty()) { "TLS 1.2 or newer is unavailable" }
                        tls.enabledProtocols = protocols
                        tls.startHandshake()
                        session.check()
                        val output = ioTestHooks?.wrapOutput?.invoke(tls.outputStream) ?: tls.outputStream
                        LinkQrFrameCodec.write(output, payload) { session.check() }
                        session.check()
                        val response = LinkQrFrameCodec.read(
                            tls.inputStream,
                            request.id,
                            beforeRead = { session.beforeRead(tls) },
                            onBytesRead = ioTestHooks?.onResponseBytesRead
                        )
                        session.check()
                        if (response.ok) validateResult(operation, response)
                        session.check()
                        session.complete(if (response.ok) response else LinkQrResponse(response.id, false, emptyMap(), null))
                    } catch (error: Throwable) {
                        session.result.completeExceptionally(error)
                    } finally {
                        payload.fill(0)
                        try {
                            handle.finishIo()
                        } finally {
                            session.clearWorker(current)
                            try { ioTestHooks?.afterIoWorkerFinished?.invoke() } catch (_: Exception) { }
                        }
                    }
                }
                if (!LinkQrLifecycleDispatcher.executeIo(ioTask)) {
                    throw IllegalStateException("Secure Link operation capacity is full")
                }
                ioTaskSubmitted = true
                workerOwnsPayload = true
                return awaitResponse(session, budget)
            } finally {
                if (ioOwnerStarted && !ioTaskSubmitted) handle.finishIo()
                deadlineTask?.cancel(false)
                foreground.detach(handle)
                handle.close()
            }
        } finally {
            if (!workerOwnsPayload) payload.fill(0)
        }
    }

    private fun awaitResponse(session: LinkQrTlsOperation, budget: LinkQrDeadlineBudget): LinkQrResponse {
        val pollNanos = TimeUnit.MILLISECONDS.toNanos(20)
        while (true) {
            session.check()
            val waitNanos = minOf(budget.remainingNanos(), pollNanos).coerceAtLeast(1)
            try {
                val response = session.result.get(waitNanos, TimeUnit.NANOSECONDS)
                session.check()
                return response
            } catch (_: TimeoutException) {
                session.check()
            } catch (failure: ExecutionException) {
                throw failure.cause ?: failure
            } catch (interrupted: InterruptedException) {
                session.cancel(interrupted)
                Thread.currentThread().interrupt()
                throw interrupted
            }
        }
    }

    fun beginPairing(foreground: LinkQrForegroundCall, qr: LinkPairQr, phoneName: String, requestedGrants: List<String>): LinkQrPairBeginResult {
        val stableGrants = requestedGrants.toList()
        val secret = qr.consumeSecretCharsForAttempt() ?: throw IllegalStateException("Pairing QR already consumed")
        return try {
            val response = exchange(qr.host, qr.bootstrapPort, qr.serverPin, "pair.begin", mapOf(
                "ticket" to qr.ticket, "secret" to secret, "name" to phoneName, "grants" to stableGrants
            ), foreground)
            LinkQrPairBeginResult(response, stableGrants)
        } finally { secret.fill('\u0000') }
    }

    fun pairStatus(foreground: LinkQrForegroundCall, host: String, bootstrapPort: Int, pin: String, attempt: String): LinkQrResponse =
        exchange(host, bootstrapPort, pin, "pair.status", mapOf("attempt" to attempt), foreground)
    fun linkStatus(foreground: LinkQrForegroundCall, peer: LinkQrPeerRecord): LinkQrResponse {
        require(peer.clientPin == foreground.clientPin) { "Secure Link identity changed" }
        return exchange(peer.host, peer.apiPort, peer.serverPin, "link.status", emptyMap(), foreground)
    }
    fun forget(foreground: LinkQrForegroundCall, peer: LinkQrPeerRecord): LinkQrResponse {
        require(peer.clientPin == foreground.clientPin) { "Secure Link identity changed" }
        return exchange(peer.host, peer.apiPort, peer.serverPin, "link.forget", emptyMap(), foreground)
    }

    private fun numericAddress(host: String): InetAddress {
        require(host.isNotEmpty() && !host.contains('%') && !host.startsWith('[') && !host.endsWith(']')) { "Invalid Link endpoint" }
        if (host.contains(':')) {
            require(Regex("[0-9A-Fa-f:.]+").matches(host)) { "Invalid Link endpoint" }
            return InetAddress.getByName(host).also { require(it is java.net.Inet6Address) { "Invalid Link endpoint" } }
        }
        val parts = host.split('.')
        require(parts.size == 4 && parts.all { it.matches(Regex("0|[1-9][0-9]{0,2}")) && it.toInt() in 0..255 }) { "Invalid Link endpoint" }
        return InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray())
    }

    private fun validateResult(op: String, response: LinkQrResponse) {
        if (!response.ok) return
        val r = response.result
        when (op) {
            "pair.begin" -> require(r.keys == setOf("attempt", "code", "state", "expires_in") &&
                (r["attempt"] as? String)?.matches(HEX32) == true && (r["code"] as? String)?.matches(HEX8) == true &&
                r["state"] == "pending" && (r["expires_in"] as? LinkQrStrictJson.NumberToken)?.raw?.toIntOrNull() in 1..120) { "Invalid Link response" }
            "pair.status" -> require(r.keys == setOf("attempt", "code", "state", "grants", "desktop_id", "desktop_name") &&
                (r["attempt"] as? String)?.matches(HEX32) == true && (r["code"] as? String)?.matches(HEX8) == true &&
                r["state"] in setOf("pending", "approved", "rejected", "expired") && validGrants(r["grants"] as? List<*>) &&
                (r["desktop_id"] as? String)?.matches(HEX32) == true && validName(r["desktop_name"])) { "Invalid Link response" }
            "link.status" -> require(r.keys == setOf("desktop_id", "desktop_name", "grants", "client_pin") &&
                (r["desktop_id"] as? String)?.matches(HEX32) == true && validName(r["desktop_name"]) &&
                validGrants(r["grants"] as? List<*>) && (r["client_pin"] as? String)?.matches(HEX64) == true) { "Invalid Link response" }
            LinkQrT3EnvOps.OP_LIST -> require(r.keys == setOf("environments") &&
                (r["environments"] as? List<*>)?.size?.let { it <= LinkQrT3Environment.MAX_ENVIRONMENTS } == true) { "Invalid t3 environment list" }
            LinkQrT3EnvOps.OP_UPSERT -> require(r.keys == setOf("environment") &&
                (r["environment"] as? Map<*, *>)?.keys?.toSet() == setOf("id", "name", "base_url", "token")) { "Invalid t3 environment" }
            LinkQrT3EnvOps.OP_DELETE -> require(r.keys == setOf("deleted") && r["deleted"] == true) { "Invalid t3 delete" }
        }
    }

    private fun validGrants(values: List<*>?): Boolean {
        val supported = setOf("themes.read", "themes.write", "herdr.read", LinkQrT3EnvOps.GRANT)
        return values != null && values.size <= 4 && values.size == values.toSet().size && values.all { it is String && it in supported }
    }
    private fun validName(value: Any?): Boolean = (value as? String)?.let {
        LinkQrUnicode.isWellFormed(it) && LinkQrUnicode.codePointCount(it) in 1..80 && it.none { c -> c.isISOControl() }
    } == true

    private inner class PinnedServerTrustManager(pin: String) : X509TrustManager {
        private val expected = pin.hexBytes()
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            require(chain.isNotEmpty()) { "Untrusted Link server" }
            val leaf = chain[0]
            leaf.checkValidity()
            require(MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(leaf.encoded))) { "Untrusted Link server" }
            require(leaf.basicConstraints < 0) { "Untrusted Link server" }
            val eku = leaf.extendedKeyUsage
            require(eku == null || "1.3.6.1.5.5.7.3.1" in eku) { "Untrusted Link server" }
            val usage = leaf.keyUsage
            require(usage == null || usage.getOrElse(0) { false } || usage.getOrElse(2) { false } || usage.getOrElse(4) { false }) { "Untrusted Link server" }
        }
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) { throw UnsupportedOperationException("Client trust is unused") }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        private val READ_OPERATIONS = setOf("link.status", "link.endpoints", "themes.catalog", "themes.asset", "herdr.catalog", "herdr.preview", LinkQrT3EnvOps.OP_LIST)
        private val HEX64 = Regex("[0-9a-f]{64}"); private val HEX32 = Regex("[0-9a-f]{32}"); private val HEX8 = Regex("[0-9a-f]{8}")
        /** Explicit loopback-only constructor for in-memory TLS fixtures; production uses the public constructor. */
        internal fun forLoopbackTests(
            identity: LinkQrClientIdentity,
            timeoutMillis: Int = 12_000,
            ioTestHooks: LinkQrTlsIoTestHooks? = null
        ): LinkQrTlsClient = LinkQrTlsClient(identity, timeoutMillis, true, ioTestHooks)
        fun fingerprint(certificate: X509Certificate): String = MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }
        private fun String.hexBytes(): ByteArray = ByteArray(length / 2) { substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}
