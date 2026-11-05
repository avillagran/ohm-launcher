package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OmiProjectsDialogModelTest {
    @Test
    fun availabilityRequiresConnectedFreshProjectObservation() {
        assertEquals(
            OmiProjectAvailability.CURRENT,
            OmiProjectsDialogPolicy.availability(hostConnected = true, online = true, dirty = false, gap = false),
        )
        assertEquals(
            OmiProjectAvailability.STALE,
            OmiProjectsDialogPolicy.availability(hostConnected = true, online = true, dirty = true, gap = false),
        )
        assertEquals(
            OmiProjectAvailability.STALE,
            OmiProjectsDialogPolicy.availability(hostConnected = true, online = true, dirty = false, gap = true),
        )
        assertEquals(
            OmiProjectAvailability.OFFLINE,
            OmiProjectsDialogPolicy.availability(hostConnected = false, online = true, dirty = false, gap = false),
        )
    }

    @Test
    fun missingOrUntrustedActivityAndLastMessageStayUnavailable() {
        assertNull(OmiProjectsDialogPolicy.authoritativeText(null, authoritative = true))
        assertNull(OmiProjectsDialogPolicy.authoritativeText("cached-looking text", authoritative = false))
        assertEquals(
            "Observed activity",
            OmiProjectsDialogPolicy.authoritativeText("Observed activity", authoritative = true),
        )
    }

    @Test
    fun unresolvedAndDraftDeliveryRowsRemainVisibleInOriginalOrder() {
        val deliveries = listOf(
            OmiDeliveryRow("draft", "draft"),
            OmiDeliveryRow("queued", "queued"),
            OmiDeliveryRow("ambiguous", "ambiguous"),
            OmiDeliveryRow("settled", "settled"),
        )

        assertEquals(
            listOf("draft", "queued", "ambiguous"),
            OmiProjectsDialogPolicy.visibleDeliveries(deliveries).map { it.id },
        )
    }

    @Test
    fun targetFenceRequiresExactPeerSessionAndAgentObservation() {
        data class Peer(val id: String, val fingerprint: String)
        data class Agent(val key: String, val session: String, val ownerRef: String, val seq: Long)
        val peer = Peer("host-a", "a".repeat(64))
        val session = Any()
        val agent = Agent("agent-a", "session-a", "b".repeat(64), 7)

        assertTrue(OmiHerdrTargetFence.accepts(peer, peer, session, session, agent, agent))
        assertFalse(OmiHerdrTargetFence.accepts(peer, peer.copy(fingerprint = "c".repeat(64)), session, session, agent, agent))
        assertFalse(OmiHerdrTargetFence.accepts(peer, peer, session, Any(), agent, agent))
        assertFalse(OmiHerdrTargetFence.accepts(peer, peer, session, session, agent, agent.copy(ownerRef = "d".repeat(64))))
        assertFalse(OmiHerdrTargetFence.accepts(peer, peer, session, session, agent, agent.copy(seq = 8)))
    }

    @Test
    fun agentIconReflectsAuthoritativeStatusAndAttention() {
        assertEquals(OmiAgentIcon.ATTENTION, OmiProjectsDialogPolicy.agentIcon("blocked", attention = true))
        assertEquals(OmiAgentIcon.WORKING, OmiProjectsDialogPolicy.agentIcon("working", attention = false))
        assertEquals(OmiAgentIcon.DONE, OmiProjectsDialogPolicy.agentIcon("done", attention = false))
        assertEquals(OmiAgentIcon.IDLE, OmiProjectsDialogPolicy.agentIcon("idle", attention = false))
        assertEquals(OmiAgentIcon.UNKNOWN, OmiProjectsDialogPolicy.agentIcon("unknown", attention = false))
    }
}
