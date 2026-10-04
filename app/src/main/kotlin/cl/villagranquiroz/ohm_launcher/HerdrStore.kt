package cl.villagranquiroz.ohm_launcher

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class HerdrPeer(val id: String, val fingerprint: String)
internal data class HerdrDelivery(val peer: HerdrPeer, val id: String, val agent: String,
    val instance: String, val session: String, val ownerRef: String, val status: String, val draft: String = "") {
    val unresolved get() = status in setOf("unconfirmed", "queued", "claimed", "ambiguous")
}
internal data class HerdrView(val peer: HerdrPeer, val name: String, val connected: Boolean,
    val instances: List<HerdrInstance>, val deliveries: List<HerdrDelivery>)

internal interface HerdrJournal {
    fun load(): List<HerdrDelivery>
    fun save(rows: List<HerdrDelivery>)
}

/** Private intent metadata and unsent drafts only; attempted message bodies are removed. */
internal class HerdrJournalFile(private val file: File) : HerdrJournal {
    private val id = Regex("[0-9a-f]{32,64}")
    private val ref = Regex("[0-9a-f]{64}")
    private val statuses = setOf("draft", "unconfirmed", "queued", "claimed", "settled", "failed", "cancelled", "ambiguous")
    override fun load(): List<HerdrDelivery> {
        check(!Files.isSymbolicLink(file.toPath()))
        if (!file.exists()) return emptyList()
        check(file.isFile && file.length() <= 256 * 1024)
        val rows = JSONArray(file.readText()); require(rows.length() <= HerdrStore.MAX_DELIVERIES)
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            val peer = row.getString("peer").also { require(it.isNotBlank() && it.length <= 128) }
            val fingerprint = row.getString("fingerprint").also { require(ref.matches(it)) }
            HerdrDelivery(HerdrPeer(peer, fingerprint), row.getString("id").also { require(id.matches(it)) },
                row.getString("agent").also { require(Regex("[0-9a-f]{32}").matches(it)) },
                row.getString("instance").also { require(Regex("[0-9a-f]{32}").matches(it)) },
                row.getString("session").also { require(it.isNotBlank() && it.length <= 256) },
                row.getString("owner_ref").also { require(ref.matches(it)) },
                row.getString("status").also { require(it in statuses) },
                row.optString("draft", "").also { require(it.toByteArray(Charsets.UTF_8).size <= 8000 && '\u0000' !in it) })
                .also { require(it.status == "draft" || it.draft.isEmpty()) }
        }.also { require(it.map { row -> row.id }.distinct().size == it.size) }
    }

    override fun save(rows: List<HerdrDelivery>) {
        require(rows.size <= HerdrStore.MAX_DELIVERIES)
        val parent = checkNotNull(file.parentFile)
        check(!Files.isSymbolicLink(parent.toPath()) && (parent.isDirectory || parent.mkdirs()))
        check(!Files.isSymbolicLink(file.toPath()))
        val text = JSONArray(rows.map { row -> JSONObject().put("peer", row.peer.id)
            .put("fingerprint", row.peer.fingerprint).put("id", row.id).put("agent", row.agent)
            .put("instance", row.instance).put("session", row.session).put("owner_ref", row.ownerRef)
            .put("status", row.status).put("draft",row.draft) }).toString()
        require(text.toByteArray(Charsets.UTF_8).size <= 256 * 1024)
        val temp = Files.createTempFile(parent.toPath(), ".herdr-pending-", ".tmp")
        try {
            java.io.FileOutputStream(temp.toFile()).use { stream ->
                stream.write(text.toByteArray(Charsets.UTF_8)); stream.fd.sync()
            }
            Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temp) }
    }
}

/** Catalogs are observations, never authority. Only the current TLS object may update them.
 * Pending IDs survive reconnect/reopen; no method in this store sends or retries anything.
 */
