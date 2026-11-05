package cl.villagranquiroz.ohm_launcher

internal data class LinkQrHerdrAgent(val key: String, val instance: String, val session: String,
    val title: String, val status: String, val attention: Boolean, val owner: String,
    val sequence: Long, val preview: List<String>)
internal data class LinkQrHerdrInstance(val id: String, val name: String, val color: String,
    val session: String, val online: Boolean, val dirty: Boolean, val gap: Boolean,
    val agents: List<LinkQrHerdrAgent>)

/** Read-only native catalog, independent of Flux sessions, consent and reply authority. */
internal object LinkQrHerdrCatalog {
    fun parse(response: LinkQrResponse): List<LinkQrHerdrInstance> {
        require(response.ok)
        val root = response.result
        require(root.keys == setOf("schema", "kind", "instances", "can_approve"))
        require(root["schema"] == "omarchy-link.herdr.v1" && root["kind"] == "catalog" && root["can_approve"] == false)
        val rows = root["instances"] as? List<*> ?: error("Invalid Herdr instances")
        require(rows.size <= 32)
        val result = rows.map { raw ->
            val instance = raw as? Map<*, *> ?: error("Invalid Herdr instance")
            require(instance.keys == setOf("instance", "enabled", "session", "online", "gap", "dirty", "agents"))
            val label = instance["instance"] as? Map<*, *> ?: error("Invalid Herdr label")
            require(label.keys == setOf("id", "name", "color"))
            val id = text(label, "id", 128)
            val name = text(label, "name", 60)
            val color = text(label, "color", 9)
            require(color.matches(Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")))
            require(bool(instance, "enabled"))
            val session = text(instance, "session", 256, true)
            val online = bool(instance, "online")
            val dirty = bool(instance, "dirty")
            val gap = bool(instance, "gap")
            require(!online || session.isNotEmpty())
            val agents = instance["agents"] as? List<*> ?: error("Invalid Herdr agents")
            require(agents.size <= 256)
            val parsed = agents.map { item ->
                val agent = item as? Map<*, *> ?: error("Invalid Herdr agent")
                require(agent.keys == setOf("key", "instance", "session", "title", "status", "attention",
                    "can_reply", "can_approve", "owner_ref", "seq", "preview"))
                require(text(agent, "instance", 128) == id && text(agent, "session", 256, true) == session)
                require(!bool(agent, "can_reply") && !bool(agent, "can_approve"))
                val status = text(agent, "status", 16)
                require(status in setOf("idle", "working", "blocked", "done", "unknown"))
                val seq = (agent["seq"] as? LinkQrStrictJson.NumberToken)?.raw?.toLongOrNull()
                    ?: error("Invalid Herdr sequence")
                require(seq >= 0)
                val lines = agent["preview"] as? List<*> ?: error("Invalid Herdr preview")
                require(lines.size <= 16)
                val preview = lines.map { value ->
                    val line = value as? String ?: error("Invalid Herdr preview line")
                    require(line.length <= 2048 && LinkQrUnicode.isWellFormed(line) && '\u0000' !in line)
                    line
                }
                LinkQrHerdrAgent(text(agent, "key", 256), id, session, text(agent, "title", 240), status,
                    bool(agent, "attention"), text(agent, "owner_ref", 256, true), seq, preview.toList())
            }
            require(parsed.map { it.key }.distinct().size == parsed.size)
            LinkQrHerdrInstance(id, name, color, session, online, dirty, gap, parsed.toList())
        }
        require(result.map { it.id }.distinct().size == result.size)
        return result.toList()
    }

    private fun bool(map: Map<*, *>, key: String): Boolean = map[key] as? Boolean ?: error("Invalid Herdr boolean")
    private fun text(map: Map<*, *>, key: String, max: Int, empty: Boolean = false): String {
        val value = map[key] as? String ?: error("Invalid Herdr text")
        require(value.length <= max && (empty || value.isNotEmpty()) && LinkQrUnicode.isWellFormed(value) &&
            value.none { it.isISOControl() })
        return value
    }
}
