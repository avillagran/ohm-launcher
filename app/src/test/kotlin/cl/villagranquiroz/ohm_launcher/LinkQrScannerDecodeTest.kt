package cl.villagranquiroz.ohm_launcher

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** OmarchyQrDecoder behavior without a camera: dense QR payloads and strides. */
class LinkQrScannerDecodeTest {
    private fun densePayload(): String {
        val token = "t3s_" + "abcdef0123456789".repeat(40)
        return """{"schema":"ohm.t3env.v1","name":"Omarchy PC","base_url":"http://192.168.1.50:3773","token":"$token"}"""
    }

    /** Renders a QR as a YUV luma plane, optionally padded (rowStride > width) or interleaved. */
    private fun renderLuma(text: String, width: Int, height: Int,
        rowStridePadding: Int, pixelStride: Int = 1): Triple<ByteArray, Int, Int> {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, width, height)
        val rowStride = matrix.width * pixelStride + rowStridePadding
        val luma = ByteArray(rowStride * matrix.height) { -1 }
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                luma[y * rowStride + x * pixelStride] = if (matrix.get(x, y)) 0 else -1
            }
        }
        return Triple(luma, matrix.width, matrix.height)
    }

    @Test fun decodesDenseEnvironmentQrWithPaddedRowStride() {
        val payload = densePayload()
        val (luma, w, h) = renderLuma(payload, 900, 900, rowStridePadding = 24)
        val decoded = OmarchyQrDecoder.decode(luma, w, h, rowStride = w + 24, pixelStride = 1)
        assertEquals(payload, decoded)
    }

    @Test fun decodesWithInterleavedPixelStride() {
        val payload = densePayload()
        val (luma, w, h) = renderLuma(payload, 900, 900, rowStridePadding = 0, pixelStride = 2)
        val decoded = OmarchyQrDecoder.decode(luma, w, h, rowStride = w * 2, pixelStride = 2)
        assertEquals(payload, decoded)
    }

    @Test fun rejectsOutOfBoundOrTruncatedFrames() {
        val payload = """{"schema":"ohm.t3env.v1","name":"n","base_url":"http://192.168.1.50:3773","token":"t3s_abcdef0123456789abcdef"}"""
        val (luma, w, h) = renderLuma(payload, 400, 400, rowStridePadding = 0)
        assertNull(OmarchyQrDecoder.decode(luma, 1921, h, w, 1))
        assertNull(OmarchyQrDecoder.decode(luma, w, h, 0, 1))
        assertNull(OmarchyQrDecoder.decode(luma, w, h, w, 0))
        assertNull(OmarchyQrDecoder.decode(ByteArray(16), w, h, w, 1))
    }
}
