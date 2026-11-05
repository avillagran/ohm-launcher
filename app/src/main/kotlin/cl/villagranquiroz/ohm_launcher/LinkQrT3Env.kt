package cl.villagranquiroz.ohm_launcher

import java.security.SecureRandom

/**
 * t3 environments: named base URL + token pairs, syncable with Omarchy Link.
 * The PC is the store (`t3.envs` grant on the existing LinkQr mTLS channel);
 * the phone mirrors it and keeps a private local copy for offline display.
 */
internal data class LinkQrT3Environment(val id: String, val name: String,
    val base: LinkQrT3Endpoint, val token: String) {
    init {
        require(ENV_ID.matches(id) && name.isNotEmpty() && name.length <= 64 &&
            LinkQrUnicode.isWellFormed(name) && name.none(Char::isISOControl)) { "Invalid t3 environment" }
        require(LinkQrT3ConfigStore.validToken(token)) { "Invalid t3 token" }
    }

    fun toWire(): Map<String, Any?> = linkedMapOf(
        "id" to id, "name" to name, "base_url" to base.base, "token" to token)

    companion object {
        private val ENV_ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
        const val MAX_ENVIRONMENTS = 16
        private val random = SecureRandom()

        fun newId(): String {
            val bytes = ByteArray(9).also(random::nextBytes)
            return "env-" + bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
        }

        fun fromWire(map: Map<*, *>): LinkQrT3Environment {
            require(map.keys.toSet() == setOf("id", "name", "base_url", "token")) { "Invalid t3 environment" }
            val id = map["id"] as? String ?: throw IllegalArgumentException("Invalid t3 environment")
            val name = map["name"] as? String ?: throw IllegalArgumentException("Invalid t3 environment")
            val base = (map["base_url"] as? String)?.let(LinkQrT3Endpoint::parse) ?: throw IllegalArgumentException("Invalid t3 environment")
            val token = map["token"] as? String ?: throw IllegalArgumentException("Invalid t3 environment")
            return LinkQrT3Environment(id, name, base, token)
        }
    }
}

/** Local JSON mirror (`ohm_t3_envs`) and wire sync documents for environments. */
internal object LinkQrT3EnvJson {
    fun encode(environments: List<LinkQrT3Environment>): String {
        require(environments.size <= LinkQrT3Environment.MAX_ENVIRONMENTS &&
            environments.map { it.id }.distinct().size == environments.size) { "Invalid t3 environment list" }
        return LinkQrJsonWriter.encode(linkedMapOf("environments" to environments.map { it.toWire() }))
    }

    fun decode(text: String): List<LinkQrT3Environment> {
        val root = LinkQrStrictJson.parseObject(text)
        val rows = root["environments"] as? List<*> ?: throw IllegalArgumentException("Invalid t3 environments")
        require(rows.size <= LinkQrT3Environment.MAX_ENVIRONMENTS) { "t3 environment list is unbounded" }
        val parsed = rows.map { LinkQrT3Environment.fromWire(it as? Map<*, *> ?: throw IllegalArgumentException("Invalid t3 environment")) }
        require(parsed.map { it.id }.distinct().size == parsed.size) { "Duplicate t3 environment id" }
        return parsed.toList()
    }

    /** t3.envs.list response -> environments. */
    fun parseListResult(result: Map<String, Any?>): List<LinkQrT3Environment> {
        require(result.keys.toSet() == setOf("environments")) { "Invalid t3 environment list" }
        return decode(LinkQrJsonWriter.encode(result))
    }

    /** t3.envs.upsert response -> single environment. */
    fun parseUpsertResult(result: Map<String, Any?>): LinkQrT3Environment {
        require(result.keys.toSet() == setOf("environment")) { "Invalid t3 environment" }
        return LinkQrT3Environment.fromWire(result["environment"] as? Map<*, *> ?: throw IllegalArgumentException("Invalid t3 environment"))
    }

