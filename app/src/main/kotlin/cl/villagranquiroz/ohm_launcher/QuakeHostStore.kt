package cl.villagranquiroz.ohm_launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** Private endpoint metadata only. Saving a host grants no SSH, Link or Herdr authority. */
data class QuakeSavedHost(val id: String, val name: String, val endpoint: QuakeSshHost)

class QuakeHostStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    @Synchronized fun list(): List<QuakeSavedHost> = read()

    @Synchronized fun save(name: String, endpoint: QuakeSshHost): QuakeSavedHost {
        validateName(name)
        val rows = read().toMutableList()
        val previous = rows.firstOrNull { it.endpoint == endpoint }
        if (previous == null) require(rows.size < MAX_HOSTS) { "Too many saved SSH hosts" }
        val result = QuakeSavedHost(previous?.id ?: UUID.randomUUID().toString(), name, endpoint)
        if (result == previous) return previous
        if (previous != null) rows[rows.indexOf(previous)] = result else rows.add(result)
        write(rows)
        return result
    }

    @Synchronized fun delete(id: String) {
        val rows = read()
        require(rows.any { it.id == id }) { "Unknown SSH host" }
        write(rows.filterNot { it.id == id })
    }

    private fun read(): List<QuakeSavedHost> {
        val document = preferences.getString("document", null) ?: return emptyList()
        try {
            require(document.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
            val root = JSONObject(document)
            require(root.keys().asSequence().toSet() == setOf("schema", "hosts") && root.get("schema") == 1)
            val array = root.get("hosts") as? JSONArray ?: throw IllegalArgumentException("Invalid hosts")
            require(array.length() <= MAX_HOSTS)
            val rows = (0 until array.length()).map { index ->
                val row = array.get(index) as? JSONObject ?: throw IllegalArgumentException("Invalid host")
                require(row.keys().asSequence().toSet() == setOf("id", "name", "host", "user", "port", "mode"))
                val id = row.get("id") as? String ?: throw IllegalArgumentException("Invalid host ID")
                require(id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")))
                val name = row.get("name") as? String ?: throw IllegalArgumentException("Invalid host name")
                validateName(name)
                val host = row.get("host") as? String ?: throw IllegalArgumentException("Invalid host")
                val user = row.get("user") as? String ?: throw IllegalArgumentException("Invalid user")
                val port = row.get("port") as? Int ?: throw IllegalArgumentException("Invalid port")
                val mode = QuakeSshMode.valueOf(row.get("mode") as? String ?: "")
                QuakeSavedHost(id, name, QuakeSshHost(host, user, port, mode))
            }
            require(rows.map { it.id }.distinct().size == rows.size && rows.map { it.endpoint }.distinct().size == rows.size)
            return rows
        } catch (error: Exception) { throw IllegalStateException("Invalid saved SSH hosts; existing data was preserved", error) }
    }

    private fun write(rows: List<QuakeSavedHost>) {
        val array = JSONArray()
        rows.forEach { row -> array.put(JSONObject().put("id", row.id).put("name", row.name)
            .put("host", row.endpoint.host).put("user", row.endpoint.user).put("port", row.endpoint.port)
            .put("mode", row.endpoint.mode.name)) }
        val document = JSONObject().put("schema", 1).put("hosts", array).toString()
        require(document.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        if (!preferences.edit().putString("document", document).commit()) throw IOException("SSH host metadata was not committed")
    }

    private fun validateName(name: String) {
        require(name.codePointCount(0, name.length) in 1..80 && name.any { !it.isWhitespace() } && name.none(Char::isISOControl)) {
            "Invalid SSH host name"
        }
    }

    companion object {
        const val PREFERENCES = "ohm_quake_hosts_v1"
        private const val MAX_HOSTS = 32
        private const val MAX_BYTES = 64 * 1024
    }
}
