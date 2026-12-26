package cl.villagranquiroz.ohm_launcher

import java.util.concurrent.atomic.AtomicLong

internal data class LinkQrForegroundLease(val generation: Long)
internal class LinkQrPairBeginResult internal constructor(
    val response: LinkQrResponse,
    requestedGrants: Collection<String>
) {
    val requestedGrants: Set<String> = LinkQrGrantScope.immutable(requestedGrants)
}
/** The only list of Link grants; pairing, transport and storage must agree on it. */
internal object LinkQrGrantScope {
    val supported: Set<String> = immutable(listOf("themes.read", "themes.write", "herdr.read", LinkQrT3EnvOps.GRANT))
    /** Distinct and known. The bound follows from both, so there is no separate limit to update. */
    fun accepts(values: Collection<*>): Boolean = values.size == values.toSet().size && values.all { it in supported }
    fun immutable(values: Collection<String>): Set<String> =
        java.util.Collections.unmodifiableSet(LinkedHashSet(values))
}
internal data class LinkQrPairApproval(
    val attempt: String, val code: String, val state: String, val desktopId: String,
    val desktopName: String, val grants: Set<String>
)
internal data class LinkQrAuthenticatedStatus(
    val desktopId: String, val desktopName: String, val grants: Set<String>, val clientPin: String
) {
    companion object {
        fun fromLinkStatus(response: LinkQrResponse): LinkQrAuthenticatedStatus {
            require(response.ok && LinkQrProtocol.isUuidV4(response.id)) { "Invalid authenticated Link status" }
            val r = response.result
            val values = r["grants"] as? List<*>
            val id = r["desktop_id"] as? String
            val name = r["desktop_name"] as? String
            val pin = r["client_pin"] as? String
            require(r.keys == setOf("desktop_id", "desktop_name", "grants", "client_pin") &&
                id?.matches(Regex("[0-9a-f]{32}")) == true && name != null && LinkQrUnicode.isWellFormed(name) &&
                LinkQrUnicode.codePointCount(name) in 1..80 && name.none { it.isISOControl() } &&
                values != null && LinkQrGrantScope.accepts(values) &&
                pin?.matches(Regex("[0-9a-f]{64}")) == true) { "Invalid authenticated Link status" }
            return LinkQrAuthenticatedStatus(id!!, name!!, LinkQrGrantScope.immutable(values.filterIsInstance<String>()), pin!!)
        }
    }
}
internal enum class LinkQrPersistResult { PERSISTED, REJECTED, STALE, PERSIST_FAILED, INDETERMINATE }

internal class LinkQrForegroundCall internal constructor(
    private val authority: LinkQrForegroundAuthority,
    val lease: LinkQrForegroundLease,
    val clientPin: String
) {
    private val guard = Any()
    @Volatile private var cancelled = false
    private var connection: LinkQrManagedConnection<out AutoCloseable>? = null

    fun isCurrent(): Boolean = !cancelled && authority.isCurrent(lease)
    fun attach(socket: LinkQrManagedConnection<out AutoCloseable>): Boolean = synchronized(guard) {
        if (!isCurrent()) { socket.close(); false }
        else if (authority.attachConnection(lease, socket)) { connection = socket; true }
        else false
    }
    fun detach(socket: LinkQrManagedConnection<out AutoCloseable>) {
        synchronized(guard) { if (connection === socket) connection = null }
        authority.detachConnection(lease, socket)
    }

    /** Stop only this read; retain the source lease, pairing and every other call. */
    fun cancel() {
        val previous = synchronized(guard) {
            cancelled = true
            connection.also { connection = null }
        }
        previous?.close()
    }
}

/** Generation-fenced foreground authority for independent Omarchy Link sessions. */
internal class LinkQrForegroundAuthority(private val store: LinkQrPeerStore, private val expectedClientPin: String) {
    init { require(expectedClientPin.matches(Regex("[0-9a-f]{64}"))) { "Invalid local Link identity" } }
    private data class QrBinding(val host: String, val apiPort: Int, val bootstrapPort: Int, val serverPin: String, val ticket: String) {
        fun matches(qr: LinkPairQr): Boolean = host == qr.host && apiPort == qr.port && bootstrapPort == qr.bootstrapPort &&
            serverPin == qr.serverPin && ticket == qr.ticket
        companion object { fun from(qr: LinkPairQr) = QrBinding(qr.host, qr.port, qr.bootstrapPort, qr.serverPin, qr.ticket) }
    }
    private data class Challenge(
        val binding: QrBinding, val attempt: String, val code: String, val expiresAtNanos: Long,
        val requestedGrants: Set<String>,
        val approval: LinkQrPairApproval? = null
    )
    private val generation = AtomicLong(0)
    @Volatile private var foreground = false
    private val guard = Any()
    private var connection: LinkQrManagedConnection<out AutoCloseable>? = null
    private var challenge: Challenge? = null

