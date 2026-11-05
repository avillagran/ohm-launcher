package cl.villagranquiroz.ohm_launcher

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID

/** Public route sidecar. The supplied storage must be distinct from the sealed peer registry. */
internal class LinkQrEndpointStore(private val storage: LinkQrAtomicBlobStorage) {
    fun addressesFor(peer: LinkQrPeerRecord): List<String> =
        storage.acquireExclusiveMutationLock().use { readAddresses(peer) }

    private fun readAddresses(peer: LinkQrPeerRecord): List<String> {
        check(!storage.hasQuarantineFences()) { "Link route storage is uncertain" }
        val bytes = storage.read() ?: return listOf(peer.host)
        require(bytes.size in 28..8192) { "Invalid stored Link routes" }
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        val root = LinkQrStrictJson.parseObject(text)
        require(root.keys == setOf("schema", "client_pin", "enrollment_host", "descriptor") &&
            root["schema"] == "ohm.link.routes.v1") { "Invalid stored Link routes" }
        val descriptor = root["descriptor"] as? Map<*, *> ?: throw IllegalArgumentException("Invalid stored Link routes")
        // A new enrollment cannot adopt the previous source's routes.
        if (root["client_pin"] != peer.clientPin || root["enrollment_host"] != peer.host ||
            descriptor["desktop_id"] != peer.desktopId || descriptor["server_pin"] != peer.serverPin ||
            (descriptor["port"] as? LinkQrStrictJson.NumberToken)?.raw != peer.apiPort.toString() ||
            (descriptor["bootstrap"] as? LinkQrStrictJson.NumberToken)?.raw != peer.bootstrapPort.toString()) {
            return listOf(peer.host)
        }
        require(descriptor.keys.all { it is String }) { "Invalid stored Link routes" }
        val result = descriptor.entries.associate { it.key as String to it.value }
        check(!storage.hasQuarantineFences()) { "Link route storage is uncertain" }
        return LinkQrEndpoints.parseResult(result, peer).addresses.ifEmpty { listOf(peer.host) }
    }

    fun update(response: LinkQrResponse, peer: LinkQrPeerRecord, foreground: LinkQrForegroundCall,
        currentPeer: () -> LinkQrPeerRecord?): LinkQrCommitOutcome {
        val descriptor = LinkQrEndpoints.parse(response, peer)
        require(foreground.clientPin == peer.clientPin) { "Link route identity changed" }
        val bytes = LinkQrJsonWriter.encode(mapOf("schema" to "ohm.link.routes.v1", "client_pin" to peer.clientPin,
            "enrollment_host" to peer.host, "descriptor" to mapOf("schema" to "omarchy-link.endpoints.v1",
                "desktop_id" to descriptor.desktopId, "desktop_name" to descriptor.desktopName,
                "server_pin" to descriptor.serverPin, "port" to descriptor.apiPort,
                "bootstrap" to descriptor.bootstrapPort, "addresses" to descriptor.addresses))).toByteArray(Charsets.UTF_8)
        return storage.acquireExclusiveMutationLock().use {
            readAddresses(peer) // Do not silently overwrite malformed or fenced private state.
            fun current() = foreground.isCurrent() && currentPeer() == peer && foreground.isCurrent()
            if (!current()) return@use LinkQrCommitOutcome.STALE
            val token = UUID.randomUUID().toString().replace("-", "")
            check(storage.addQuarantineFence(token)) { "Link route transaction intent failed" }
            val outcome = storage.writeAtomically(bytes) { commit ->
                if (current()) commit() else LinkQrCommitOutcome.STALE
            }
            if (outcome == LinkQrCommitOutcome.INDETERMINATE ||
                outcome == LinkQrCommitOutcome.COMMITTED && !current()) return@use LinkQrCommitOutcome.INDETERMINATE
            val removed = try { storage.removeQuarantineFence(token) } catch (_: Exception) { false }
            if (!removed || outcome == LinkQrCommitOutcome.COMMITTED && !current()) {
                try { storage.addQuarantineFence(token) } catch (_: Exception) { }
                return@use LinkQrCommitOutcome.INDETERMINATE
            }
            outcome
        }
    }
}
