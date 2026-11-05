package cl.villagranquiroz.ohm_launcher

internal enum class OmiProjectAvailability { CURRENT, STALE, OFFLINE }

internal enum class OmiAgentIcon { ATTENTION, WORKING, DONE, IDLE, UNKNOWN }

internal data class OmiDeliveryRow(
    val id: String,
    val status: String,
    val agentKey: String = "",
    val instance: String = "",
    val session: String = "",
    val ownerRef: String = "",
)

/** Pure policies shared by the host/project dialog and its unit tests. */
internal object OmiProjectsDialogPolicy {
    private val unresolved = setOf("unconfirmed", "queued", "claimed", "ambiguous")

    fun availability(
        hostConnected: Boolean,
        online: Boolean,
        dirty: Boolean,
        gap: Boolean,
    ): OmiProjectAvailability = when {
        !hostConnected || !online -> OmiProjectAvailability.OFFLINE
        dirty || gap -> OmiProjectAvailability.STALE
        else -> OmiProjectAvailability.CURRENT
    }

    fun authoritativeText(value: String?, authoritative: Boolean): String? =
        value?.takeIf { authoritative && it.isNotBlank() && it.none { char -> char == '\u0000' } }

    fun visibleDeliveries(rows: List<OmiDeliveryRow>): List<OmiDeliveryRow> =
        rows.filter { it.status == "draft" || it.status in unresolved }

    fun agentIcon(status: String, attention: Boolean): OmiAgentIcon = when {
        attention -> OmiAgentIcon.ATTENTION
        status == "working" -> OmiAgentIcon.WORKING
        status == "done" -> OmiAgentIcon.DONE
        status == "idle" -> OmiAgentIcon.IDLE
        else -> OmiAgentIcon.UNKNOWN
    }
}

/** A row may invoke a target only while peer identity, TLS object, and full agent observation match. */
internal object OmiHerdrTargetFence {
    fun <P : Any, A : Any> accepts(
        expectedPeer: P,
        currentPeer: P?,
        expectedSession: Any,
        currentSession: Any?,
        expectedAgent: A,
        currentAgent: A?,
    ): Boolean =
        expectedPeer == currentPeer &&
            expectedSession === currentSession &&
            expectedAgent == currentAgent
}
