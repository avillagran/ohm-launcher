package cl.villagranquiroz.ohm_launcher

/**
 * Read-only t3 thread reflection over a direct phone-to-PC connection.
 *
 * Transport decision (redesigned per user): the phone talks to the t3-code
 * server DIRECTLY over its orchestration REST API; Omarchy Link is setup
 * support only and never mediates t3 messages. No Link mTLS operation, no
 * Flux capability and no Link grant is involved. The only things reused from
 * the Link pairing are the PC address (default base URL) and this screen's
 * foreground fencing.
 *
 * Contract (verified against t3 0.0.46-nightly): GET {base}/api/orchestration/shell
 * and GET {base}/api/orchestration/threads/{id}/bounded require the header
 * `x-t3-orchestration-protocol: 2` and a Bearer token. Unknown routes return
 * the SPA HTML with 200, so every response must be Content-Type validated
 * before parsing. Documents are bounded and structured; response text is
 * never interpreted as a conversation and nothing here can send a message.
 */
internal data class LinkQrT3Status(val configured: Boolean, val threads: Int)
internal data class LinkQrT3Thread(val id: String, val title: String, val project: String,
    val status: String, val updatedAt: Long = 0)
internal data class LinkQrT3Message(val role: String, val text: String)

internal object LinkQrT3 {
    const val PROTOCOL_HEADER = "x-t3-orchestration-protocol"
    const val PROTOCOL_VERSION = "2"
    const val DEFAULT_PORT = 3773
    private const val MAX_THREADS = 256
    private const val MAX_MESSAGES = 64
    private const val MAX_TEXT_CHARS = 16 * 1024

    // t3 thread ids look like "thread:provider:codex:native-thread:<uuid>" (73
    // chars) or a plain uuid; traversal and path separators are refused before
    // the id is ever placed in a URL path.
    private val THREAD_ID = Regex("[A-Za-z0-9][A-Za-z0-9_:\\-]{5,127}")
    private val ROLE = Regex("[a-z]{1,16}")

    private fun label(map: Map<*, *>, key: String, max: Int, allowEmpty: Boolean = true): String {
        val value = map[key] as? String ?: error("Invalid t3 text")
        require(value.length <= max && (allowEmpty || value.isNotEmpty()) && LinkQrUnicode.isWellFormed(value) &&
            value.none { it.isISOControl() }) { "Invalid t3 text" }
        return value
    }

    fun validThreadId(id: String): Boolean = THREAD_ID.matches(id) && ".." !in id &&
        '/' !in id && '\\' !in id

    /** shell -> status + thread list. Extra keys are ignored (real API payloads carry more). */
    fun parseShell(document: Map<String, Any?>): Pair<LinkQrT3Status, List<LinkQrT3Thread>> {
        val rows = document["threads"] as? List<*> ?: error("Invalid t3 shell")
        require(rows.size <= MAX_THREADS) { "t3 thread list is unbounded" }
        val parsed = rows.map { item ->
            val thread = item as? Map<*, *> ?: error("Invalid t3 thread")
            val id = label(thread, "id", 128, allowEmpty = false)
            require(validThreadId(id)) { "Invalid t3 thread id" }
            // Optional epoch of last activity. The server reports ISO-8601 strings
            // ("2026-10-13T06:55:54.710Z") for updatedAt; older payloads may carry
            // plain numbers (seconds or millis). Unknown/garbled values mean 0,
            // never a hard failure: this field feeds ordering, not validity.
            val updatedAt = when (val raw = thread["updatedAt"]) {
                null -> 0L
                is LinkQrStrictJson.NumberToken -> raw.raw.toDoubleOrNull()?.toLong() ?: 0L
                is String -> try {
                    java.time.Instant.parse(raw).toEpochMilli()
                } catch (_: Exception) {
                    0L
                }
                else -> 0L
            }
            LinkQrT3Thread(id, label(thread, "title", 160, allowEmpty = false),
                label(thread, "projectId", 120), label(thread, "status", 32), updatedAt)
        }
        require(parsed.map { it.id }.distinct().size == parsed.size) { "Duplicate t3 thread id" }
        return LinkQrT3Status(true, parsed.size) to parsed.toList()
    }

    /** bounded -> last messages of one thread. */
    fun parseBounded(document: Map<String, Any?>): List<LinkQrT3Message> {
        val projection = document["projection"] as? Map<*, *> ?: error("Invalid t3 projection")
        val rows = projection["messages"] as? List<*> ?: error("Invalid t3 messages")
        require(rows.size <= MAX_MESSAGES) { "t3 message list is unbounded" }
        return rows.map { item ->
            val message = item as? Map<*, *> ?: error("Invalid t3 message")
            val role = label(message, "role", 16, allowEmpty = false)
            require(ROLE.matches(role)) { "Invalid t3 message role" }
            val text = message["text"] as? String ?: error("Invalid t3 message text")
            require(text.length <= MAX_TEXT_CHARS && LinkQrUnicode.isWellFormed(text) &&
                text.none { it.isISOControl() && it != '\n' }) { "Invalid t3 message text" }
            LinkQrT3Message(role, text)
        }.toList()
    }

    /** Same plain read-only surface the Herdr session detail uses. */
    fun render(messages: List<LinkQrT3Message>): String = messages.joinToString("\n\n") { message ->
        "[${message.role}]\n${message.text}"
    }
}
