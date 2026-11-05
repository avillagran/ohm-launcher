package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class LinkQrHerdrCatalogTest {
    private fun instance(id: String, online: Boolean): Map<String, Any?> = mapOf(
        "instance" to mapOf("id" to id, "name" to "Fixture", "color" to "#123456"),
        "enabled" to true, "session" to if (online) "session-1" else "",
        "online" to online, "gap" to !online, "dirty" to !online,
        "agents" to if (online) listOf(mapOf(
            "key" to "agent-key", "instance" to id, "session" to "session-1", "title" to "Fixture agent",
            "status" to "working", "attention" to false, "can_reply" to false, "can_approve" to false,
            "owner_ref" to "owner-1", "seq" to LinkQrStrictJson.NumberToken("1"), "preview" to listOf("fixture line")
        )) else emptyList<Any>()
    )
    private fun response(rows: List<Map<String, Any?>>) = LinkQrResponse(
        "123e4567-e89b-42d3-a456-426614174000", true,
        mapOf("schema" to "omarchy-link.herdr.v1", "kind" to "catalog", "can_approve" to false, "instances" to rows), null)

    @Test fun representsLocalAndUnavailableRemoteSeparately() {
        val rows = LinkQrHerdrCatalog.parse(response(listOf(instance("local", true), instance("remote", false))))
        assertEquals(2, rows.size)
        assertTrue(rows[0].online)
        assertEquals(1, rows[0].agents.size)
        assertFalse(rows[1].online)
        assertTrue(rows[1].agents.isEmpty())
    }
    @Test fun rejectsAgentFromAnotherSession() {
        val row = instance("local", true).toMutableMap()
        row["session"] = "replacement"
        assertThrows(IllegalArgumentException::class.java) { LinkQrHerdrCatalog.parse(response(listOf(row))) }
    }
    @Test fun rejectsDuplicateInstancesAndUnboundedCatalogs() {
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrHerdrCatalog.parse(response(listOf(instance("local", true), instance("local", true))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrHerdrCatalog.parse(response((0..32).map { instance("instance-$it", false) }))
        }
    }
}
