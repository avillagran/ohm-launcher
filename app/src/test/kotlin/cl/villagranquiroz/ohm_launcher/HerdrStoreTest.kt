package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import java.nio.file.Files

class HerdrStoreTest {
    private class Journal : HerdrJournal {
        var rows = emptyList<HerdrDelivery>()
        var failed = false
        override fun load() = rows
        override fun save(rows: List<HerdrDelivery>) { check(!failed); this.rows=rows }
    }
    private val peer=HerdrPeer("fixture-desktop","f".repeat(64))
    private val transport=Any()
    private val agent=HerdrAgent("a".repeat(32),"b".repeat(32),"server","Synthetic","blocked",true,true,"c".repeat(64),2)
    private val instance=HerdrInstance(agent.instance,"Fixture","#123ABC",true,false,false,listOf(agent))
    private val id="d".repeat(32)
    private var now=0L
    private fun ready(journal: HerdrJournal=Journal()): HerdrStore {
        val store=HerdrStore(journal) { now }
        store.attach(peer,transport,"Fixture PC")
        store.apply(peer,transport,HerdrEvent.State(true,true))
        store.apply(peer,transport,HerdrEvent.Catalog(listOf(instance)))
        return store
    }
    @Test fun admissionDoesNotResolveAttentionOrClaimDelivery() {
        val store=ready(); store.record(peer,transport,agent,id)
        store.apply(peer,transport,HerdrEvent.Sent("link:"+agent.key,null))
        val view=store.views().single()
        assertTrue(view.instances.single().agents.single().attention)
        assertEquals("unconfirmed",view.deliveries.single().status)
        assertTrue(view.deliveries.single().unresolved)
    }
    @Test fun disconnectRetainsPendingAndAttentionAndFencesOldTransport() {
        val store=ready(); store.record(peer,transport,agent,id)
        store.disconnect(peer,transport)
        val view=store.views().single()
        assertFalse(view.connected); assertTrue(view.instances.single().gap)
        assertTrue(view.instances.single().agents.single().attention)
        assertFalse(store.canReply(peer,transport,agent))
        val next=Any();store.attach(peer,next,"Fixture PC")
        store.apply(peer,next,HerdrEvent.State(true,false))
        assertFalse(store.apply(peer,transport,HerdrEvent.Catalog(emptyList())))
        assertEquals(id,store.views().single().deliveries.single().id)
        assertFalse(store.canReply(peer,next,agent))
    }
    @Test fun staleCatalogCannotReenableReplyOrEraseNewStatus() {
        val store=ready()
        assertFalse(store.apply(peer,transport,HerdrEvent.Catalog(listOf(instance.copy(agents=listOf(agent.copy(seq=1)))))))
        now=HerdrStore.STALE_MILLIS
        assertFalse(store.canReply(peer,transport,agent)); assertTrue(store.views().single().instances.single().dirty)
        store.apply(peer,transport,HerdrEvent.Catalog(listOf(instance)))
        assertTrue(store.canReply(peer,transport,agent))
        assertFalse(store.apply(peer,transport,HerdrEvent.Catalog(listOf(instance.copy(agents=listOf(agent.copy(status="done",attention=false)))))))
    }
    @Test fun changedOwnerOrSessionRejectsTheCapturedReplyAndDetail() {
        val store=ready()
        val new=agent.copy(ownerRef="e".repeat(64))
        store.apply(peer,transport,HerdrEvent.Catalog(listOf(instance.copy(agents=listOf(new)))))
        assertFalse(store.canReply(peer,transport,agent))
        assertFalse(store.apply(peer,transport,HerdrEvent.Detail(agent,emptyList())))
        assertThrows(IllegalStateException::class.java) { store.record(peer,transport,agent,id) }
        assertTrue(store.canReply(peer,transport,new))
    }
    @Test fun receiptsAreMonotonicAndCannotCrossCertificateOrTarget() {
        val store=ready();store.record(peer,transport,agent,id)
        fun receipt(state: String)=HerdrEvent.Detail(agent,listOf(HerdrReceipt(id,agent.key,state,agent.session,agent.ownerRef)))
        store.apply(peer,transport,receipt("claimed"));store.apply(peer,transport,receipt("queued"))
        assertEquals("claimed",store.views().single().deliveries.single().status)
        val other=peer.copy(fingerprint="e".repeat(64)); val otherTransport=Any()
        store.attach(other,otherTransport,"Other")
        store.apply(other,otherTransport,HerdrEvent.State(true,true))
        store.apply(other,otherTransport,HerdrEvent.Catalog(listOf(instance)))
        store.apply(other,otherTransport,receipt("settled"))
        assertEquals("claimed",store.views().first { it.peer==peer }.deliveries.single().status)
        store.apply(peer,transport,receipt("settled"));store.apply(peer,transport,receipt("ambiguous"))
        assertEquals("settled",store.views().first { it.peer==peer }.deliveries.single().status)
        assertFalse(store.views().first { it.peer==peer }.deliveries.single().unresolved)
    }
    @Test fun reopenRetainsIDsWithoutRetryingAndQueriesCanResolveUnconfirmed() {
        val journal=Journal();val first=ready(journal);first.record(peer,transport,agent,id)
        first.apply(peer,transport,HerdrEvent.Detail(agent,listOf(HerdrReceipt(id,agent.key,"claimed",agent.session,agent.ownerRef))))
        val reopened=ready(journal)
        assertEquals("unconfirmed",reopened.views().single().deliveries.single().status)
        reopened.apply(peer,transport,HerdrEvent.Detail(agent,listOf(HerdrReceipt(id,agent.key,"settled",agent.session,agent.ownerRef))))
        assertFalse(reopened.views().single().deliveries.single().unresolved)
    }
    @Test fun persistenceFailurePreventsTheFirstSendAndDuplicateIDIsRejected() {
        val journal=Journal();val store=ready(journal);journal.failed=true
        assertThrows(IllegalStateException::class.java) { store.record(peer,transport,agent,id) }
        assertTrue(store.views().single().deliveries.isEmpty())
        assertFalse(store.canReply(peer,transport,agent))
        val good=ready();good.record(peer,transport,agent,id)
        assertThrows(IllegalStateException::class.java) { good.record(peer,transport,agent,id) }
    }
    @Test fun agentResolutionClearsAttentionOnlyFromANewServerObservation() {
        val store=ready(); store.record(peer,transport,agent,id)
        store.apply(peer,transport,HerdrEvent.Detail(agent,listOf(HerdrReceipt(id,agent.key,"settled",agent.session,agent.ownerRef))))
        assertTrue(store.views().single().instances.single().agents.single().attention)
        store.apply(peer,transport,HerdrEvent.Catalog(listOf(instance.copy(agents=listOf(agent.copy(seq=3,status="done",attention=false))))))
        assertFalse(store.views().single().instances.single().agents.single().attention)
    }
    @Test fun privateJournalPersistsOnlyBoundedMetadataAndRejectsCorruption() {
        val directory=Files.createTempDirectory("ohm-herdr-fixture-").toFile()
        try {
            val file=directory.resolve("pending.json");val journal=HerdrJournalFile(file, JvmHerdrJournalIo())
            val store=ready(journal);store.record(peer,transport,agent,id)
            assertEquals(id,HerdrJournalFile(file, JvmHerdrJournalIo()).load().single().id)
            assertFalse(file.readText().contains("text"));assertFalse(file.readText().contains("profile_home"))
            assertEquals(1,JSONArray(file.readText()).length())
            file.writeText("invalid")
            val corrupt=ready(HerdrJournalFile(file, JvmHerdrJournalIo()))
            assertFalse(corrupt.canReply(peer,transport,agent))
        } finally { directory.deleteTreeNoFollow() }
    }
    @Test fun ambiguousReceiptsRemainPendingUntilAnAuthoritativeReceiptResolvesThem() {
        val store=ready();store.record(peer,transport,agent,id)
        store.apply(peer,transport,HerdrEvent.Detail(agent,listOf(HerdrReceipt(id,agent.key,"ambiguous",agent.session,agent.ownerRef))))
        store.apply(peer,transport,HerdrEvent.Sent("link:"+agent.key,null))
        val pending=store.views().single().deliveries.single()
        assertEquals("ambiguous",pending.status);assertTrue(pending.unresolved)
        store.apply(peer,transport,HerdrEvent.Detail(agent,listOf(HerdrReceipt(id,agent.key,"settled",agent.session,agent.ownerRef))))
        assertEquals("settled",store.views().single().deliveries.single().status)
        assertFalse(store.views().single().deliveries.single().unresolved)
    }
    @Test fun fullJournalCannotEvictAnUnresolvedResponseToAcceptAnother() {
        val journal=Journal().apply { rows=(0 until HerdrStore.MAX_DELIVERIES).map { HerdrDelivery(peer,"%032x".format(it),"%032x".format(it),agent.instance,agent.session,agent.ownerRef,"unconfirmed") } }
        val store=ready(journal)
        assertThrows(IllegalStateException::class.java) { store.record(peer,transport,agent,"e".repeat(32)) }
        assertEquals(HerdrStore.MAX_DELIVERIES,store.views().single().deliveries.size)
        assertTrue(store.views().single().deliveries.all { it.unresolved })
    }
}
