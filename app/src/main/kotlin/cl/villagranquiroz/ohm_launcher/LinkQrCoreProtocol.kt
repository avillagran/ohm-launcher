package cl.villagranquiroz.ohm_launcher

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID

internal data class LinkQrRequest(val id: String, val operation: String, val params: Map<String, Any?>)
internal data class LinkQrResponse(val id: String, val ok: Boolean, val result: Map<String, Any?>, val error: String?)

internal object LinkQrControlParams {
    const val MAX_INPUT_BYTES = 4_096
    private val canonicalStandardBase64 = Regex("(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?")

    fun control(op: String, params: Map<String, Any?>) {
        fun exact(vararg keys: String) = require(params.keys == keys.toSet()) { "Invalid Link parameters" }
        when (op) {
            "herdr.control.start" -> {
                exact("instance", "session", "agent", "cols", "rows")
                require((params["instance"] as? String)?.matches(Regex("[0-9a-f]{32}")) == true &&
                    (params["agent"] as? String)?.matches(Regex("[0-9a-f]{32}")) == true) { "Invalid Herdr target" }
                val session = params["session"] as? String
                require(session != null && LinkQrUnicode.isWellFormed(session) &&
                    LinkQrUnicode.codePointCount(session) in 1..256 && session.none(Char::isISOControl)) { "Invalid Herdr source session" }
                require(params["cols"] is Int && params["cols"] as Int in 2..500 &&
                    params["rows"] is Int && params["rows"] as Int in 2..200) { "Invalid native terminal geometry" }
            }
            "herdr.control.release" -> {
                exact("stream")
                require((params["stream"] as? String)?.let(LinkQrProtocol::isUuidV4) == true) { "Invalid native terminal stream" }
            }
            "herdr.control.step" -> {
                val action = params["action"] as? String
                when (action) {
                    "poll" -> {
                        exact("stream", "action")
                        require((params["stream"] as? String)?.let(LinkQrProtocol::isUuidV4) == true) { "Invalid native terminal stream" }
                    }
                    "confirm" -> {
                        exact("stream", "action", "sequence", "sha256")
                        require((params["stream"] as? String)?.let(LinkQrProtocol::isUuidV4) == true &&
                            (params["sequence"] as? String)?.let(::canonicalSequence) == true &&
                            (params["sha256"] as? String)?.matches(Regex("[0-9a-f]{64}")) == true) { "Invalid native frame confirmation" }
                    }
                    "input" -> {
                        exact("stream", "action", "bytes")
                        val encoded = params["bytes"] as? String
                        require((params["stream"] as? String)?.let(LinkQrProtocol::isUuidV4) == true && encoded != null &&
                            encoded.length in 4..(((MAX_INPUT_BYTES + 2) / 3) * 4) &&
                            canonicalStandardBase64.matches(encoded) && encoded.length % 4 == 0) { "Invalid native terminal input" }
                        val decoded = LinkQrStandardBase64.decode(encoded)
                        require(decoded.isNotEmpty() && decoded.size <= MAX_INPUT_BYTES &&
                            LinkQrStandardBase64.encodeUnchecked(decoded) == encoded) { "Invalid native terminal input" }
                    }
                    else -> throw IllegalArgumentException("Invalid native terminal action")
                }
            }
            else -> throw IllegalArgumentException("Unsupported Link operation")
        }
    }

    private fun canonicalSequence(raw: String): Boolean = raw.matches(Regex("[1-9][0-9]{0,19}")) &&
        raw.toBigIntegerOrNull()?.let { it <= java.math.BigInteger.ONE.shiftLeft(64).subtract(java.math.BigInteger.ONE) } == true
}

