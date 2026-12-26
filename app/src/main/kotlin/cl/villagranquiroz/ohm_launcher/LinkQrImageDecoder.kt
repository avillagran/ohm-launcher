package cl.villagranquiroz.ohm_launcher

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** Decodes a private system-camera image locally; no browser, upload, or HTTP pairing hop. */
internal object LinkQrImageDecoder {
    fun decode(pixels: IntArray, width: Int, height: Int): String? {
        if (width !in 1..1920 || height !in 1..1920 ||
            width.toLong() * height > 2_097_152L || pixels.size.toLong() != width.toLong() * height) return null
        val luminance = RGBLuminanceSource(width, height, pixels)
        val reader = QRCodeReader()
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(luminance)),
                mapOf(DecodeHintType.TRY_HARDER to true)).text.takeIf {
                it.length <= 2048 && LinkPairQr.hasSupportedPrefix(it)
            }
        } catch (_: com.google.zxing.ReaderException) {
            null
        } finally {
            reader.reset()
        }
    }
}
