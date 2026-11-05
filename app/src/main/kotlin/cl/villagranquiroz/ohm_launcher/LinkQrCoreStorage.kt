package cl.villagranquiroz.ohm_launcher

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyStore
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal enum class LinkQrCommitOutcome { COMMITTED, STALE, NOT_COMMITTED, INDETERMINATE }
internal interface LinkQrSealer { fun seal(plaintext: ByteArray): ByteArray; fun unseal(sealed: ByteArray): ByteArray }
internal interface LinkQrAtomicBlobStorage {
    fun read(): ByteArray?
    fun writeAtomically(
        bytes: ByteArray,
        commitIfCurrent: (() -> LinkQrCommitOutcome) -> LinkQrCommitOutcome = { commit -> commit() }
    ): LinkQrCommitOutcome
    fun delete(): Boolean
    /** Serialize peer transactions across adapter instances; production adapters must be durable. */
    fun acquireExclusiveMutationLock(): AutoCloseable
    fun addQuarantineFence(token: String): Boolean
    fun removeQuarantineFence(token: String): Boolean
    fun hasQuarantineFences(): Boolean
    fun clearQuarantineFences(): Boolean
}
internal data class LinkQrPeerRecord(
    val host: String, val apiPort: Int, val bootstrapPort: Int, val serverPin: String,
    val clientPin: String, val desktopId: String, val desktopName: String, val grants: Set<String>
)

internal class LinkQrPeerStore(private val storage: LinkQrAtomicBlobStorage, private val sealer: LinkQrSealer) {
    private val writeLock = ReentrantLock()
    private val writesDrained = writeLock.newCondition()
    private var activeWrites = 0
    private var activeDeletes = 0
    private var reconciliationRequired = false
    private var reconciling = false
    private var reviewedStateKnown = false
    private var reviewedRecord: LinkQrPeerRecord? = null
    private var stateVersion = 0L

    fun load(): LinkQrPeerRecord? = storage.acquireExclusiveMutationLock().use {
        requireNotQuarantined()
        val record = readRecord()
        requireNotQuarantined()
        val matchesReviewedState = writeLock.withLock {
            if (reviewedStateKnown) reviewedRecord == record else record == null
        }
        if (!matchesReviewedState) {
            writeLock.withLock { reconciliationRequired = true; stateVersion++ }
            throw IllegalStateException("Stored secure peer requires identity review")
        }
        record
    }

    /** Read the sealed record for explicit identity review without authorizing it. */
    fun inspectForReconciliation(): LinkQrPeerRecord? = storage.acquireExclusiveMutationLock().use { immutableRecord(readRecord()) }

    /** Restore an intact committed trust record without clearing any revocation/uncertainty fence. */
    fun resumeCommitted(expected: LinkQrPeerRecord, isCurrent: () -> Boolean): Boolean {
        val stable = immutableRecord(expected)!!
        try { validate(stable) } catch (_: Exception) { return false }
        if (!isCurrent()) return false
        return try {
            storage.acquireExclusiveMutationLock().use {
                if (!isCurrent() || storage.hasQuarantineFences()) return@use false
                val version = writeLock.withLock {
                    if (reconciliationRequired || reconciling || activeWrites != 0 || activeDeletes != 0 ||
                        (reviewedStateKnown && reviewedRecord != stable)) return@use false
                    stateVersion
                }
                if (readRecord() != stable || storage.hasQuarantineFences() || !isCurrent()) return@use false
                writeLock.withLock {
                    if (!isCurrent() || stateVersion != version || reconciliationRequired || reconciling ||
                        activeWrites != 0 || activeDeletes != 0) false else {
                        reviewedRecord = stable
                        reviewedStateKnown = true
                        true
                    }
                }
            }
        } catch (_: Exception) { false }
    }

