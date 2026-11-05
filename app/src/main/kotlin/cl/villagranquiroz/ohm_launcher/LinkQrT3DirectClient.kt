package cl.villagranquiroz.ohm_launcher

import android.content.Context
import java.io.EOFException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

/** Direct t3-code connection errors; the UI maps each to an honest state. */
internal sealed class LinkQrT3Exception(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** 401/403: the token was rejected; issue a new one on the PC. */
    class Unauthorized : LinkQrT3Exception("t3 rejected the token")
    /** 2xx without a JSON content type: the SPA fallback answered, not the API. */
    class NotJson : LinkQrT3Exception("t3 answered with a non-JSON page")
    /** Network failure, timeout, or a non-2xx/non-401 status. */
    class Unreachable(cause: Throwable? = null) : LinkQrT3Exception("t3 is unreachable", cause)
    /** JSON parsed but does not match the orchestration contract. */
    class Malformed : LinkQrT3Exception("t3 response is malformed")
}

/** Validated base URL: http or https, literal host, optional port, no credentials/query/fragment. */
internal data class LinkQrT3Endpoint(val base: String) {
    val shellPath get() = "$base/api/orchestration/shell"
    fun boundedPath(id: String): String {
        require(LinkQrT3.validThreadId(id)) { "Invalid t3 thread id" }
        return "$base/api/orchestration/threads/${URLEncoder.encode(id, "UTF-8")}/bounded"
    }

    companion object {
        fun parse(raw: String): LinkQrT3Endpoint? = runCatching {
            val text = raw.trim().trimEnd('/')
            require(text.length in 1..256) { "Invalid t3 base URL" }
            val uri = URI(text)
            require(uri.scheme in setOf("http", "https")) { "Invalid t3 base URL" }
            require(uri.userInfo == null && uri.query == null && uri.fragment == null &&
                (uri.path == null || uri.path.isEmpty() || uri.path == "/")) { "Invalid t3 base URL" }
            val host = uri.host ?: error("Invalid t3 base URL")
            require(host.isNotEmpty() && uri.port in -1..65535) { "Invalid t3 base URL" }
            // Resolve and normalize: explicit default ports are dropped.
            val address = InetAddress.getByName(host)
            require(!address.isLoopbackAddress) { "Invalid t3 base URL" }
            val port = if (uri.port == -1) if (uri.scheme == "https") 443 else LinkQrT3.DEFAULT_PORT else uri.port
            require(port in 1..65535) { "Invalid t3 base URL" }
            val literal = if (':' in host && !host.startsWith('[')) "[$host]" else host
            LinkQrT3Endpoint("${uri.scheme}://$literal:$port")
        }.getOrNull()
    }
}

/** Private, per-app storage for the direct t3 connection. The token is never logged. */
internal class LinkQrT3ConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("ohm_t3_client", Context.MODE_PRIVATE)

    fun endpoint(): LinkQrT3Endpoint? =
        prefs.getString("base_url", null)?.let(LinkQrT3Endpoint::parse)

    fun token(): String? = prefs.getString("token", null)?.takeIf(::validToken)

    fun configured(): Boolean = endpoint() != null && token() != null

    fun save(endpoint: LinkQrT3Endpoint, token: String): Boolean {
        if (!validToken(token)) return false
        return prefs.edit().putString("base_url", endpoint.base).putString("token", token).commit()
    }

    fun clear(): Boolean = prefs.edit().clear().commit()

    companion object {
        fun validToken(token: String): Boolean =
            token.length in 8..2048 && token.none { it.isWhitespace() || it.isISOControl() }
    }
}

internal data class LinkQrT3HttpResponse(val status: Int, val contentType: String?, val body: String)

/**
 * Minimal direct client for the read-only orchestration routes. Production
 * prefers the native lib-t3-rust transport ([T3ProtocolClient]) when the
 * pinned archive was built for the device's ABI; the HttpURLConnection
 * transport is the injectable fallback for unit tests and ABIs without the
 * prebuilt archive. Both transports honor the same bounded decoders.
 */
