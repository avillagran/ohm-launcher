package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class HerdrIntentTest {
    private val peer=HerdrPeer("fixture-pc","f".repeat(64))
    private val agent=HerdrAgent("a".repeat(32),"b".repeat(32),"source-1","Fixture","idle",false,true,"c".repeat(64),1)
    private val instance=HerdrInstance(agent.instance,"Fixture","#123456",true,false,false,listOf(agent))
    private fun ready(journal: HerdrJournal, transport: Any, next: HerdrAgent=agent): HerdrStore = HerdrStore(journal) { 1 }.also {
        it.attach(peer,transport,"Fixture PC");it.apply(peer,transport,HerdrEvent.State(true,true))
        it.apply(peer,transport,HerdrEvent.Catalog(listOf(instance.copy(agents=listOf(next)))))
    }
    @Test fun privateDraftAndStableIDSurviveRecreationThenAnUncertainAttemptNeverResends() {
        val directory=Files.createTempDirectory("herdr-intent-").toFile()
        try {
            val file=directory.resolve("journal.json");val journal=HerdrJournalFile(file, JvmHerdrJournalIo())
            val firstTransport=Any();val first=ready(journal,firstTransport)
            val draft=first.saveDraft(peer,firstTransport,agent,"synthetic\n  ")
            first.disconnect(peer,firstTransport)
            val nextTransport=Any();val reopened=ready(HerdrJournalFile(file, JvmHerdrJournalIo()),nextTransport)
            assertEquals(draft,reopened.draft(peer,agent))
            assertEquals(draft.id,reopened.saveDraft(peer,nextTransport,agent,draft.draft).id)
            reopened.record(peer,nextTransport,agent,draft.id)
            assertTrue(reopened.canSendRecorded(peer,nextTransport,agent,draft.id))
            assertTrue(reopened.claimFirstWrite(peer,nextTransport,agent,draft.id))
            assertFalse(reopened.claimFirstWrite(peer,nextTransport,agent,draft.id))
            assertFalse(file.readText().contains("synthetic"))
            val recreatedTransport=Any()
            val recreated=ready(HerdrJournalFile(file, JvmHerdrJournalIo()),recreatedTransport)
            assertEquals(draft.id,recreated.views().single().deliveries.single().id)
            assertEquals("unconfirmed",recreated.views().single().deliveries.single().status)
            assertFalse(recreated.canReply(peer,Any(),agent))
            assertNull(recreated.draft(peer,agent))
            assertFalse(recreated.claimFirstWrite(peer,recreatedTransport,agent,draft.id))
        } finally { directory.deleteTreeNoFollow() }
    }
    @Test fun changedOwnerOrSourceClearsDraftButRetainsOriginalAttemptForInspection() {
        val directory=Files.createTempDirectory("herdr-intent-owner-").toFile()
        try {
            val journal=HerdrJournalFile(directory.resolve("journal.json"), JvmHerdrJournalIo());val transport=Any();val store=ready(journal,transport)
            val old=store.saveDraft(peer,transport,agent,"synthetic")
            val changed=agent.copy(ownerRef="d".repeat(64))
            store.apply(peer,transport,HerdrEvent.Catalog(listOf(instance.copy(agents=listOf(changed)))))
            assertNull(store.draft(peer,agent));assertTrue(store.views().single().deliveries.isEmpty())
            assertThrows(IllegalStateException::class.java) { store.record(peer,transport,agent,old.id) }
            val draft=store.saveDraft(peer,transport,changed,"new human intent");store.record(peer,transport,changed,draft.id)
            store.disconnect(peer,transport);val next=Any();store.attach(peer,next,"Fixture")
            store.apply(peer,next,HerdrEvent.State(true,true))
            store.apply(peer,next,HerdrEvent.Catalog(listOf(instance.copy(agents=listOf(changed.copy(session="source-2"))))))
            assertFalse(store.canSendRecorded(peer,next,changed,draft.id))
            assertEquals(draft.id,store.views().single().deliveries.single().id)
        } finally { directory.deleteTreeNoFollow() }
    }
    @Test fun ackCannotResolveAndReceiptMustBindTheSavedSessionAndOwner() {
        val directory=Files.createTempDirectory("herdr-intent-receipt-").toFile()
        try {
            val transport=Any();val store=ready(HerdrJournalFile(directory.resolve("journal.json"), JvmHerdrJournalIo()),transport)
            val row=store.saveDraft(peer,transport,agent,"synthetic");store.record(peer,transport,agent,row.id)
            store.apply(peer,transport,HerdrEvent.Sent("link:"+agent.key,null))
            for(receipt in listOf(HerdrReceipt(row.id,agent.key,"settled","old",agent.ownerRef),HerdrReceipt(row.id,agent.key,"settled",agent.session,"0".repeat(64))))
                store.apply(peer,transport,HerdrEvent.Detail(agent,listOf(receipt)))
            assertEquals("unconfirmed",store.views().single().deliveries.single().status)
            store.apply(peer,transport,HerdrEvent.Detail(agent,listOf(HerdrReceipt(row.id,agent.key,"settled",agent.session,agent.ownerRef))))
            assertEquals("settled",store.views().single().deliveries.single().status)
            assertTrue(store.canReply(peer,transport,agent))
        } finally { directory.deleteTreeNoFollow() }
    }
    @Test fun blockedFetchFromPreviousHttpGenerationCannotApplyTheme() {
        val link=OmarchyHttpLink();val old=link.begin(OmarchyPeer("192.0.2.1",8753,"old","synthetic_token_1"))
        link.finish(old,OmarchyHttpResult.CONNECTED)
        val next=link.begin(OmarchyPeer("192.0.2.2",8753,"new","synthetic_token_2"));link.finish(next,OmarchyHttpResult.CONNECTED)
        var applied=false;assertFalse(link.applyCurrent(old) { applied=true });assertFalse(applied)
        assertTrue(link.applyCurrent(next) { applied=true });assertTrue(applied)
        link.clear();assertFalse(link.applyCurrent(next) { fail("closed generation applied") })
    }
}