    /** Clear durable fences only after the caller confirms the exact reviewed record. */
    fun reconcile(expected: LinkQrPeerRecord?, isCurrent: () -> Boolean = { true }): Boolean {
        val stableExpected = immutableRecord(expected)
        if (stableExpected != null) try { validate(stableExpected) } catch (_: Exception) { return false }
        if (!isCurrent()) return false
        val version = writeLock.withLock {
            if (reconciling || activeWrites != 0 || activeDeletes != 0) return false
            reconciling = true
            stateVersion
        }
        try {
            if (!isCurrent()) {
                markReconciliationRequired()
                return false
            }
            return storage.acquireExclusiveMutationLock().use {
                if (!isCurrent()) {
                    retainDurableQuarantineFenceLocked()
                    markReconciliationRequired()
                    return@use false
                }
                if (readRecord() != stableExpected) {
                    retainDurableQuarantineFenceLocked()
                    markReconciliationRequired()
                    return@use false
                }
                if (!isCurrent() || !storage.clearQuarantineFences()) {
                    retainDurableQuarantineFenceLocked()
                    markReconciliationRequired()
                    return@use false
                }
                // Verify the identity again after the fallible clear; no adapter can publish around this lock.
                if (!isCurrent() || readRecord() != stableExpected || storage.hasQuarantineFences()) {
                    retainDurableQuarantineFenceLocked()
                    markReconciliationRequired()
                    return@use false
                }
                if (!isCurrent()) {
                    retainDurableQuarantineFenceLocked()
                    markReconciliationRequired()
                    return@use false
                }
                val activated = writeLock.withLock {
                    if (!reconciling || stateVersion != version || activeWrites != 0 || activeDeletes != 0) {
                        reconciliationRequired = true
                        false
                    } else {
                        reconciliationRequired = false
                        reviewedRecord = stableExpected
                        reviewedStateKnown = true
                        true
                    }
                }
                if (!activated) retainDurableQuarantineFenceLocked()
                activated
            }
        } catch (_: Exception) {
            try { storage.acquireExclusiveMutationLock().use { retainDurableQuarantineFenceLocked() } } catch (_: Exception) { }
            markReconciliationRequired()
            return false
        } finally {
            writeLock.withLock { reconciling = false }
        }
    }

    private fun requireNotQuarantined() {
        val localFence = writeLock.withLock { reconciliationRequired || reconciling }
        if (localFence) throw IllegalStateException("Secure peer requires explicit reconciliation")
        val durableFence = try { storage.hasQuarantineFences() } catch (error: Exception) {
            writeLock.withLock { reconciliationRequired = true }
            throw IllegalStateException("Secure peer requires explicit reconciliation", error)
        }
        if (durableFence) {
            writeLock.withLock { reconciliationRequired = true }
            throw IllegalStateException("Secure peer requires explicit reconciliation")
        }
    }

    private fun readRecord(): LinkQrPeerRecord? {
        val sealed = storage.read() ?: return null
        require(sealed.size in 28..8192) { "Stored secure peer is unreadable" }
        val clear = try { sealer.unseal(sealed) } catch (_: Exception) {
            sealed.fill(0); throw IllegalArgumentException("Stored secure peer is unreadable")
        }
        sealed.fill(0)
        return try { decode(clear) } catch (_: Exception) {
            throw IllegalArgumentException("Stored secure peer is unreadable")
        } finally { clear.fill(0) }
    }