internal class LinkQrT3DirectClient(
    private val transport: (String, Map<String, String>) -> LinkQrT3HttpResponse = Companion::defaultTransport,
    private val useNative: Boolean = T3ProtocolClient.nativeAvailable,
) {
    fun shell(endpoint: LinkQrT3Endpoint, token: String): Pair<LinkQrT3Status, List<LinkQrT3Thread>> {
        require(LinkQrT3ConfigStore.validToken(token)) { "Invalid t3 token" }
        return try {
            LinkQrT3.parseShell(json(get(endpoint.shellPath, endpoint, token)))
        } catch (error: LinkQrT3Exception) {
            throw error
        } catch (_: Exception) {
            throw LinkQrT3Exception.Malformed()
        }
    }

    fun bounded(endpoint: LinkQrT3Endpoint, token: String, id: String): List<LinkQrT3Message> {
        require(LinkQrT3ConfigStore.validToken(token)) { "Invalid t3 token" }
        val path = endpoint.boundedPath(id)
        return try {
            LinkQrT3.parseBounded(json(get(path, endpoint, token)))
        } catch (error: LinkQrT3Exception) {
            throw error
        } catch (_: Exception) {
            throw LinkQrT3Exception.Malformed()
        }
    }

    /**
     * Web client environment discovery: GET {base}/.well-known/t3/environment
     * with only the Bearer token (no orchestration protocol header). Result
     * feeds the `/{environmentId}/{threadId}` hash route.
     */
    fun environmentId(endpoint: LinkQrT3Endpoint, token: String): String {
        require(LinkQrT3ConfigStore.validToken(token)) { "Invalid t3 token" }
        val document = json(get("${endpoint.base}/.well-known/t3/environment", endpoint, token,
            protocolHeader = false))
        return try {
            val id = document["environmentId"] as? String ?: throw IllegalArgumentException()
            require(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}").matches(id)) { "Invalid t3 environment id" }
            require(document.keys.toSet() == setOf("environmentId")) { "Invalid t3 environment id" }
            id
        } catch (error: LinkQrT3Exception) {
            throw error
        } catch (_: Exception) {
            throw LinkQrT3Exception.Malformed()
        }
    }

    private fun get(url: String, endpoint: LinkQrT3Endpoint, token: String,
        protocolHeader: Boolean = true): LinkQrT3HttpResponse {
        require(LinkQrT3ConfigStore.validToken(token)) { "Invalid t3 token" }
        if (useNative) {
            // The Rust ABI validates status/content-type/encoding itself and
            // returns the decoded document; surface its stable error codes as
            // the same exceptions the HTTP fallback raises. The body still
            // flows through LinkQrStrictJson + the bounded decoders below.
            return try {
                val body = T3ProtocolClient.request(endpoint.base, token, "GET",
                    url.removePrefix(endpoint.base), protocolHeader)
                LinkQrT3HttpResponse(200, "application/json", body)
            } catch (error: T3ProtocolClient.T3NativeException) {
                throw when (error.code) {
                    "unauthorized" -> LinkQrT3Exception.Unauthorized()
                    "not_json" -> LinkQrT3Exception.NotJson()
                    "malformed" -> LinkQrT3Exception.Malformed()
                    else -> LinkQrT3Exception.Unreachable()
                }
            }
        }
        return try {
            transport(url, headers(token, protocolHeader))
        } catch (error: Exception) {
            when (error) {
                is LinkQrT3Exception -> throw error
                is ConnectException, is NoRouteToHostException, is SocketTimeoutException,
                is EOFException, is java.io.IOException -> throw LinkQrT3Exception.Unreachable(error)
                else -> throw error
            }
        }
    }

    private fun headers(token: String, protocolHeader: Boolean): Map<String, String> = buildMap {
        if (protocolHeader) put(LinkQrT3.PROTOCOL_HEADER, LinkQrT3.PROTOCOL_VERSION)
        put("Authorization", "Bearer $token")
        put("Accept", "application/json")
        put("Connection", "close")
    }

    private fun json(response: LinkQrT3HttpResponse): Map<String, Any?> {
        if (response.status == 401 || response.status == 403) throw LinkQrT3Exception.Unauthorized()
        if (response.status !in 200..299) throw LinkQrT3Exception.Unreachable()
        val type = response.contentType?.substringBefore(';')?.trim()?.lowercase()
        if (type != "application/json") throw LinkQrT3Exception.NotJson()
        return try {
            LinkQrStrictJson.parseObject(response.body)
        } catch (_: Exception) {
            throw LinkQrT3Exception.Malformed()
        }
    }

    private companion object {
        const val MAX_RESPONSE_CHARS = 512 * 1024

        fun defaultTransport(url: String, headers: Map<String, String>): LinkQrT3HttpResponse {
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 3_000
                connection.readTimeout = 12_000
                connection.useCaches = false
                connection.instanceFollowRedirects = false
                headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
                // HttpURLConnection adds "Accept-Encoding: gzip" by default but never
                // decompresses; without this the body is gzip garbage and parsing
                // fails (verified against real t3 0.0.46-nightly responses).
                connection.setRequestProperty("Accept-Encoding", "identity")
                val code = connection.responseCode
                val raw = if (code >= 400) connection.errorStream else connection.inputStream
                val stream = when (connection.contentEncoding?.lowercase()) {
                    "gzip" -> raw?.let(::GZIPInputStream)
                    "deflate" -> raw?.let { InflaterInputStream(it) }
                    else -> raw
                }
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }?.take(MAX_RESPONSE_CHARS) ?: ""
                return LinkQrT3HttpResponse(code, connection.contentType, body)
            } finally {
                connection.disconnect()
            }
        }
    }
}
