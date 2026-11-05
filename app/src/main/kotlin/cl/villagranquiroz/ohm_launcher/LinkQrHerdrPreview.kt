package cl.villagranquiroz.ohm_launcher

/** Renderer input from the shared Rust Omi API; no local title or target resolution. */
internal data class LinkQrHerdrPreview(val title: String, val text: String, val truncated: Boolean, val revision: String) {
    companion object {
        fun parse(response: LinkQrResponse, instance: String, session: String, agent: String): LinkQrHerdrPreview {
            require(response.ok)
            val value = response.result
            require(value.keys == setOf("schema", "kind", "instance", "session", "agent", "title", "text", "truncated", "revision", "read_only"))
            require(value["schema"] == "omarchy-link.herdr.preview.v1" && value["kind"] == "preview" && value["read_only"] == true)
            require(value["instance"] == instance && value["session"] == session && value["agent"] == agent)
            val title = value["title"] as? String ?: error("Invalid session title")
            val text = value["text"] as? String ?: error("Invalid session preview")
            val revision = value["revision"] as? String ?: error("Invalid session revision")
            require(title.isNotEmpty() && LinkQrUnicode.codePointCount(title) <= 120 && LinkQrUnicode.isWellFormed(title) && title.none(Char::isISOControl))
            require(text.toByteArray(Charsets.UTF_8).size <= 65536 && LinkQrUnicode.isWellFormed(text) &&
                text.none { it.isISOControl() && it != '\n' && it != '\t' })
            require(revision.matches(Regex("0|[1-9][0-9]{0,19}")))
            val truncated = value["truncated"] as? Boolean ?: error("Invalid preview flag")
            return LinkQrHerdrPreview(title, text, truncated, revision)
        }
    }
}
