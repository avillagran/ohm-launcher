package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock

class LinkQrResumeTest {
    private val peer = LinkQrPeerRecord("192.168.1.31", 8754, 8755, "a".repeat(64), "b".repeat(64),
        "c".repeat(32), "Approved PC", setOf("herdr.read"))
    private class FixtureSealer : LinkQrSealer {
        override fun seal(plaintext: ByteArray) = ByteArray(28) + plaintext
        override fun unseal(sealed: ByteArray) = sealed.copyOfRange(28, sealed.size)
    }
    private class Storage : LinkQrAtomicBlobStorage {
        var bytes: ByteArray? = null
        val fences = mutableSetOf<String>()
        var clearCalls = 0
        var onRead: (() -> Unit)? = null
        private val lock = ReentrantLock()
        override fun read(): ByteArray? { onRead?.invoke(); return bytes?.copyOf() }
        override fun writeAtomically(bytes: ByteArray, commitIfCurrent: (() -> LinkQrCommitOutcome) -> LinkQrCommitOutcome) =
            commitIfCurrent { this.bytes = bytes.copyOf(); LinkQrCommitOutcome.COMMITTED }
        override fun delete(): Boolean { bytes = null; return true }
        override fun acquireExclusiveMutationLock(): AutoCloseable { lock.lock(); return AutoCloseable { lock.unlock() } }
        override fun addQuarantineFence(token: String): Boolean = fences.add(token)
        override fun removeQuarantineFence(token: String): Boolean = fences.remove(token)
        override fun hasQuarantineFences() = fences.isNotEmpty()
        override fun clearQuarantineFences(): Boolean { clearCalls++; fences.clear(); return true }
    }
    private fun seed(): Storage = Storage().also {
        assertEquals(LinkQrCommitOutcome.COMMITTED, LinkQrPeerStore(it, FixtureSealer()).save(peer))
    }

    @Test fun cleanCommittedPeerResumesAfterStoreRecreation() {
        val storage = seed()
        val store = LinkQrPeerStore(storage, FixtureSealer())
        val authority = LinkQrForegroundAuthority(store, peer.clientPin)
        assertTrue(authority.resumeStoredPeer(authority.enterForeground(), peer))
        assertEquals(peer, store.load())
        assertEquals(0, storage.clearCalls)
    }

    @Test fun automaticResumeNeverClearsAnUncertainOperation() {
        val storage = seed().apply { fences.add("uncertain-operation") }
        val store = LinkQrPeerStore(storage, FixtureSealer())
        assertFalse(store.resumeCommitted(peer) { true })
        assertEquals(setOf("uncertain-operation"), storage.fences)
        assertEquals(0, storage.clearCalls)
    }

    @Test fun differentRecordAndWrongClientIdentityAreRejected() {
        val storage = seed()
        val store = LinkQrPeerStore(storage, FixtureSealer())
        assertFalse(store.resumeCommitted(peer.copy(desktopName = "Replacement")) { true })
        val authority = LinkQrForegroundAuthority(store, "d".repeat(64))
        assertFalse(authority.resumeStoredPeer(authority.enterForeground(), peer))
    }

    @Test fun externalReplacementCannotReplaceAnAlreadyActiveReviewedPeer() {
        val storage = seed()
        val first = LinkQrPeerStore(storage, FixtureSealer())
        assertTrue(first.resumeCommitted(peer) { true })
        val writer = LinkQrPeerStore(storage, FixtureSealer())
        assertTrue(writer.reconcile(peer))
        val replacement = peer.copy(desktopId = "d".repeat(32))
        assertEquals(LinkQrCommitOutcome.COMMITTED, writer.save(replacement))
        assertFalse(first.resumeCommitted(replacement) { true })
    }

    @Test fun leavingForegroundDuringReadPreventsActivation() {
        val storage = seed()
        val store = LinkQrPeerStore(storage, FixtureSealer())
        val authority = LinkQrForegroundAuthority(store, peer.clientPin)
        val lease = authority.enterForeground()
        storage.onRead = { authority.leaveForeground() }
        assertFalse(authority.resumeStoredPeer(lease, peer))
        assertEquals(0, storage.clearCalls)
    }
}
