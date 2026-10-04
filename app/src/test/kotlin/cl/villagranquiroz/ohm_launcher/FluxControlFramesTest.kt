package cl.villagranquiroz.ohm_launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class FluxControlFramesTest {
    private fun wire(type: String, text: String) = JSONObject().put("type",type)
        .put("body",JSONObject().put("kind","output").put("pane",FluxHerdr.CATALOG).put("text",text)).toString()
    private fun decode(line: String, dialect: FluxDialect = FluxDialect.FLUX, paired: Boolean = true,
        open: Boolean = true, current: Boolean = true, play: Boolean = false) =
        FluxControlFrames.decode(line,dialect,paired,open,current,play)

    @Test fun nativeLargeHerdrFrameDoesNotInheritTheThemeLimit() {
        val line = wire(FluxHerdr.TYPE, "x".repeat(1024*1024))
        val stream = ByteArrayInputStream((line+"\n").toByteArray())
        val bounded = FluxWire.readLine(stream,FluxBasicPacket.MAX_CONTROL_BYTES)
        assertNotNull(decode(bounded))
        // Terminal output remains data, never a Link document or reply target.
        assertNull(FluxHerdr.decode(JSONObject(bounded).getJSONObject("body")))
    }
    @Test fun catalogEscapingCanExceed64KiBWithoutOpeningOtherPacketTypes() {
        val text = "\\\"".repeat(20_000)
        val large = wire(FluxHerdr.TYPE,text)
        assertTrue(large.toByteArray().size > FluxThemePacket.MAX_PACKET_BYTES)
        assertNotNull(decode(large))
        listOf("flux.omarchy.theme", "flux.notification", "flux.share.request", "flux.pair", "flux.unknown")
            .forEach { assertNull(decode(wire(it,text))) }
    }
    @Test fun herdrRequiresNativeCurrentPairedOpenTransport() {
        val line = wire(FluxHerdr.TYPE,"{}")
        assertNull(decode(line,paired=false)); assertNull(decode(line,open=false))
        assertNull(decode(line,current=false)); assertNotNull(decode(line,play=true))
        assertNull(decode(line,dialect=FluxDialect.LEGACY_KDE))
    }
    @Test fun herdrEnvelopeRemainsBoundedAndUnpairedClipboardKeepsSmallLimit() {
        assertNull(decode(wire(FluxHerdr.TYPE,"x".repeat(FluxControlFrames.MAX_HERDR_BYTES))))
        val clipboard = wire("flux.clipboard","x".repeat(100_000))
        assertNotNull(decode(clipboard)); assertNull(decode(clipboard,paired=false))
    }
}