    fun enterForeground(): LinkQrForegroundLease {
        val (lease, previous) = synchronized(guard) {
            val old = closeConnectionLocked(); challenge = null; foreground = true
            LinkQrForegroundLease(generation.incrementAndGet()) to old
        }
        store.quarantineActiveWrites()
        previous?.close()
        return lease
    }

    fun replaceForegroundSession(): LinkQrForegroundLease {
        val (lease, previous) = synchronized(guard) {
            val old = closeConnectionLocked(); challenge = null; foreground = true
            LinkQrForegroundLease(generation.incrementAndGet()) to old
        }
        store.quarantineActiveWrites()
        previous?.close()
        return lease
    }

    fun leaveForeground() {
        val previous = synchronized(guard) {
            foreground = false; generation.incrementAndGet(); challenge = null; closeConnectionLocked()
        }
        store.quarantineActiveWrites()
        previous?.close()
    }

    fun forgetLocal(lease: LinkQrForegroundLease): LinkQrForgetHandle? {
        val previous = synchronized(guard) {
            if (!foreground || generation.get() != lease.generation) return null
            foreground = false
            generation.incrementAndGet()
            challenge = null
            store.quarantine()
            closeConnectionLocked()
        }
        previous?.close()
        val deletion = java.util.concurrent.CompletableFuture<Boolean>()
        val queued = LinkQrBlockingIo.submit {
            val success = try { store.clear() } catch (_: Exception) { false }
            deletion.complete(success)
        }
        if (!queued) deletion.complete(false)
        return LinkQrForgetHandle(deletion)
    }

    /** Inspect quarantined metadata for a user review without granting a foreground call. */
    fun inspectStoredPeerForReconciliation(): LinkQrPeerRecord? = store.inspectForReconciliation()

    /** Resume only a committed record for this exact client identity and current foreground. */
    fun resumeStoredPeer(lease: LinkQrForegroundLease, expected: LinkQrPeerRecord): Boolean {
        if (!isCurrent(lease) || expected.clientPin != expectedClientPin) return false
        return store.resumeCommitted(expected) { isCurrent(lease) } && isCurrent(lease)
    }

    /** Re-enable only the exact reviewed record under the still-current foreground lease. */
    fun reconcileStoredPeer(lease: LinkQrForegroundLease, expected: LinkQrPeerRecord?): Boolean {
        if (!isCurrent(lease) || (expected != null && expected.clientPin != expectedClientPin)) return false
        val reconciled = store.reconcile(expected) { isCurrent(lease) }
        return reconciled && isCurrent(lease)
    }

    fun isCurrent(lease: LinkQrForegroundLease): Boolean = foreground && generation.get() == lease.generation

    fun foregroundCall(lease: LinkQrForegroundLease): LinkQrForegroundCall? =
        if (isCurrent(lease)) LinkQrForegroundCall(this, lease, expectedClientPin) else null

    internal fun detachConnection(lease: LinkQrForegroundLease, current: LinkQrManagedConnection<out AutoCloseable>) {
        synchronized(guard) {
            if (generation.get() == lease.generation && connection === current) connection = null
        }
    }

    fun attachConnection(lease: LinkQrForegroundLease, next: LinkQrManagedConnection<out AutoCloseable>): Boolean {
        var previous: LinkQrManagedConnection<out AutoCloseable>? = null
        val accepted = synchronized(guard) {
            if (!foreground || generation.get() != lease.generation) false else {
                previous = closeConnectionLocked()
                connection = next
                true
            }
        }
        if (!accepted) next.close() else previous?.close()
        return accepted
    }

    /** Register the result of the one explicit pair.begin made from the current QR. */
    fun recordPairBegin(lease: LinkQrForegroundLease, qr: LinkPairQr, begin: LinkQrPairBeginResult): Boolean {
        val response = begin.response
        val requestedGrants = begin.requestedGrants
        if (!isCurrent(lease) || !response.ok) return false
        val r = response.result
        val attempt = r["attempt"] as? String ?: return false
        val code = r["code"] as? String ?: return false
        val seconds = (r["expires_in"] as? LinkQrStrictJson.NumberToken)?.raw?.toIntOrNull() ?: return false
        if (!LinkQrGrantScope.accepts(requestedGrants) ||
            r.keys != setOf("attempt", "code", "state", "expires_in") || r["state"] != "pending" ||
            !attempt.matches(HEX32) || !code.matches(HEX8) || seconds !in 1..120) return false
        synchronized(guard) {
            if (!foreground || generation.get() != lease.generation || challenge != null) return false
            challenge = Challenge(QrBinding.from(qr), attempt, code, System.nanoTime() + seconds.toLong() * 1_000_000_000L,
                LinkQrGrantScope.immutable(requestedGrants))
            return true
        }
    }

