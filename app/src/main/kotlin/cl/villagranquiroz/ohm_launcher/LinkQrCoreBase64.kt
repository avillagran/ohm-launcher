package cl.villagranquiroz.ohm_launcher

/** API-24-safe canonical unpadded base64url codec. */
internal object LinkQrBase64Url {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private val inverse = IntArray(128) { -1 }.also { table -> ALPHABET.forEachIndexed { i, c -> table[c.code] = i } }

    fun decode(text: String): ByteArray {
        require(text.isNotEmpty() && text.length <= 4096 && text.length % 4 != 1) { "Invalid QR base64url" }
        val out = ByteArray((text.length * 3) / 4)
        var accumulator = 0
        var bits = 0
        var at = 0
        text.forEach { char ->
            require(char.code < inverse.size && inverse[char.code] >= 0) { "Invalid QR base64url" }
            accumulator = (accumulator shl 6) or inverse[char.code]
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[at++] = (accumulator shr bits).toByte()
                accumulator = accumulator and ((1 shl bits) - 1)
            }
        }
        require(accumulator == 0 && at == out.size) { "Non-canonical QR base64url" }
        return out
    }

    fun encode(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val a = bytes[i++].toInt() and 0xff
            val hasB = i < bytes.size
            val b = if (hasB) bytes[i++].toInt() and 0xff else 0
            val hasC = i < bytes.size
            val c = if (hasC) bytes[i++].toInt() and 0xff else 0
            out.append(ALPHABET[a ushr 2])
            out.append(ALPHABET[((a and 3) shl 4) or (b ushr 4)])
            if (hasB) out.append(ALPHABET[((b and 15) shl 2) or (c ushr 6)])
            if (hasC) out.append(ALPHABET[c and 63])
        }
        return out.toString()
    }
}

/** RFC 4648 base32: upper case, no padding, canonical. Fits the QR alphanumeric mode. */
internal object LinkQrBase32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun decode(text: String): ByteArray {
        require(text.length in 1..1024 && text.length % 8 !in setOf(1, 3, 6)) { "Invalid QR base32" }
        val out = ByteArray(text.length * 5 / 8)
        var accumulator = 0
        var bits = 0
        var at = 0
        for (char in text) {
            val value = ALPHABET.indexOf(char)
            require(value >= 0) { "Invalid QR base32" }
            accumulator = (accumulator shl 5) or value
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out[at++] = (accumulator shr bits).toByte()
                accumulator = accumulator and ((1 shl bits) - 1)
            }
        }
        require(accumulator == 0) { "Non-canonical QR base32" }
        return out
    }
}
