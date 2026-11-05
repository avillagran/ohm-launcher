package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

data class HerdrConfigurationDraft(val draftId: String, val name: String, val color: String, val revision: Long)

class HerdrConfigurationDraftStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    @Synchronized fun listDrafts(): List<HerdrConfigurationDraft> = read()
    @Synchronized fun saveDraft(draftId: String?, name: String, color: String): HerdrConfigurationDraft {
        validate(name, color)
        val rows = read().toMutableList()
        val existing = if (draftId == null) null else rows.find { it.draftId == draftId } ?: throw IllegalArgumentException("Unknown draft ID")
        val result = if (existing == null) {
            require(rows.size < MAX_DRAFTS) { "Draft limit reached" }
            HerdrConfigurationDraft(UUID.randomUUID().toString(), name, color, 1)
        } else if (existing.name == name && existing.color == color) existing
        else existing.copy(name = name, color = color, revision = Math.addExact(existing.revision, 1))
        if (result != existing) {
            if (existing != null) rows[rows.indexOf(existing)] = result else rows.add(result)
            write(rows)
        }
        return result
    }
    @Synchronized fun deleteDraft(draftId: String) {
        val rows = read().toMutableList()
        require(rows.any { it.draftId == draftId }) { "Unknown draft ID" }
        rows.removeAll { it.draftId == draftId }; write(rows)
    }
    private fun validate(name: String, color: String) {
        require(name.codePointCount(0, name.length) in 1..60 && name.any { !it.isWhitespace() }) { "Invalid name" }
        require(name.none { it.isISOControl() }) { "Control characters are not allowed" }
        require(COLOR.matches(color)) { "Color must be #RRGGBB" }
    }
    private fun read(): List<HerdrConfigurationDraft> {
        val raw = prefs.getString(DOCUMENT_KEY, null) ?: return emptyList()
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Draft document exceeds limit" }
        try {
            val root = JSONObject(raw)
            require(root.keys().asSequence().toSet() == setOf("schema", "drafts"))
            require(root.get("schema") is Int && root.getInt("schema") == SCHEMA)
            val array = root.get("drafts") as? JSONArray ?: throw IllegalArgumentException("Invalid drafts")
            require(array.length() <= MAX_DRAFTS)
            val rows = (0 until array.length()).map { i ->
                val obj = array.get(i) as? JSONObject ?: throw IllegalArgumentException("Invalid draft")
                require(obj.keys().asSequence().toSet() == setOf("draftId", "name", "color", "revision"))
                val id = obj.get("draftId") as? String ?: throw IllegalArgumentException("Invalid ID")
                val name = obj.get("name") as? String ?: throw IllegalArgumentException("Invalid name")
                val color = obj.get("color") as? String ?: throw IllegalArgumentException("Invalid color")
                val rev = obj.get("revision") as? Int ?: throw IllegalArgumentException("Invalid revision")
                require(UUID_PATTERN.matches(id) && rev > 0); validate(name, color)
                HerdrConfigurationDraft(id, name, color, rev.toLong())
            }
            require(rows.map { it.draftId }.distinct().size == rows.size)
            return rows
        } catch (e: Exception) { throw IllegalStateException("Corrupt Herdr configuration drafts", e) }
    }
    private fun write(rows: List<HerdrConfigurationDraft>) {
        val array = JSONArray()
        rows.forEach { array.put(JSONObject().put("draftId", it.draftId).put("name", it.name).put("color", it.color).put("revision", it.revision)) }
        val document = JSONObject().put("schema", SCHEMA).put("drafts", array).toString()
        if (document.toByteArray(Charsets.UTF_8).size > MAX_BYTES) throw IllegalArgumentException("Draft document exceeds limit")
        if (!prefs.edit().putString(DOCUMENT_KEY, document).commit()) throw IOException("Could not commit Herdr drafts")
    }
    companion object {
        const val PREFERENCES = "ohm_herdr_configuration_v1"
        private const val DOCUMENT_KEY = "document"
        private const val SCHEMA = 1
        private const val MAX_DRAFTS = 32
        private const val MAX_BYTES = 64 * 1024
        private val COLOR = Regex("#[0-9A-Fa-f]{6}")
        private val UUID_PATTERN = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    }
}