    /** Accept only the status for the exact begin attempt and displayed verification code. */
    fun acceptPairStatus(lease: LinkQrForegroundLease, response: LinkQrResponse): LinkQrPairApproval? {
        if (!isCurrent(lease) || !response.ok) return null
        synchronized(guard) {
            val pending = challenge ?: return null
            if (!foreground || generation.get() != lease.generation || System.nanoTime() > pending.expiresAtNanos) {
                challenge = null; return null
            }
            val r = response.result
            if (r.keys != setOf("attempt", "code", "state", "grants", "desktop_id", "desktop_name") ||
                r["attempt"] != pending.attempt || r["code"] != pending.code) return null
            when (r["state"]) {
                "pending" -> return null
                "rejected", "expired" -> { challenge = null; return null }
                "approved" -> Unit
                else -> return null
            }
            val grantValues = r["grants"] as? List<*> ?: return null
            if (!LinkQrGrantScope.accepts(grantValues) || grantValues.any { it !in pending.requestedGrants }) return null
            val desktopId = r["desktop_id"] as? String ?: return null
            val desktopName = r["desktop_name"] as? String ?: return null
            if (!desktopId.matches(HEX32) || !LinkQrUnicode.isWellFormed(desktopName) ||
                LinkQrUnicode.codePointCount(desktopName) !in 1..80 || desktopName.any { it.isISOControl() }) return null
            val approval = LinkQrPairApproval(pending.attempt, pending.code, "approved", desktopId, desktopName,
                LinkQrGrantScope.immutable(grantValues.filterIsInstance<String>()))
            challenge = pending.copy(approval = approval)
            return approval
        }
    }

    /** Durable authorization requires approved pair.status AND a fresh authenticated link.status match. */
    fun persistVerified(
        lease: LinkQrForegroundLease,
        qr: LinkPairQr,
        approval: LinkQrPairApproval,
        status: LinkQrAuthenticatedStatus
    ): LinkQrPersistResult {
        if (!isCurrent(lease)) return LinkQrPersistResult.STALE
        val stableApproval = approval.copy(grants = LinkQrGrantScope.immutable(approval.grants))
        val stableStatus = status.copy(grants = LinkQrGrantScope.immutable(status.grants))
        val requested = synchronized(guard) {
            if (!foreground || generation.get() != lease.generation) return LinkQrPersistResult.STALE
            val pending = challenge ?: return LinkQrPersistResult.REJECTED
            if (pending.approval != stableApproval || !pending.binding.matches(qr)) return LinkQrPersistResult.REJECTED
            pending.requestedGrants
        }
        if (stableApproval.state != "approved" || !stableApproval.desktopId.matches(HEX32) ||
            !LinkQrUnicode.isWellFormed(stableApproval.desktopName) || LinkQrUnicode.codePointCount(stableApproval.desktopName) !in 1..80 ||
            stableApproval.desktopName.any { it.isISOControl() } || stableApproval.grants.any { it !in requested } ||
            stableStatus.desktopId != stableApproval.desktopId || stableStatus.desktopName != stableApproval.desktopName ||
            stableStatus.grants != stableApproval.grants || stableStatus.grants.any { it !in requested } ||
            stableStatus.clientPin != expectedClientPin) return LinkQrPersistResult.REJECTED
        val record = LinkQrPeerRecord(qr.host, qr.port, qr.bootstrapPort, qr.serverPin, stableStatus.clientPin,
            stableApproval.desktopId, stableApproval.desktopName, stableApproval.grants)
        val outcome = store.save(record) { commit ->
            val current = synchronized(guard) {
                if (!foreground || generation.get() != lease.generation ||
                    challenge?.let { it.approval == stableApproval && it.binding.matches(qr) } != true) {
                    false
                } else true
            }
            if (current) commit() else LinkQrCommitOutcome.STALE
        }
        return when (outcome) {
            LinkQrCommitOutcome.COMMITTED -> synchronized(guard) {
                if (isCurrent(lease) && challenge?.let { it.approval == stableApproval && it.binding.matches(qr) } == true) {
                    challenge = null; LinkQrPersistResult.PERSISTED
                } else {
                    // The store reports COMMITTED only after durable publication and fence cleanup.
                    // Revocation after that point does not make the confirmed record ambiguous.
                    LinkQrPersistResult.STALE
                }
            }
            LinkQrCommitOutcome.STALE -> LinkQrPersistResult.STALE
            LinkQrCommitOutcome.NOT_COMMITTED -> LinkQrPersistResult.PERSIST_FAILED
            LinkQrCommitOutcome.INDETERMINATE -> { store.quarantine(); LinkQrPersistResult.INDETERMINATE }
        }
    }

    private fun closeConnectionLocked(): LinkQrManagedConnection<out AutoCloseable>? = connection.also { connection = null }

    companion object { private val HEX32 = Regex("[0-9a-f]{32}"); private val HEX8 = Regex("[0-9a-f]{8}"); private val HEX64 = Regex("[0-9a-f]{64}") }
}
