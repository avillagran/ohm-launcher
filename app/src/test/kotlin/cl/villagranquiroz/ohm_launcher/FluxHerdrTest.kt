package cl.villagranquiroz.ohm_launcher

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FluxHerdrTest {
    private val agent = HerdrAgent("a".repeat(32),"b".repeat(32),"server-session","Fixture","blocked",true,true,"c".repeat(64),2)
    private fun raw() = JSONObject().put("key",agent.key).put("instance",agent.instance)
        .put("session",agent.session).put("title",agent.title).put("status",agent.status)
        .put("attention",true).put("can_reply",true).put("can_approve",false)
        .put("owner_ref",agent.ownerRef).put("seq",2)
    private fun output(doc: JSONObject, pane: String = "link:"+agent.key) = JSONObject()
        .put("kind","output").put("pane",pane).put("text",doc.toString()).put("truncated",false)
    private fun detail() = JSONObject().put("schema",FluxHerdr.SCHEMA).put("kind","agent")
        .put("agent",raw()).put("receipts",JSONArray())
    private fun catalog(online: Boolean = true) = JSONObject().put("schema",FluxHerdr.SCHEMA).put("kind","catalog")
        .put("instances",JSONArray().put(JSONObject().put("instance",JSONObject().put("id",agent.instance).put("name","Node").put("color","#123ABC"))
            .put("session",agent.session).put("online",online).put("dirty",false).put("gap",true).put("agents",JSONArray().put(raw()))))

    @Test fun officialStateRequiresLinkProjection() {
        val state=JSONObject().put("kind","state").put("enabled",true).put("running",true)
            .put("control",true).put("agents",JSONArray().put(JSONObject().put("pane","w1:p2")))
        assertFalse((FluxHerdr.decode(state) as HerdrEvent.State).available)
        state.put("agents",JSONArray().put(JSONObject().put("pane",FluxHerdr.CATALOG)))
        assertTrue((FluxHerdr.decode(state) as HerdrEvent.State).available)
    }
    @Test fun onlyDirectAdvertisesHerdrInBothDirections() {
        val phone="a".repeat(32)
        for (play in listOf(false,true)) {
            val body=JSONObject(FluxWire.identity(phone,"Synthetic",playStore=play,dialect=FluxDialect.FLUX)).getJSONObject("body")
            for (key in listOf("incomingCapabilities","outgoingCapabilities")) {
                val caps=body.getJSONArray(key)
                assertTrue((0 until caps.length()).any { caps.getString(it)==FluxHerdr.TYPE })
            }
        }
    }
    @Test fun terminalTextNeverCreatesActions() {
        assertNull(FluxHerdr.decode(JSONObject().put("kind","output").put("pane","w1:p2").put("text","Approve? Enter")))
        assertNull(FluxHerdr.decode(output(detail().put("agent",raw().put("can_approve",true)))))
    }
    @Test fun exactHumanReplySurvivesUpstreamPromptCleaning() {
        val text=" Human reply\n  trailing  \u202e\ud83d\ude42 "
        val wire=FluxHerdr.reply(agent,"d".repeat(32),text)
        assertFalse(wire.getBoolean("answer"))
        val encoded=wire.getString("text");assertTrue(encoded.all { it.code in 32..126 })
        assertEquals(text,JSONObject(encoded).getJSONObject("reply").getString("text"))
        assertEquals("link:"+agent.key,wire.getString("pane"))
    }
    @Test fun offlineOrWrongInstanceCannotClaimReplyCapability() {
        assertNull(FluxHerdr.decode(output(catalog(false),FluxHerdr.CATALOG)))
        assertNull(FluxHerdr.decode(output(detail().put("agent",raw().put("instance","e".repeat(32))),"link:"+"f".repeat(32))))
    }
    @Test fun catalogAgentCarriesBoundedLastLinesPreview() {
        val doc = catalog()
        val rawAgent = doc.getJSONArray("instances").getJSONObject(0).getJSONArray("agents").getJSONObject(0)
        rawAgent.put("preview", JSONArray().put("first line").put("second line"))
        val decoded = FluxHerdr.decode(output(doc, FluxHerdr.CATALOG)) as HerdrEvent.Catalog
        assertEquals(listOf("first line", "second line"), decoded.instances[0].agents[0].preview)
        // Absent preview decodes as empty (older Link servers).
        val legacy = FluxHerdr.decode(output(catalog(), FluxHerdr.CATALOG)) as HerdrEvent.Catalog
        assertEquals(emptyList<String>(), legacy.instances[0].agents[0].preview)
        // Malformed previews are rejected, never rendered.
        for (bad in listOf(
            JSONArray().put("a").put("b").put("c"),
            JSONArray().put("x".repeat(121)),
            JSONArray().put("bad\u0007control"),
            JSONArray().put(42),
        )) {
            val broken = catalog()
            broken.getJSONArray("instances").getJSONObject(0).getJSONArray("agents").getJSONObject(0).put("preview", bad)
            assertNull(FluxHerdr.decode(output(broken, FluxHerdr.CATALOG)))
        }
    }
    @Test fun durableReceiptDistinguishesQueuedAndSettled() {
        val row=JSONObject().put("delivery_id","d".repeat(32)).put("agent",agent.key).put("instance",agent.instance)
            .put("status","queued").put("delivered",false).put("can_approve",false)
        val doc=detail().put("receipts",JSONArray().put(row))
        assertFalse((FluxHerdr.decode(output(doc)) as HerdrEvent.Detail).receipts.single().delivered)
        row.put("status","settled").put("delivered",true)
        doc.put("receipts",JSONArray().put(row))
        assertTrue((FluxHerdr.decode(output(doc)) as HerdrEvent.Detail).receipts.single().delivered)
        row.put("status","queued");doc.put("receipts",JSONArray().put(row))
        assertNull(FluxHerdr.decode(output(doc)))
    }
    @Test fun catalogKeepsInstanceColorAttentionAndReconnectGap() {
        val doc=FluxHerdr.decode(output(catalog(),FluxHerdr.CATALOG)) as HerdrEvent.Catalog
        assertEquals("#123ABC",doc.instances.single().color)
        assertTrue(doc.instances.single().gap);assertTrue(doc.instances.single().agents.single().attention)
    }
    @Test fun requestNamesOnlyOfficialReadAndPrompt() {
        assertEquals("read",FluxHerdr.read(FluxHerdr.CATALOG).getString("kind"))
        assertEquals("prompt",FluxHerdr.reply(agent,"d".repeat(32),"fixture").getString("kind"))
        assertThrows(IllegalArgumentException::class.java) { FluxHerdr.read("w1:p2") }
        assertThrows(IllegalArgumentException::class.java) { FluxHerdr.reply(agent.copy(canReply=false),"d".repeat(32),"fixture") }
    }
    @Test fun malformedOwnerAndTruncationAreRejected() {
        assertNull(FluxHerdr.decode(output(detail().put("agent",raw().put("owner_ref","incomplete")))))
        assertNull(FluxHerdr.decode(output(detail()).put("truncated",true)))
    }
    @Test fun boundedLargeCatalogIsStructuredAndDecodedThroughTheActualWireGate() {
        val rows=JSONArray()
        repeat(180) { n -> rows.put(raw().put("key","%032x".format(n)).put("title","\"".repeat(110))) }
        val doc=catalog()
        doc.getJSONArray("instances").getJSONObject(0).put("agents",rows)
        val frame=FluxWire.packet(FluxHerdr.TYPE,output(doc,FluxHerdr.CATALOG),FluxDialect.FLUX).trimEnd('\n')
        assertTrue(frame.toByteArray().size > FluxThemePacket.MAX_PACKET_BYTES)
        val packet=FluxControlFrames.decode(frame,FluxDialect.FLUX,true,true,true,false)!!
        val decoded=FluxHerdr.decode(packet.getJSONObject("body")) as HerdrEvent.Catalog
        assertEquals(180,decoded.instances.single().agents.size)
        assertNull(FluxHerdr.decode(JSONObject().put("kind","output").put("pane",FluxHerdr.CATALOG)
            .put("text","x".repeat(FluxHerdr.MAX_DOCUMENT_BYTES+1))))
    }
}