internal class HerdrStore(private val journal: HerdrJournal, private val clock: () -> Long) {
    companion object {
        const val MAX_DELIVERIES = 256
        const val STALE_MILLIS = 15_000L
        private val terminal = setOf("settled", "failed", "cancelled")
    }
    private data class Source(var transport: Any?, var name: String, var available: Boolean = false,
        var control: Boolean = false, var received: Long? = null, var instances: List<HerdrInstance> = emptyList())
    private val sources = linkedMapOf<HerdrPeer, Source>()
    private val deliveries = linkedMapOf<String, HerdrDelivery>()
    private val firstWrites = mutableSetOf<String>()
    private var journalHealthy = true
    init {
        try {
            journal.load().forEach { row ->
                deliveries[row.id] = if (row.status in setOf("queued", "claimed")) row.copy(status = "unconfirmed") else row
                sources.putIfAbsent(row.peer, Source(null, "Omarchy Link"))
            }
        } catch (_: Exception) { journalHealthy = false }
    }

    @Synchronized fun attach(peer: HerdrPeer, transport: Any, name: String) {
        val changed=deliveries.filterValues { it.status == "draft" && it.peer.id == peer.id && it.peer != peer }
        if (changed.isNotEmpty()) persist(deliveries.filterKeys { it !in changed })
        val source = sources.getOrPut(peer) { Source(null, name) }
        if (source.transport === transport) return
        source.transport = transport; source.name = name
        source.available = false; source.control = false; source.received = null
        source.instances = offline(source.instances)
    }
    private fun offline(rows: List<HerdrInstance>) = rows.map { row -> row.copy(online = false, dirty = true, gap = true,
        agents = row.agents.map { it.copy(canReply = false) }) }

    @Synchronized fun disconnect(peer: HerdrPeer, transport: Any) {
        val source = sources[peer] ?: return
        if (source.transport !== transport) return
        source.transport = null; source.available = false; source.control = false
        source.instances = offline(source.instances)
        // Loss of a connection says nothing about the mailbox's delivery result.
    }
    @Synchronized fun disconnectAll() {
        sources.forEach { (peer, source) -> source.transport?.let { disconnect(peer, it) } }
    }
    @Synchronized fun available(peer: HerdrPeer, transport: Any) = sources[peer]?.let {
        it.transport === transport && it.available
    } == true

    private fun observed(source: Source): List<HerdrInstance> {
        if (!source.available || source.transport == null) return offline(source.instances)
        if (source.received?.let { clock() - it in 0 until STALE_MILLIS } != true)
            return source.instances.map { row -> row.copy(dirty = true, agents = row.agents.map { it.copy(canReply = false) }) }
        return source.instances
    }
    @Synchronized fun views() = sources.map { (peer, source) -> HerdrView(peer, source.name,
        source.transport != null && source.available, observed(source), deliveries.values.filter { it.peer == peer }) }
    @Synchronized fun agent(peer: HerdrPeer, transport: Any, key: String): HerdrAgent? {
        val source = sources[peer]?.takeIf { it.transport === transport } ?: return null
        return observed(source).flatMap { it.agents }.firstOrNull { it.key == key }
    }
    @Synchronized fun canReply(peer: HerdrPeer, transport: Any, expected: HerdrAgent) =
        journalHealthy && available(peer, transport) && sources[peer]?.control == true &&
            expected.canReply && agent(peer, transport, expected.key) == expected &&
            deliveries.values.none { it.peer == peer && it.agent == expected.key && it.unresolved }

    @Synchronized fun draft(peer: HerdrPeer, expected: HerdrAgent): HerdrDelivery? = deliveries.values.firstOrNull {
        it.peer == peer && it.agent == expected.key && it.session == expected.session && it.ownerRef == expected.ownerRef && it.status == "draft"
    }
    @Synchronized fun clearDrafts(peer: HerdrPeer? = null) {
        persist(deliveries.filterValues { it.status != "draft" || peer != null && it.peer != peer })
    }
    @Synchronized fun saveDraft(peer: HerdrPeer, transport: Any, expected: HerdrAgent, text: String): HerdrDelivery {
        check(canReply(peer,transport,expected))
        require(text.toByteArray(Charsets.UTF_8).size <= 8000 && '\u0000' !in text)
        val row=draft(peer,expected) ?: HerdrDelivery(peer,java.util.UUID.randomUUID().toString().replace("-",""),
            expected.key,expected.instance,expected.session,expected.ownerRef,"draft")
        val next=LinkedHashMap(deliveries);next[row.id]=row.copy(draft=text)
        require(next.size <= MAX_DELIVERIES)
        persist(next)
        return next.getValue(row.id)
    }
    @Synchronized fun canSendRecorded(peer: HerdrPeer, transport: Any, expected: HerdrAgent, id: String): Boolean {
        val row=deliveries[id] ?: return false
        return available(peer,transport) && sources[peer]?.control == true && expected.canReply &&
            agent(peer,transport,expected.key) == expected && row.peer == peer && row.agent == expected.key &&
            row.session == expected.session && row.ownerRef == expected.ownerRef && row.status == "unconfirmed"
    }

