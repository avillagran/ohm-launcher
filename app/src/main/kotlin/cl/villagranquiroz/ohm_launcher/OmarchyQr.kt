package cl.villagranquiroz.ohm_launcher

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/** Reads pairing credentials locally. Legacy HTTP QR codes are data, never browser URLs. */
internal object OmarchyQrPayload {
    fun nativeUri(value: String): String? {
        if (value.length > 4096) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val native = when {
            uri.scheme.equals("omarchy", true) -> "omarchy" + value.substring(value.indexOf(':'))
            uri.scheme.equals("http", true) && uri.path == "/pair" &&
                uri.userInfo == null && uri.fragment == null ->
                "omarchy://${uri.rawAuthority}?${uri.rawQuery ?: return null}"
            else -> return null
        }
        val peer = OmarchyPeerUri.parse(native) ?: return null
        if (peer.token.isBlank() || !localHost(peer.host)) return null
        return native
    }

    private fun localHost(host: String): Boolean {
        val numbers = host.split('.')
        if (numbers.size == 4 && numbers.all { it.isNotEmpty() && it.all(Char::isDigit) }) {
            val ip = numbers.map { it.toIntOrNull() ?: return false }
            if (ip.any { it !in 0..255 }) return false
            return ip[0] == 10 || ip[0] == 192 && ip[1] == 168 ||
                ip[0] == 172 && ip[1] in 16..31 || ip[0] == 169 && ip[1] == 254
        }
        // Only a numeric IPv6 literal reaches InetAddress: no DNS or Internet lookup.
        if (':' in host && '%' !in host) {
            val address = runCatching { InetAddress.getByName(host) }.getOrNull() as? Inet6Address
                ?: return false
            return address.isLinkLocalAddress || (address.address[0].toInt() and 0xfe) == 0xfc
        }
        return host.endsWith(".local", true) && host.length <= 253 &&
            host.split('.').all { label -> label.isNotEmpty() && label.length <= 63 &&
                label.first().isLetterOrDigit() && label.last().isLetterOrDigit() &&
                label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' } }
    }
}

/** The camera's luma plane stays in memory; no frame is saved or uploaded. */
internal object OmarchyQrDecoder {
    fun decode(luma: ByteArray, width: Int, height: Int, rowStride: Int, pixelStride: Int): String? {
        if (width !in 1..1920 || height !in 1..1920 || width.toLong() * height > 2_097_152 ||
            rowStride <= 0 || pixelStride !in 1..4 || rowStride.toLong() < width.toLong() * pixelStride ||
            (height - 1L) * rowStride + (width - 1L) * pixelStride >= luma.size) return null
        val packed = ByteArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            packed[y * width + x] = luma[y * rowStride + x * pixelStride]
        }
        val source = PlanarYUVLuminanceSource(packed, width, height, 0, 0, width, height, false)
        val reader = QRCodeReader()
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true)).text
        } catch (_: com.google.zxing.ReaderException) {
            null
        } finally {
            reader.reset()
        }
    }
}
