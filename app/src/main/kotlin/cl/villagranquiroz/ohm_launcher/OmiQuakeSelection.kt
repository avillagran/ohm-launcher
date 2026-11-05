package cl.villagranquiroz.ohm_launcher

import android.content.Context
import org.json.JSONObject

/** Shared Omi presentation selection, never credentials, consent or terminal-write authority. */
internal class OmiQuakeSelection(context: Context) {
    private val preferences = context.getSharedPreferences("omi_quake_selection", Context.MODE_PRIVATE)

    fun hasRemoteSelection(): Boolean = preferences.getString("kind", null) == "link"

    fun rememberPhone(): Boolean = preferences.edit().putString("kind", "phone").remove("target").commit()

    fun remember(record: LinkQrPeerRecord, agent: LinkQrHerdrAgent): Boolean {
        val target = JSONObject().apply {
            put("desktop", record.desktopId)
            put("server_pin", record.serverPin)
            put("client_pin", record.clientPin)
            put("instance", agent.instance)
            put("session", agent.session)
            put("agent", agent.key)
            put("owner", agent.owner)
        }
        return preferences.edit().putString("kind", "link").putString("target", target.toString()).commit()
    }

    /** Resolve only against a freshly authenticated catalog, not the persisted phone-supplied IDs. */
    fun resolve(record: LinkQrPeerRecord, catalog: List<LinkQrHerdrInstance>): LinkQrHerdrAgent? {
        if (!hasRemoteSelection()) return null
        return runCatching {
            val raw = preferences.getString("target", null)?.takeIf { it.length <= 4096 } ?: return null
            val target = JSONObject(raw)
            if (target.getString("desktop") != record.desktopId || target.getString("server_pin") != record.serverPin ||
                target.getString("client_pin") != record.clientPin) return null
            val instance = catalog.singleOrNull {
                it.id == target.getString("instance") && it.session == target.getString("session") &&
                    it.online && !it.dirty && !it.gap
            } ?: return null
            instance.agents.singleOrNull {
                it.key == target.getString("agent") && it.owner == target.getString("owner")
            }
        }.getOrNull()
    }
}