/** API-24-safe canonical padded standard base64 for Link control payloads. */
internal object LinkQrStandardBase64 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val inverse = IntArray(128) { -1 }.also { table -> ALPHABET.forEachIndexed { i, c -> table[c.code] = i } }

    fun decode(text: String, maxDecodedBytes: Int = LinkQrControlParams.MAX_INPUT_BYTES): ByteArray {
        require(maxDecodedBytes in 1..LinkQrProtocol.MAX_FRAME_BYTES) { "Invalid Link payload bound" }
        require(text.isNotEmpty() && text.length % 4 == 0 && text.length <= ((maxDecodedBytes + 2) / 3) * 4 + 4 &&
            text.all { it.code < inverse.size && (inverse[it.code] >= 0 || it == '=') }) { "Invalid Link base64" }
        val padding = if (text.endsWith("==")) 2 else if (text.endsWith('=')) 1 else 0
        require(padding == 0 || text.length >= 4) { "Invalid Link base64" }
        require(text.dropLast(padding).indexOf('=') < 0) { "Invalid Link base64" }
        val out = ByteArray(text.length / 4 * 3 - padding)
        var accumulator = 0
        var bits = 0
        var at = 0
        text.forEachIndexed { index, char ->
            if (char != '=') {
                accumulator = (accumulator shl 6) or inverse[char.code]
                bits += 6
                if (bits >= 8) {
                    bits -= 8
                    if (at < out.size) out[at++] = (accumulator shr bits).toByte()
                    accumulator = accumulator and ((1 shl bits) - 1)
                }
            }
        }
        require(at == out.size && out.size in 1..maxDecodedBytes) { "Invalid Link base64" }
        return out
    }

    fun encode(bytes: ByteArray): String {
        require(bytes.size in 1..LinkQrControlParams.MAX_INPUT_BYTES) { "Invalid Link payload" }
        return encodeUnchecked(bytes)
    }

    /** Validates canonical shape but is intentionally usable for the codec round trip. */
    internal fun encodeUnchecked(bytes: ByteArray): String {
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val a = bytes[i++].toInt() and 0xff
            val hasB = i < bytes.size
            val b = if (hasB) bytes[i++].toInt() and 0xff else 0
            val hasC = i < bytes.size
            val c = if (hasC) bytes[i++].toInt() and 0xff else 0
            out.append(ALPHABET[a ushr 2])
            out.append(ALPHABET[((a and 3) shl 4) or (b ushr 4)])
            out.append(if (hasB) ALPHABET[((b and 15) shl 2) or (c ushr 6)] else '=')
            out.append(if (hasC) ALPHABET[c and 63] else '=')
        }
        return out.toString()
    }
}

internal object LinkQrProtocol {
    const val MAX_FRAME_BYTES = 262_144
    private val uuidV4 = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    private val grants = setOf("themes.read", "themes.write", "herdr.read", LinkQrT3EnvOps.GRANT)
    private val operations = setOf("pair.begin", "pair.status", "link.status", "link.endpoints", "link.forget", "themes.catalog", "themes.asset", "themes.select", "herdr.catalog", "herdr.preview",
        "herdr.control.start", "herdr.control.step", "herdr.control.release",
        LinkQrT3EnvOps.OP_LIST, LinkQrT3EnvOps.OP_UPSERT, LinkQrT3EnvOps.OP_DELETE)

    fun isUuidV4(value: String): Boolean = uuidV4.matches(value)

    fun request(operation: String, params: Map<String, Any?>, id: String = UUID.randomUUID().toString()): LinkQrRequest {
        require(isUuidV4(id)) { "Invalid request identifier" }
        require(operation in operations) { "Unsupported Link operation" }
        validateParams(operation, params)
        return LinkQrRequest(id, operation, params.toMap())
    }

