package cl.villagranquiroz.ohm_launcher

import android.content.Context

/**
 * Private local mirror of the t3 environment list. The PC (via the `t3.envs`
 * Link grant) is the store; this copy keeps the band and panel usable offline
 * and holds edits until they can be synced. Tokens are never logged.
 */
internal class LinkQrT3EnvStore(context: Context) {
    private val prefs = context.getSharedPreferences("ohm_t3_envs", Context.MODE_PRIVATE)
    private val legacy = context.getSharedPreferences("ohm_t3_client", Context.MODE_PRIVATE)

    @Synchronized
    fun list(): List<LinkQrT3Environment> {
        migrateLocked()
        val text = prefs.getString("environments_json", null) ?: return emptyList()
        return runCatching { LinkQrT3EnvJson.decode(text) }.getOrDefault(emptyList())
    }

    @Synchronized
    fun upsert(environment: LinkQrT3Environment): Boolean {
        migrateLocked()
        val next = LinkQrT3EnvJson.upserted(list(), environment) ?: return false
        return prefs.edit().putString("environments_json", LinkQrT3EnvJson.encode(next)).commit()
    }

    @Synchronized
    fun delete(id: String): Boolean {
        migrateLocked()
        val next = LinkQrT3EnvJson.deleted(list(), id)
        return prefs.edit().putString("environments_json", LinkQrT3EnvJson.encode(next)).commit()
    }

    /** First sync: the PC copy replaces the local mirror wholesale. */
    @Synchronized
    fun replaceAll(environments: List<LinkQrT3Environment>): Boolean {
        require(environments.size <= LinkQrT3Environment.MAX_ENVIRONMENTS) { "Invalid t3 environment list" }
        return prefs.edit().putString("environments_json", LinkQrT3EnvJson.encode(environments)).commit()
    }

    @Synchronized
    fun clear(): Boolean = prefs.edit().clear().commit()

    /** One-time conversion of the previous single url+token config into one environment. */
    private fun migrateLocked() {
        if (prefs.contains("environments_json")) return
        val base = legacy.getString("base_url", null)?.let(LinkQrT3Endpoint::parse)
        val token = legacy.getString("token", null)?.takeIf(LinkQrT3ConfigStore::validToken)
        if (base != null && token != null) {
            val env = LinkQrT3Environment(LinkQrT3Environment.newId(), "Default", base, token)
            prefs.edit().putString("environments_json", LinkQrT3EnvJson.encode(listOf(env))).commit()
        }
        legacy.edit().clear().commit()
    }
}
