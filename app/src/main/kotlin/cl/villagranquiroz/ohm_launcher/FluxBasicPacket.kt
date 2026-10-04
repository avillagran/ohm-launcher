package cl.villagranquiroz.ohm_launcher

import org.json.JSONObject

/** Bounded desktop requests after FluxWire has normalized the authenticated dialect. */
internal sealed class FluxBasicEvent {
    data class Clipboard(val text: String) : FluxBasicEvent()
    data class Notice(val id: String, val title: String, val text: String, val app: String) : FluxBasicEvent()
    object Ring : FluxBasicEvent()
}

internal object FluxBasicPacket {
    // 256 KiB clipboard text can expand sixfold when escaped in JSON.
    const val MAX_CONTROL_BYTES = 2 * 1024 * 1024
    fun parse(packet: JSONObject): FluxBasicEvent? = runCatching {
        val body = packet.opt("body") as? JSONObject ?: return null
        when (packet.optString("type")) {
            "kdeconnect.clipboard" -> {
                val text = body.opt("content") as? String ?: return null
                if (text.toByteArray(Charsets.UTF_8).size > 256 * 1024 ||
                    !Charsets.UTF_8.newEncoder().canEncode(text)) return null
                FluxBasicEvent.Clipboard(text)
            }
            "kdeconnect.notification" -> {
                // Dismiss/reply packets are separate operations, never new notices.
                if (body.has("isCancel") || body.has("requestReplyId")) return null
                val id = body.opt("id") as? String ?: return null
                val title = body.opt("title") as? String ?: return null
                val text = body.opt("text") as? String ?: return null
                val app = body.opt("appName") as? String ?: return null
                if (id.isBlank() || id.length > 120 || title.isBlank() || title.length > 120 ||
                    text.length > 4000 || app.isBlank() || app.length > 80 ||
                    listOf(id, title, text, app).any { !Charsets.UTF_8.newEncoder().canEncode(it) }) return null
                FluxBasicEvent.Notice(id, title, text, app)
            }
            "kdeconnect.findmyphone.request" -> if (body.length() == 0) FluxBasicEvent.Ring else null
            else -> null
        }
    }.getOrNull()

    fun deliver(packet: JSONObject, paired: Boolean, live: Boolean, playStore: Boolean,
                onEvent: (FluxBasicEvent) -> Unit) {
        if (!paired || !live || playStore) return
        parse(packet)?.let(onEvent)
    }
}
