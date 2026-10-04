package cl.villagranquiroz.ohm_launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FluxBasicPacketTest {
    private fun packet(type: String, body: JSONObject) = JSONObject().put("id", 1L).put("type", type).put("body", body)

    @Test fun officialClipboardContentIsBoundedAndEmptyCanClear() {
        fun clipboard(text: Any) = packet("kdeconnect.clipboard", JSONObject().put("content", text))
        assertEquals(FluxBasicEvent.Clipboard("synthetic clipboard"), FluxBasicPacket.parse(clipboard("synthetic clipboard")))
        assertEquals(FluxBasicEvent.Clipboard(""), FluxBasicPacket.parse(clipboard("")))
        assertNull(FluxBasicPacket.parse(clipboard(42)))
        assertNull(FluxBasicPacket.parse(clipboard("€".repeat(100_000))))
        assertNull(FluxBasicPacket.parse(clipboard("\uD800")))
    }

    @Test fun officialNotifySendPacketRetainsOnlyDisplayFields() {
        val body = JSONObject().put("id", "flux-fixture").put("appName", "Test desktop")
            .put("title", "Synthetic title").put("text", "Synthetic body").put("ticker", "title: body")
            .put("isClearable", true).put("time", "1700000000000")
        val frame = packet("kdeconnect.notification", body)
        assertEquals(FluxBasicEvent.Notice("flux-fixture", "Synthetic title", "Synthetic body", "Test desktop"), FluxBasicPacket.parse(frame))
        body.put("isCancel", true)
        assertNull(FluxBasicPacket.parse(frame))
        body.remove("isCancel")
        body.put("text", "x".repeat(4001))
        assertNull(FluxBasicPacket.parse(frame))
    }

    @Test fun onlyEmptyFindMyPhoneRequestRings() {
        assertSame(FluxBasicEvent.Ring, FluxBasicPacket.parse(packet("kdeconnect.findmyphone.request", JSONObject())))
        assertNull(FluxBasicPacket.parse(packet("kdeconnect.findmyphone.request", JSONObject().put("command", "execute"))))
        assertNull(FluxBasicPacket.parse(packet("flux.unrecognized", JSONObject())))
    }

    @Test fun unpairedStaleAndPlaySessionsCannotDispatch() {
        val frame = packet("kdeconnect.findmyphone.request", JSONObject())
        var effects = 0
        for ((paired, live, play) in listOf(Triple(false, true, false), Triple(true, false, false), Triple(true, true, true))) {
            FluxBasicPacket.deliver(frame, paired, live, play) { effects++ }
        }
        assertEquals(0, effects)
        FluxBasicPacket.deliver(frame, true, true, false) { effects++ }
        assertEquals(1, effects)
    }

    @Test fun nativeAndLegacyDialectNormalizeToSameBasicRequest() {
        for (dialect in FluxDialect.entries) {
            val wire = FluxWire.packet("kdeconnect.findmyphone.request", JSONObject(), dialect)
            val normalized = requireNotNull(FluxWire.incoming(wire.trim(), dialect))
            assertSame(FluxBasicEvent.Ring, FluxBasicPacket.parse(normalized))
            val identity = JSONObject(FluxWire.identity("abcdef1234567890abcdef1234567890", "Fixture", playStore = false, dialect = dialect))
            val incoming = identity.getJSONObject("body").getJSONArray("incomingCapabilities")
            for (type in listOf("kdeconnect.clipboard", "kdeconnect.notification", "kdeconnect.findmyphone.request")) {
                assertTrue((0 until incoming.length()).any { incoming.getString(it) == FluxWire.type(type, dialect) })
            }
            val play = JSONObject(FluxWire.identity("abcdef1234567890abcdef1234567890", "Fixture", playStore = true, dialect = dialect))
            val playCapabilities = play.getJSONObject("body").getJSONArray("incomingCapabilities")
            assertEquals(listOf(FluxHerdr.TYPE), (0 until playCapabilities.length()).map(playCapabilities::getString))
        }
    }

    @Test fun maximumEscapedClipboardFitsBoundedControlReader() {
        val text = "\u0000".repeat(256 * 1024)
        val frame = FluxWire.packet("kdeconnect.clipboard", JSONObject().put("content", text), FluxDialect.FLUX)
        assertTrue(frame.toByteArray().size > 64 * 1024)
        assertTrue(frame.toByteArray().size < FluxBasicPacket.MAX_CONTROL_BYTES)
        val line = FluxWire.readLine(frame.byteInputStream(), FluxBasicPacket.MAX_CONTROL_BYTES)
        assertEquals(FluxBasicEvent.Clipboard(text), FluxBasicPacket.parse(requireNotNull(FluxWire.incoming(line, FluxDialect.FLUX))))
        assertThrows(IllegalStateException::class.java) {
            FluxWire.readLine("x".repeat(FluxBasicPacket.MAX_CONTROL_BYTES).byteInputStream(), FluxBasicPacket.MAX_CONTROL_BYTES)
        }
    }
}
