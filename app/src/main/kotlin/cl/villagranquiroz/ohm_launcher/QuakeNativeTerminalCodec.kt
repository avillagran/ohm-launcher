package cl.villagranquiroz.ohm_launcher

import android.util.Base64
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Native Herdr protected CLI stdout records, not the legacy Flux or preview schema.
 * Field contract comes from herdr/src/client/protected_session.rs::flush_frames.
 * Parsing never authenticates a source, grants control or confirms physical rendering.
 */
internal sealed class QuakeNativeTerminalRecord {
    data class Frame(val sequence: BigInteger, val columns: Int, val rows: Int,
        val full: Boolean, val bytes: ByteArray, val wireSha256: String) : QuakeNativeTerminalRecord()
    data class Receipt(val sequence: BigInteger, val status: String) : QuakeNativeTerminalRecord()
    data class Closed(val status: String) : QuakeNativeTerminalRecord()
}

internal object QuakeNativeTerminalCodec {
    private val unsignedMaximum = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE)
    private const val MAX_ANSI_BYTES = 131_072

    fun decode(line: ByteArray): QuakeNativeTerminalRecord {
        require(line.size in 1..LinkQrProtocol.MAX_FRAME_BYTES) { "Invalid native terminal record size" }
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(line)).toString()
        val fields = LinkQrStrictJson.parseObject(text)
        when (fields["type"]) {
            "terminal.receipt" -> {
                require(fields.keys == setOf("type", "status", "sequence")) { "Invalid native terminal receipt" }
                val status = fields["status"] as? String
                require(status == "pty_written" || status == "viewport_confirmed") { "Invalid native receipt status" }
                val raw = fields["sequence"] as? String ?: throw IllegalArgumentException("Invalid native receipt sequence")
                return QuakeNativeTerminalRecord.Receipt(unsignedSequence(raw), status!!)
            }
            "terminal.closed" -> {
                require(fields.keys == setOf("type", "status")) { "Invalid native terminal close" }
                val status = fields["status"] as? String
                require(status == "quarantined" || status == "awaiting_owner_handback") { "Invalid native close status" }
                return QuakeNativeTerminalRecord.Closed(status!!)
            }
        }
        require(fields.keys == setOf("type", "seq", "encoding", "width", "height", "full", "bytes") &&
            fields["type"] == "terminal.frame" && fields["encoding"] == "ansi") { "Invalid native terminal frame" }
        val rawSequence = (fields["seq"] as? LinkQrStrictJson.NumberToken)?.raw
            ?: throw IllegalArgumentException("Invalid native frame sequence")
        val sequence = unsignedSequence(rawSequence)
        fun geometry(key: String, maximum: Int): Int {
            val raw = (fields[key] as? LinkQrStrictJson.NumberToken)?.raw
                ?: throw IllegalArgumentException("Invalid native frame geometry")
            require(raw.matches(Regex("[1-9][0-9]{0,2}"))) { "Invalid native frame geometry" }
            return raw.toInt().also { require(it in 2..maximum) { "Invalid native frame geometry" } }
        }
        val columns = geometry("width", 500)
        val rows = geometry("height", 200)
        val full = fields["full"] as? Boolean ?: throw IllegalArgumentException("Invalid native frame mode")
        val encoded = fields["bytes"] as? String ?: throw IllegalArgumentException("Invalid native frame bytes")
        require(encoded.length <= ((MAX_ANSI_BYTES + 2) / 3) * 4) { "Native frame bytes exceed limit" }
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        require(bytes.size <= MAX_ANSI_BYTES && Base64.encodeToString(bytes, Base64.NO_WRAP) == encoded) {
            "Non-canonical native frame bytes"
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(line).joinToString("") { "%02x".format(it) }
        return QuakeNativeTerminalRecord.Frame(sequence, columns, rows, full, bytes, digest)
    }

    private fun unsignedSequence(raw: String): BigInteger {
        require(raw.matches(Regex("[1-9][0-9]{0,19}"))) { "Invalid native frame sequence" }
        return BigInteger(raw).also { require(it <= unsignedMaximum) { "Native sequence overflow" } }
    }
}
