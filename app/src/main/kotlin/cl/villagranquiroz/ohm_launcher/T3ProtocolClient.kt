package cl.villagranquiroz.ohm_launcher

/**
 * Native t3 transport over the pinned lib-t3-rust C ABI (libt3_protocol.a,
 * JNI shim t3jni). One serialized handle; every call is a JSON command
 * (connectBearer/request/disconnect) answered with {"ok":true,"data":...} or
 * {"ok":false,"error":"stable_code"}. Blocking calls run on the t3 executor,
 * never on the main thread. Tokens are never logged.
 */
internal object T3ProtocolClient {
    val nativeAvailable: Boolean

    init {
        nativeAvailable = try {
            System.loadLibrary("t3jni")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: Exception) {
            false
        }
    }

    /** Stable C ABI failure with its machine-readable code (see lib-t3-rust). */
    internal class T3NativeException(val code: String) : Exception("t3 native error: $code")

    private val lock = Any()
    private var handle: Long = 0
    private var connectedBase: String? = null
    private var connectedToken: String? = null

    private external fun create(): Long
    private external fun call(handle: Long, input: ByteArray): ByteArray
    private external fun rawCall(handle: Long, input: ByteArray): Long
    private external fun freeString(pointer: Long)
    private external fun destroy(handle: Long)

    /**
     * One signed GET against the orchestration REST API. [httpBaseUrl] must be
     * the validated endpoint base (http/https, root path). Returns the decoded
     * JSON document re-serialized as text; callers still run it through the
     * bounded decoders. Throws [T3NativeException] on any C ABI failure.
     */
    fun request(httpBaseUrl: String, token: String, method: String, path: String,
        protocolHeader: Boolean): String {
        check(nativeAvailable) { "t3 native transport unavailable" }
        require(httpBaseUrl.length in 1..256 && path.startsWith("/") && path.length <= 1024) {
            "Invalid t3 native request"
        }
        // connectBearer is stateless on the wire (no network I/O); it only
        // validates and stores the credential, so re-issuing it when the
        // endpoint or token changed is cheap and keeps one handle reusable.
        synchronized(lock) {
            if (handle == 0L) handle = create()
            if (httpBaseUrl != connectedBase || token != connectedToken) {
                val connected = invoke(mapOf(
                    "op" to "connectBearer", "httpBaseUrl" to httpBaseUrl, "token" to token))
                if ((connected as? Map<*, *>)?.get("connected") != true) {
                    throw T3NativeException("connect_failed")
                }
                connectedBase = httpBaseUrl
                connectedToken = token
            }
            val data = invoke(mapOf(
                "op" to "request", "method" to method, "path" to path, "protocol" to protocolHeader))
            return LinkQrJsonWriter.encode(data)
        }
    }

    private fun invoke(command: Map<String, Any?>): Any? {
        val input = LinkQrJsonWriter.encode(command).toByteArray(Charsets.UTF_8)
        val response = call(handle, input)
            ?: throw T3NativeException("internal_error")
        val document = try {
            LinkQrStrictJson.parseObject(response.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            throw T3NativeException("internal_error")
        }
        if (document["ok"] == true) return document["data"]
        throw T3NativeException((document["error"] as? String)?.take(64) ?: "unknown")
    }
}
