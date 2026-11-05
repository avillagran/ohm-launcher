package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LinkQrHerdrPreviewTest {
    private val instance = "a".repeat(32)
    private val session = "b".repeat(64)
    private val agent = "c".repeat(32)
    private fun response(changes: Map<String, Any?> = emptyMap()) = LinkQrResponse(
        "123e4567-e89b-42d3-a456-426614174000", true,
        mapOf("schema" to "omarchy-link.herdr.preview.v1", "kind" to "preview",
            "instance" to instance, "session" to session, "agent" to agent,
            "title" to "hermes · fixture", "text" to "visible fixture output\n",
            "revision" to "9007199254740993", "truncated" to false, "read_only" to true) + changes, null)

    @Test fun usesTheBackendTitleAndPrecisionSafeRevisionUnchanged() {
        val result = LinkQrHerdrPreview.parse(response(), instance, session, agent)
        assertEquals("hermes · fixture", result.title)
        assertEquals("9007199254740993", result.revision)
    }
    @Test fun refusesChangedTargetsAndNonReadOnlyFrames() {
        for (changes in listOf(mapOf("agent" to "d".repeat(32)), mapOf("session" to "replacement"),
            mapOf("instance" to "d".repeat(32)), mapOf("read_only" to false))) {
            assertThrows(IllegalArgumentException::class.java) { LinkQrHerdrPreview.parse(response(changes), instance, session, agent) }
        }
    }
    @Test fun refusesControlsAndOversizedText() {
        for (text in listOf("\u001b[31munsafe", "x".repeat(65537))) {
            assertThrows(IllegalArgumentException::class.java) {
                LinkQrHerdrPreview.parse(response(mapOf("text" to text)), instance, session, agent)
            }
        }
    }
    @Test fun requestCarriesOnlyTheOpaqueCatalogTarget() {
        val fields = mapOf("instance" to instance, "session" to session, "agent" to agent)
        assertEquals(fields, LinkQrProtocol.request("herdr.preview", fields).params)
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrProtocol.request("herdr.preview", fields + mapOf("pane" to "w1:p2"))
        }
    }
}