    fun save(
        record: LinkQrPeerRecord,
        commitIfCurrent: (() -> LinkQrCommitOutcome) -> LinkQrCommitOutcome = { commit -> commit() }
    ): LinkQrCommitOutcome {
        if (writeLock.withLock { reconciliationRequired || reconciling || activeDeletes != 0 }) {
            return LinkQrCommitOutcome.INDETERMINATE
        }
        val stableRecord = immutableRecord(record)!!
        validate(stableRecord)
        val clear = encode(stableRecord)
        val sealed = try { sealer.seal(clear) } finally { clear.fill(0) }
        require(sealed.size in 28..8192) { "Secure peer storage failed" }

        var mutationLock: AutoCloseable? = null
        var activeWrite = false
        var writeReleased = false
        var result = LinkQrCommitOutcome.INDETERMINATE
        val fence = newFenceToken()
        try {
            mutationLock = storage.acquireExclusiveMutationLock()
            activeWrite = writeLock.withLock {
                if (reconciliationRequired || reconciling || activeDeletes != 0) false
                else { activeWrites++; true }
            }
            if (activeWrite) {
                var existing: LinkQrPeerRecord? = null
                var existingReadSucceeded = true
                try { existing = readRecord() } catch (_: Exception) {
                    existingReadSucceeded = false
                    writeLock.withLock { reconciliationRequired = true; stateVersion++ }
                }
                if (!existingReadSucceeded) {
                    result = LinkQrCommitOutcome.INDETERMINATE
                } else if (!writeLock.withLock {
                        if (reviewedStateKnown) reviewedRecord == existing else existing == null
                    }) {
                    writeLock.withLock { reconciliationRequired = true; stateVersion++ }
                    result = LinkQrCommitOutcome.NOT_COMMITTED
                } else {
                    val existingFences = try { storage.hasQuarantineFences() } catch (_: Exception) { true }
                    if (existingFences) {
                        writeLock.withLock { reconciliationRequired = true; stateVersion++ }
                    } else {
                        val persisted = try { storage.addQuarantineFence(fence) } catch (_: Exception) { false }
                        if (!persisted) {
                            writeLock.withLock { reconciliationRequired = true; stateVersion++ }
                        } else if (writeLock.withLock { reconciliationRequired || reconciling }) {
                            result = LinkQrCommitOutcome.INDETERMINATE
                        } else {
                            val outcome = try {
                                storage.writeAtomically(sealed, commitIfCurrent)
                            } catch (_: Exception) {
                                LinkQrCommitOutcome.INDETERMINATE
                            }
                            val retained = writeLock.withLock {
                                if (reconciliationRequired || reconciling || outcome == LinkQrCommitOutcome.INDETERMINATE) {
                                    if (outcome == LinkQrCommitOutcome.INDETERMINATE) {
                                        reconciliationRequired = true
                                        stateVersion++
                                    }
                                    true
                                } else {
                                    activeWrites--
                                    writeReleased = true
                                    if (activeWrites == 0) writesDrained.signalAll()
                                    false
                                }
                            }
                            if (retained) {
                                result = if (outcome == LinkQrCommitOutcome.STALE) LinkQrCommitOutcome.STALE else LinkQrCommitOutcome.INDETERMINATE
                            } else {
                                val fenceCleared = try {
                                    storage.removeQuarantineFence(fence) && !storage.hasQuarantineFences()
                                } catch (_: Exception) { false }
                                if (!fenceCleared) {
                                    writeLock.withLock { reconciliationRequired = true; stateVersion++ }
                                    result = LinkQrCommitOutcome.INDETERMINATE
                                } else {
                                    val activated = writeLock.withLock {
                                        if (reconciliationRequired || reconciling || activeDeletes != 0) false
                                        else {
                                            reviewedRecord = stableRecord
                                            reviewedStateKnown = true
                                            true
                                        }
                                    }
                                    result = if (activated) outcome else LinkQrCommitOutcome.INDETERMINATE
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            writeLock.withLock { reconciliationRequired = true; stateVersion++ }
            result = LinkQrCommitOutcome.INDETERMINATE
        } finally {
            if (activeWrite && !writeReleased) writeLock.withLock {
                activeWrites--
                if (activeWrites == 0) writesDrained.signalAll()
            }
            try { mutationLock?.close() } catch (_: Exception) {
                writeLock.withLock { reconciliationRequired = true; stateVersion++ }
                result = LinkQrCommitOutcome.INDETERMINATE
            }
            sealed.fill(0)
        }
        return result
    }

    fun quarantine() { writeLock.withLock { reconciliationRequired = true; stateVersion++ } }

    fun quarantineActiveWrites() {
        writeLock.withLock {
            if (activeWrites > 0 || reconciling) {
                reconciliationRequired = true
                stateVersion++
            }
        }
    }

    fun isReconciliationRequired(): Boolean {
        if (writeLock.withLock { reconciliationRequired || reconciling }) return true
        return try {
            storage.acquireExclusiveMutationLock().use {
                val needsReview = if (storage.hasQuarantineFences()) true else {
                    val current = readRecord()
                    writeLock.withLock {
                        if (reviewedStateKnown) reviewedRecord != current else current != null
                    }
                }
                if (needsReview) writeLock.withLock { reconciliationRequired = true; stateVersion++ }
                needsReview
            }
        } catch (_: Exception) {
            writeLock.withLock { reconciliationRequired = true }
            true
        }
    }

    fun clear(): Boolean {
        val fence = newFenceToken()
        writeLock.withLock {
            reconciliationRequired = true
            stateVersion++
            if (reconciling) return false
            activeDeletes++
        }
        var deleteReleased = false
        try {
            val mutationLock = storage.acquireExclusiveMutationLock()
            try {
                val existingFence = storage.hasQuarantineFences()
                if (!existingFence && !storage.addQuarantineFence(fence)) return false
                writeLock.withLock {
                    while (activeWrites > 0) {
                        try { writesDrained.await() } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return false
                        }
                    }
                }
                val deleted = try { storage.delete() } catch (_: Exception) { false }
                if (!deleted || !storage.clearQuarantineFences() || storage.hasQuarantineFences()) return false
                return writeLock.withLock {
                    activeDeletes--
                    deleteReleased = true
                    if (activeDeletes == 0) {
                        reconciliationRequired = false
                        reviewedRecord = null
                        reviewedStateKnown = true
                    }
                    true
                }
            } finally { mutationLock.close() }
        } catch (_: Exception) {
            writeLock.withLock { reconciliationRequired = true; stateVersion++ }
            return false
        } finally {
            if (!deleteReleased) writeLock.withLock { activeDeletes-- }
        }
    }

    private fun newFenceToken(): String = java.util.UUID.randomUUID().toString().replace("-", "")

    private fun markReconciliationRequired() {
        writeLock.withLock { reconciliationRequired = true; stateVersion++ }
    }

    private fun retainDurableQuarantineFenceLocked() {
        val hasFence = try { storage.hasQuarantineFences() } catch (_: Exception) { false }
        if (!hasFence) try { storage.addQuarantineFence(newFenceToken()) } catch (_: Exception) { false }
    }

    private fun immutableRecord(record: LinkQrPeerRecord?): LinkQrPeerRecord? = record?.copy(
        grants = java.util.Collections.unmodifiableSet(LinkedHashSet(record.grants))
    )

    private fun validate(p: LinkQrPeerRecord) {
        require(LinkQrHost.isPrivateLiteral(p.host) && p.apiPort in 1..65535 && p.bootstrapPort in 1..65535 && p.apiPort != p.bootstrapPort) { "Invalid secure peer" }
        require(HEX64.matches(p.serverPin) && HEX64.matches(p.clientPin) && HEX32.matches(p.desktopId)) { "Invalid secure peer" }
        require(LinkQrUnicode.isWellFormed(p.desktopName) && LinkQrUnicode.codePointCount(p.desktopName) in 1..80 &&
            p.desktopName.none { it.isISOControl() }) { "Invalid secure peer" }
        require(p.grants.size <= 3 && p.grants.all { it in GRANTS }) { "Invalid secure peer" }
    }
    private fun encode(p: LinkQrPeerRecord): ByteArray = ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use { out ->
        out.writeInt(MAGIC); out.writeInt(1); text(out, p.host, 64); out.writeInt(p.apiPort); out.writeInt(p.bootstrapPort)
        text(out, p.serverPin, 64); text(out, p.clientPin, 64); text(out, p.desktopId, 32); text(out, p.desktopName, 320)
        out.writeInt(p.grants.size); p.grants.sorted().forEach { text(out, it, 32) }
    } }.toByteArray().also { require(it.size <= 4096) { "Secure peer record too large" } }
    private fun decode(bytes: ByteArray): LinkQrPeerRecord {
        require(bytes.size in 1..4096) { "Invalid secure peer" }
        val input = DataInputStream(ByteArrayInputStream(bytes))
        require(input.readInt() == MAGIC && input.readInt() == 1) { "Invalid secure peer" }
        val host = text(input, 64); val api = input.readInt(); val bootstrap = input.readInt()
        val pin = text(input, 64); val client = text(input, 64); val desktop = text(input, 32); val name = text(input, 320)
        val count = input.readInt(); require(count in 0..3) { "Invalid secure peer" }
        val grants = LinkedHashSet<String>(); repeat(count) { require(grants.add(text(input, 32))) { "Invalid secure peer" } }
        require(input.available() == 0) { "Invalid secure peer" }
        return immutableRecord(LinkQrPeerRecord(host, api, bootstrap, pin, client, desktop, name, grants))!!.also(::validate)
    }
    private fun text(out: DataOutputStream, value: String, max: Int) {
        val bytes = value.toByteArray(Charsets.UTF_8); require(bytes.size <= max) { "Invalid secure peer" }; out.writeInt(bytes.size); out.write(bytes)
    }
    private fun text(input: DataInputStream, max: Int): String {
        val size = input.readInt(); require(size in 0..max && size <= input.available()) { "Invalid secure peer" }
        val bytes = ByteArray(size); input.readFully(bytes)
        return try { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() } finally { bytes.fill(0) }
    }
    companion object {
        private const val MAGIC = 0x4f4c5031
        private val HEX64 = Regex("[0-9a-f]{64}"); private val HEX32 = Regex("[0-9a-f]{32}")
        private val GRANTS = setOf("themes.read", "themes.write", "herdr.read")
    }
}

/** Non-exportable AES-GCM key; loading never creates a replacement key. */
internal class AndroidKeyStoreLinkQrSealer(private val alias: String = "ohm.link.qr.seal.v1") : LinkQrSealer {
    override fun seal(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, keyForSeal())
        val iv = cipher.iv; require(iv.size == 12) { "Secure peer encryption failed" }
        return MAGIC + iv + cipher.doFinal(plaintext)
    }
    override fun unseal(sealed: ByteArray): ByteArray {
        require(sealed.size in 28..8192 && sealed.copyOfRange(0, 4).contentEquals(MAGIC)) { "Stored secure peer is unreadable" }
        val key = (keyStore().getKey(alias, null) as? SecretKey) ?: throw IllegalStateException("Secure peer key unavailable")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed.copyOfRange(4, 16)))
        return cipher.doFinal(sealed.copyOfRange(16, sealed.size))
    }
    private fun keyForSeal(): SecretKey {
        val store = keyStore(); (store.getKey(alias, null) as? SecretKey)?.let { return it }
        require(!store.containsAlias(alias)) { "Secure peer key is invalid" }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    companion object { private val MAGIC = byteArrayOf(0x4f, 0x4c, 0x51, 0x31) }
}

internal object LinkQrHost {
    // Routing eligibility only: shared-network addresses do not establish identity or grants.
    // QR, sealed peers and the TLS client must use this same literal-only policy.
    fun isPrivateLiteral(host: String): Boolean {
        if (host.isEmpty() || host.contains('%') || host.startsWith('[') || host.endsWith(']')) return false
        if (host.contains(':')) {
            if (!host.matches(Regex("[0-9A-Fa-f:.]+"))) return false
            val address = try { java.net.InetAddress.getByName(host) } catch (_: Exception) { return false }
            return address is java.net.Inet6Address && address.address.size == 16 && (address.address[0].toInt() and 0xfe) == 0xfc
        }
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { !it.matches(Regex("0|[1-9][0-9]{0,2}")) }) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }; if (octets.any { it !in 0..255 }) return false
        return octets[0] == 10 || (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168) || (octets[0] == 100 && octets[1] in 64..127)
    }
}