    fun parseDeleted(result: Map<String, Any?>) {
        require(result.keys.toSet() == setOf("deleted") && result["deleted"] == true) { "Invalid t3 delete" }
    }

    /** Store upsert semantics: replace by id (the new value wins), cap the list. Null = over capacity. */
    fun upserted(environments: List<LinkQrT3Environment>,
        environment: LinkQrT3Environment): List<LinkQrT3Environment>? {
        val next = environments.filterNot { it.id == environment.id } + environment
        return if (next.size > LinkQrT3Environment.MAX_ENVIRONMENTS) null else next
    }

    fun deleted(environments: List<LinkQrT3Environment>, id: String): List<LinkQrT3Environment> =
        environments.filterNot { it.id == id }
}

/** Flat band plan: t3 is all-in-one, so threads render without entering an environment. */
internal enum class LinkQrT3BandState { LOADING, UNAVAILABLE, UNAUTHORIZED, READY }

internal data class LinkQrT3BandSection(
    /** Null for a single environment: its threads render with no header. */
    val environment: LinkQrT3Environment?,
    val state: LinkQrT3BandState,
    val threads: List<LinkQrT3Thread>,
)

internal object LinkQrT3BandPlan {
    fun plan(environments: List<LinkQrT3Environment>,
        loaded: Map<String, List<LinkQrT3Thread>>,
        failed: Set<String>,
        unauthorized: Set<String>): List<LinkQrT3BandSection> {
        require(environments.map { it.id }.distinct().size == environments.size) { "Duplicate t3 environment" }
        val single = environments.size == 1
        return environments.map { environment ->
            val state = when {
                environment.id in unauthorized -> LinkQrT3BandState.UNAUTHORIZED
                environment.id in failed -> LinkQrT3BandState.UNAVAILABLE
                loaded.containsKey(environment.id) -> LinkQrT3BandState.READY
                else -> LinkQrT3BandState.LOADING
            }
            LinkQrT3BandSection(
                environment = if (single) null else environment,
                state = state,
                threads = loaded[environment.id].orEmpty(),
            )
        }
    }
}

/** QR add-environment payload, generated by the PC: {"schema":"ohm.t3env.v1",...}. */
internal object LinkQrT3EnvQr {
    fun parse(text: String): LinkQrT3Environment {
        require(text.length <= 4096) { "Invalid t3 environment QR" }
        val root = LinkQrStrictJson.parseObject(text)
        require(root["schema"] == "ohm.t3env.v1") { "Invalid t3 environment QR" }
        require(root.keys.toSet() == setOf("schema", "name", "base_url", "token")) { "Invalid t3 environment QR" }
        val name = root["name"] as? String ?: throw IllegalArgumentException("Invalid t3 environment QR")
        require(name.isNotEmpty() && name.length <= 64 && LinkQrUnicode.isWellFormed(name) &&
            name.none(Char::isISOControl)) { "Invalid t3 environment name" }
        val base = (root["base_url"] as? String)?.let(LinkQrT3Endpoint::parse) ?: throw IllegalArgumentException("Invalid t3 environment URL")
        val token = root["token"] as? String ?: throw IllegalArgumentException("Invalid t3 environment token")
        require(LinkQrT3ConfigStore.validToken(token)) { "Invalid t3 environment token" }
        return LinkQrT3Environment(LinkQrT3Environment.newId(), name, base, token)
    }
}

/** Wire operations on the existing LinkQr mTLS channel (grant `t3.envs`). */
internal object LinkQrT3EnvOps {
    const val GRANT = "t3.envs"
    const val OP_LIST = "t3.envs.list"
    const val OP_UPSERT = "t3.envs.upsert"
    const val OP_DELETE = "t3.envs.delete"

    fun listParams(): Map<String, Any?> = emptyMap()

    fun upsertParams(environment: LinkQrT3Environment): Map<String, Any?> =
        environment.toWire()

    fun deleteParams(id: String): Map<String, Any?> {
        require(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}").matches(id)) { "Invalid t3 environment id" }
        return mapOf("id" to id)
    }
}