    fun validateParams(operation: String, params: Map<String, Any?>) {
        fun exact(vararg keys: String) = require(params.keys == keys.toSet()) { "Invalid Link parameters" }
        when (operation) {
            "pair.begin" -> {
                exact("ticket", "secret", "name", "grants")
                require((params["ticket"] as? String)?.matches(Regex("[0-9a-f]{32}")) == true) { "Invalid Link parameters" }
                val secret = params["secret"] as? CharArray
                require(secret != null && secret.size == 64 && secret.all { it in '0'..'9' || it in 'a'..'f' }) {
                    "Invalid Link parameters"
                }
                val name = params["name"] as? String
                require(name != null && LinkQrUnicode.isWellFormed(name) && LinkQrUnicode.codePointCount(name) in 1..80 &&
                    name.none { it.isISOControl() }) { "Invalid Link parameters" }
                val requested = params["grants"] as? List<*>
                require(requested != null && requested.size == requested.toSet().size && requested.all { it is String && it in grants }) { "Invalid Link parameters" }
            }
            "pair.status" -> {
                exact("attempt")
                require((params["attempt"] as? String)?.matches(Regex("[0-9a-f]{32}")) == true) { "Invalid Link parameters" }
            }
            "herdr.preview" -> {
                exact("instance", "session", "agent")
                require((params["instance"] as? String)?.matches(Regex("[0-9a-f]{32}")) == true &&
                    (params["agent"] as? String)?.matches(Regex("[0-9a-f]{32}")) == true) { "Invalid Herdr target" }
                val session = params["session"] as? String
                require(session != null && session.length in 1..256 && LinkQrUnicode.isWellFormed(session) &&
                    session.none(Char::isISOControl)) { "Invalid Herdr source session" }
            }
            "herdr.control.start", "herdr.control.step", "herdr.control.release" -> LinkQrControlParams.control(operation, params)
            "link.status", "link.endpoints", "link.forget", "themes.catalog", "herdr.catalog" -> exact()
            LinkQrT3EnvOps.OP_LIST -> exact()
            LinkQrT3EnvOps.OP_UPSERT -> {
                require(params.keys in setOf(setOf("name", "base_url", "token"),
                    setOf("id", "name", "base_url", "token"))) { "Invalid Link parameters" }
                val name = params["name"] as? String
                require(name != null && LinkQrUnicode.isWellFormed(name) &&
                    LinkQrUnicode.codePointCount(name) in 1..64 && name.none(Char::isISOControl)) { "Invalid t3 environment name" }
                require((params["base_url"] as? String)?.let(LinkQrT3Endpoint::parse) != null) { "Invalid t3 environment URL" }
                require((params["token"] as? String)?.let(LinkQrT3ConfigStore::validToken) == true) { "Invalid t3 environment token" }
                params["id"]?.let { require((it as? String)?.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")) == true) { "Invalid t3 environment id" } }
            }
            LinkQrT3EnvOps.OP_DELETE -> {
                exact("id")
                require((params["id"] as? String)?.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")) == true) { "Invalid t3 environment id" }
            }
            "themes.asset" -> {
                exact("sha256", "offset", "length")
                require((params["sha256"] as? String)?.matches(Regex("[0-9a-f]{64}")) == true) { "Invalid Link parameters" }
                require((params["offset"] as? Int ?: -1) >= 0 && (params["length"] as? Int ?: -1) in 1..65_536) { "Invalid Link parameters" }
            }
            "themes.select" -> {
                exact("id", "action_id")
                require((params["id"] as? String)?.matches(Regex("[a-z0-9][a-z0-9-]{0,79}")) == true) { "Invalid Link parameters" }
                require((params["action_id"] as? String)?.let(::isUuidV4) == true) { "Invalid Link parameters" }
            }
            else -> throw IllegalArgumentException("Unsupported Link operation")
        }
    }
}

internal object LinkQrFrameCodec {
    private val safeErrorCode = Regex("[a-z][a-z0-9_]{0,63}")
    fun write(output: OutputStream, json: ByteArray, beforeWrite: (() -> Unit)? = null) {
        require(json.size in 1..LinkQrProtocol.MAX_FRAME_BYTES) { "Invalid Link frame length" }
        beforeWrite?.invoke()
        output.write(ByteBuffer.allocate(4).putInt(json.size).array())
        beforeWrite?.invoke()
        output.write(json)
        beforeWrite?.invoke()
        output.flush()
    }

    fun read(
        input: InputStream,
        expectedId: String,
        beforeRead: (() -> Unit)? = null,
        onBytesRead: ((Int) -> Unit)? = null
    ): LinkQrResponse {
        val header = ByteArray(4)
        readFully(input, header, beforeRead, onBytesRead)
        val length = ByteBuffer.wrap(header).int
        require(length in 1..LinkQrProtocol.MAX_FRAME_BYTES) { "Invalid Link frame length" }
        val body = ByteArray(length)
        readFully(input, body, beforeRead, onBytesRead)
        return decodeResponse(body, expectedId)
    }

    fun decodeResponse(body: ByteArray, expectedId: String): LinkQrResponse {
        require(body.size in 1..LinkQrProtocol.MAX_FRAME_BYTES && LinkQrProtocol.isUuidV4(expectedId)) { "Invalid Link response" }
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString()
        } catch (_: Exception) { throw IllegalArgumentException("Invalid Link response") }
        val fields = LinkQrStrictJson.parseObject(text)
        require((fields["v"] as? LinkQrStrictJson.NumberToken)?.raw == "1") { "Invalid Link response" }
        val id = fields["id"] as? String
        require(id != null && LinkQrProtocol.isUuidV4(id) && id == expectedId) { "Mismatched Link response" }
        val ok = fields["ok"] as? Boolean ?: throw IllegalArgumentException("Invalid Link response")
        if (ok) {
            require(fields.keys == setOf("v", "id", "ok", "result")) { "Invalid Link response" }
            val result = fields["result"] as? Map<*, *> ?: throw IllegalArgumentException("Invalid Link response")
            return LinkQrResponse(id, true, stringKeyMap(result), null)
        }
        require(fields.keys == setOf("v", "id", "ok", "error")) { "Invalid Link response" }
        val error = fields["error"] as? String ?: throw IllegalArgumentException("Invalid Link response")
        require(safeErrorCode.matches(error)) { "Invalid Link response" }
        return LinkQrResponse(id, false, emptyMap(), error)
    }

    fun encodeRequest(request: LinkQrRequest): ByteArray {
        require(LinkQrProtocol.isUuidV4(request.id)) { "Invalid request identifier" }
        LinkQrProtocol.validateParams(request.operation, request.params)
        return LinkQrJsonWriter.encode(linkedMapOf("v" to 1, "id" to request.id, "op" to request.operation, "params" to request.params)).toByteArray(Charsets.UTF_8).also {
            require(it.size in 1..LinkQrProtocol.MAX_FRAME_BYTES) { "Invalid Link frame length" }
        }
    }

    private fun readFully(
        input: InputStream,
        bytes: ByteArray,
        beforeRead: (() -> Unit)?,
        onBytesRead: ((Int) -> Unit)?
    ) {
        var offset = 0
        while (offset < bytes.size) {
            beforeRead?.invoke()
            val count = input.read(bytes, offset, bytes.size - offset)
            if (count < 0) throw EOFException("Truncated Link frame")
            if (count > 0) {
                offset += count
                onBytesRead?.invoke(count)
            }
        }
    }

    private fun stringKeyMap(input: Map<*, *>): Map<String, Any?> {
        require(input.keys.all { it is String }) { "Invalid Link response" }
        @Suppress("UNCHECKED_CAST")
        return input as Map<String, Any?>
    }
}

internal object LinkQrJsonWriter {
    fun encode(value: Any?): String = buildString { appendValue(this, value, 0) }

    private fun appendValue(out: StringBuilder, value: Any?, depth: Int) {
        require(depth <= 16) { "Invalid Link JSON" }
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(if (value) "true" else "false")
            is Int, is Long -> out.append(value.toString())
            is String -> appendString(out, value)
            is CharArray -> appendCharArray(out, value)
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { i, item -> if (i > 0) out.append(','); appendValue(out, item, depth + 1) }
                out.append(']')
            }
            is Map<*, *> -> {
                require(value.keys.all { it is String }) { "Invalid Link JSON" }
                out.append('{')
                value.entries.sortedBy { it.key as String }.forEachIndexed { i, entry ->
                    if (i > 0) out.append(',')
                    appendString(out, entry.key as String); out.append(':'); appendValue(out, entry.value, depth + 1)
                }
                out.append('}')
            }
            else -> throw IllegalArgumentException("Invalid Link JSON value")
        }
    }

    private fun appendString(out: StringBuilder, value: String) {
        require(LinkQrUnicode.isWellFormed(value)) { "Invalid Link JSON string" }
        appendQuoted(out) { value.forEach { appendEscaped(out, it) } }
    }

    private fun appendCharArray(out: StringBuilder, value: CharArray) {
        require(LinkQrUnicode.isWellFormed(value)) { "Invalid Link JSON string" }
        appendQuoted(out) { value.forEach { appendEscaped(out, it) } }
    }

    private fun appendQuoted(out: StringBuilder, writeChars: () -> Unit) {
        out.append('"'); writeChars(); out.append('"')
    }

    private fun appendEscaped(out: StringBuilder, char: Char) {
        when (char) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\b' -> out.append("\\b")
            '\u000c' -> out.append("\\f")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (char < ' ') out.append("\\u%04x".format(char.code)) else out.append(char)
        }
    }
}