    @Synchronized fun claimFirstWrite(peer: HerdrPeer, transport: Any, expected: HerdrAgent, id: String): Boolean =
        canSendRecorded(peer,transport,expected,id) && firstWrites.remove(id)

    @Synchronized fun apply(peer: HerdrPeer, transport: Any, event: HerdrEvent): Boolean {
        val source = sources[peer]?.takeIf { it.transport === transport } ?: return false
        when (event) {
            is HerdrEvent.State -> {
                source.available = event.available; source.control = event.available && event.control
                if (!event.available) source.instances = offline(source.instances)
            }
            is HerdrEvent.Catalog -> {
                if (!source.available) return false
                val previous = source.instances.flatMap { it.agents }.associateBy { it.key }
                if (event.instances.flatMap { it.agents }.any { next -> previous[next.key]?.let { old ->
                    next.instance == old.instance && next.session == old.session &&
                        (next.seq < old.seq || next.seq == old.seq && next.status != old.status)
                } == true }) return false
                source.instances = event.instances; source.received = clock()
                val current=event.instances.flatMap { it.agents }.associateBy { it.key }
                val kept=deliveries.filterValues { row -> row.status != "draft" || row.peer != peer ||
                    current[row.agent]?.let { it.session == row.session && it.ownerRef == row.ownerRef } == true }
                if (kept.size != deliveries.size) persist(kept)
            }
            is HerdrEvent.Detail -> {
                if (!source.available || agent(peer, transport, event.agent.key) != event.agent) return false
                val updated = LinkedHashMap(deliveries)
                event.receipts.forEach { receipt ->
                    val row = updated[receipt.id] ?: return@forEach
                    if (row.peer != peer || row.agent != event.agent.key || row.instance != event.agent.instance) return@forEach
                    if (row.session != receipt.session || row.ownerRef != receipt.ownerRef) return@forEach
                    if (row.status in terminal || row.status == "claimed" && receipt.status == "queued") return@forEach
                    updated[row.id] = row.copy(status = receipt.status)
                }
                if (updated != deliveries) persist(updated)
            }
            is HerdrEvent.Sent -> Unit // Admission ACK never resolves attention or delivery.
        }
        return true
    }

    private fun persist(updated: Map<String, HerdrDelivery>) {
        try { journal.save(updated.values.toList()) } catch (error: Exception) {
            journalHealthy = false; throw error
        }
        deliveries.clear(); deliveries.putAll(updated)
    }
    @Synchronized fun record(peer: HerdrPeer, transport: Any, expected: HerdrAgent, id: String) {
        check(canReply(peer, transport, expected)) { "Herdr destination is stale or unavailable" }
        require(Regex("[0-9a-f]{32,64}").matches(id))
        val previous=deliveries[id]
        require(previous == null || previous == draft(peer,expected))
        val updated = LinkedHashMap(deliveries)
        if (previous == null && updated.size >= MAX_DELIVERIES) {
            val finished = updated.values.firstOrNull { !it.unresolved } ?: error("Pending delivery limit reached")
            updated.remove(finished.id)
        }
        updated[id] = HerdrDelivery(peer, id, expected.key, expected.instance, expected.session, expected.ownerRef, "unconfirmed")
        persist(updated) // Required before the first network write; body remains only in the native mailbox.
        firstWrites.add(id)
    }
}
