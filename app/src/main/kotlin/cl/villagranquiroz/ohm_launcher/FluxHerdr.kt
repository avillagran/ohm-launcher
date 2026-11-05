package cl.villagranquiroz.ohm_launcher

import org.json.JSONObject

internal data class HerdrAgent(val key: String, val instance: String, val session: String,
    val title: String, val status: String, val attention: Boolean, val canReply: Boolean,
    val ownerRef: String, val seq: Long, val preview: List<String> = emptyList())
internal data class HerdrInstance(val id: String, val name: String, val color: String,
    val online: Boolean, val dirty: Boolean, val gap: Boolean, val agents: List<HerdrAgent>)
internal data class HerdrReceipt(val id: String, val agent: String, val status: String, val session: String = "", val ownerRef: String = "") {
    val delivered get() = status == "settled"
}
internal sealed interface HerdrEvent {
    data class State(val available: Boolean, val control: Boolean) : HerdrEvent
    data class Catalog(val instances: List<HerdrInstance>, val theme: OmarchyThemePalette? = null, val canSelectTheme: Boolean = false,
        val themes: OmarchyThemeCatalog? = null) : HerdrEvent
    data class Detail(val agent: HerdrAgent, val receipts: List<HerdrReceipt>) : HerdrEvent
    data class Sent(val pane: String, val error: String?) : HerdrEvent
}

/** Official flux.herdr envelopes; Link documents travel in agent.read text.
 * Terminal output never becomes a question, approval button, or reply target.
 */
internal object FluxHerdr {
    const val TYPE = "flux.herdr"
    const val SCHEMA = "omarchy-link.herdr.v1"
    const val CATALOG = "link:catalog"
    // Link projects structured documents only. Upstream's larger terminal
    // output is deliberately not interpreted as a conversation or an action.
    const val MAX_DOCUMENT_BYTES = 256 * 1024
    private val id = Regex("[0-9a-f]{32}")
    private val ref = Regex("[0-9a-f]{64}")
    private val statuses = setOf("idle", "working", "blocked", "done", "unknown")
    private val receipts = setOf("queued", "claimed", "settled", "failed", "cancelled", "ambiguous")
    private fun JSONObject.flag(key: String): Boolean = opt(key) as? Boolean ?: error("Invalid boolean")
    private fun JSONObject.label(key: String, max: Int = 256): String = getString(key).also {
        require(it.isNotBlank() && it.length <= max && it.none { c -> c.code < 32 || c.code in 127..159 })
    }
    private fun previewLines(raw: JSONObject): List<String> {
        // Optional bounded last-lines snippet from the catalog; absent on
        // older Link servers, rejected when malformed.
        val array = raw.optJSONArray("preview") ?: return emptyList()
        require(array.length() <= 2)
        return (0 until array.length()).map { i ->
            val line = array.getString(i)
            require(line.length <= 120 && line.none { c -> c.code < 32 || c.code in 127..159 })
            line
        }
    }

    private fun agent(raw: JSONObject): HerdrAgent {
        require(raw.flag("can_approve") == false)
        val owner = raw.getString("owner_ref")
        val reply = raw.flag("can_reply")
        require(owner.isEmpty() && !reply || ref.matches(owner))
        val state = raw.getString("status"); require(state in statuses)
        val attention = raw.flag("attention"); require(attention == (state == "blocked"))
        val seq = raw.opt("seq"); require(seq is Number && seq.toLong() >= 0 && seq.toDouble() == seq.toLong().toDouble())
        return HerdrAgent(raw.getString("key").also { require(id.matches(it)) },
            raw.getString("instance").also { require(id.matches(it)) }, raw.label("session"),
            raw.label("title",120),state,attention,reply,owner,seq.toLong(),previewLines(raw))
    }

    fun decode(body: JSONObject, open: ((JSONObject) -> String)? = null, context: ((String) -> Unit)? = null, requireSecure: Boolean = false): HerdrEvent? = runCatching {
        when (body.optString("kind")) {
            "state" -> {
                val agents = body.getJSONArray("agents"); require(agents.length() <= 8193)
                val link = (0 until agents.length()).any { agents.getJSONObject(it).optString("pane") == CATALOG }
                HerdrEvent.State(body.flag("enabled") && body.flag("running") && link, body.flag("control"))
            }
            "sent" -> HerdrEvent.Sent(body.label("pane"), body.opt("error") as? String)
            "output" -> {
                if (body.has("error") || body.opt("truncated") == true) return@runCatching null
                val text = body.getString("text"); require(text.toByteArray(Charsets.UTF_8).size <= MAX_DOCUMENT_BYTES)
                val wrapper=JSONObject(text)
                require(!requireSecure || wrapper.optString("schema") == LinkSecure.SCHEMA)
                val doc = if(wrapper.optString("schema") == LinkSecure.SCHEMA) JSONObject(checkNotNull(open)(wrapper)) else wrapper
                require(doc.optString("schema") == SCHEMA)
                doc.optJSONObject("secure_context")?.let { ctx ->
                    require(ctx.getString("schema") == LinkSecure.SCHEMA)
                    val challenge=ctx.getString("challenge");require(Regex("[0-9a-f]{32}").matches(challenge))
                    context?.invoke(challenge)
                }
                when (doc.getString("kind")) {
                    "catalog" -> {
                        require(body.getString("pane") == CATALOG)
                        val rows = doc.getJSONArray("instances"); require(rows.length() <= 32)
                        val instances = (0 until rows.length()).map { i ->
                            val row = rows.getJSONObject(i); val info = row.getJSONObject("instance")
                            val identity = info.getString("id").also { require(id.matches(it)) }
                            val color = info.getString("color").also { require(Regex("#[0-9a-fA-F]{6}").matches(it)) }
                            val online = row.flag("online"); val dirty = row.flag("dirty")
                            val entries = row.getJSONArray("agents"); require(entries.length() <= 256)
                            val agents = (0 until entries.length()).map { n -> agent(entries.getJSONObject(n)).also {
                                require(it.instance == identity && it.session == row.getString("session"))
                                require(!it.canReply || online && !dirty)
                            } }
                            require(agents.map { it.key }.distinct().size == agents.size)
                            HerdrInstance(identity,info.label("name",60),color,online,dirty,row.flag("gap"),agents)
                        }
                        require(instances.map { it.id }.distinct().size == instances.size)
                        val catalog=doc.optJSONObject("theme_catalog")?.let { raw ->
                            val themes=raw.getJSONArray("themes");require(themes.length()<=64)
                            OmarchyThemeCatalog(raw.getString("current"),(0 until themes.length()).map { n ->
                                val entry=themes.getJSONObject(n)
                                val id=entry.getString("id");require(Regex("[a-z0-9][a-z0-9-]{0,79}").matches(id))
                                OmarchyThemeChoice(id,entry.label("name",80),"",LinkSecure.palette(entry.getJSONObject("theme")))
                            }.also { require(it.map { theme -> theme.id }.distinct().size == it.size) })
                        }
                        HerdrEvent.Catalog(instances,doc.optJSONObject("theme")?.let(LinkSecure::palette),
                            doc.opt("can_select_theme") as? Boolean ?: false,catalog)
                    }
                    "agent" -> {
                        val agent = agent(doc.getJSONObject("agent")); require(body.getString("pane") == "link:"+agent.key)
                        val records = doc.getJSONArray("receipts"); require(records.length() <= 64)
                        HerdrEvent.Detail(agent,(0 until records.length()).map { i ->
                            val row = records.getJSONObject(i)
                            val status = row.getString("status").also { require(it in receipts) }
                            require(row.flag("delivered") == (status == "settled") && !row.flag("can_approve"))
                            require(row.getString("instance") == agent.instance && row.getString("agent") == agent.key)
                            HerdrReceipt(row.getString("delivery_id").also { require(Regex("[0-9a-f]{32,64}").matches(it)) },agent.key,status,
                                row.optString("session",agent.session),row.optString("owner_ref",agent.ownerRef))
                        })
                    }
                    else -> null
                }
            }
            else -> null
        }
    }.getOrNull()

    fun read(pane: String) = JSONObject().put("kind","read").put("pane",pane.also {
        require(it == CATALOG || it.startsWith("link:") && id.matches(it.removePrefix("link:")))
    }).put("lines",200).put("format","plain")

    fun reply(agent: HerdrAgent, deliveryId: String, text: String, sign: ((String,JSONObject) -> JSONObject)? = null): JSONObject {
        require(agent.canReply && ref.matches(agent.ownerRef) && Regex("[0-9a-f]{32,64}").matches(deliveryId))
        require(text.isNotBlank() && text.toByteArray(Charsets.UTF_8).size <= 8000 && '\u0000' !in text)
        val envelope = JSONObject().put("schema",SCHEMA).put("reply",JSONObject()
            .put("delivery_id",deliveryId).put("instance",agent.instance).put("agent",agent.key)
            .put("session",agent.session).put("owner_ref",agent.ownerRef).put("text",text))
        sign?.let { envelope.put("proof",it("reply",envelope.getJSONObject("reply"))) }
        // ASCII JSON survives upstream cleanPrompt without changing human text,
        // including trailing spaces, newlines and bidirectional characters.
        val encoded = envelope.toString().map { c -> if (c.code > 126 || c.code < 32) "\\u%04x".format(c.code) else c.toString() }.joinToString("")
        require(encoded.toByteArray(Charsets.UTF_8).size <= 16*1024)
        return JSONObject().put("kind","prompt").put("pane","link:"+agent.key)
            .put("answer",false).put("text",encoded)
    }

    fun action(operation: String, request: JSONObject, sign: (String,JSONObject) -> JSONObject): JSONObject {
        require(operation in setOf("receipt","theme_select"))
        val envelope=JSONObject().put("schema",SCHEMA).put("action",operation).put("request",request)
            .put("proof",sign(operation,request))
        val text=envelope.toString();require(text.toByteArray(Charsets.UTF_8).size <= 16*1024)
        return JSONObject().put("kind","prompt").put("pane",CATALOG).put("answer",false).put("text",text)
    }
}
